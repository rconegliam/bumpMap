package com.rconegliam.bumpmap.recorder

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rconegliam.bumpmap.MainActivity
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.detection.EventType
import com.rconegliam.bumpmap.detection.RoadAnalyzer
import com.rconegliam.bumpmap.detection.RoadEvent
import com.rconegliam.bumpmap.detection.RoadSegment
import com.rconegliam.bumpmap.detection.SummaryObservations
import com.rconegliam.bumpmap.detection.TripPrivacy
import com.rconegliam.bumpmap.sync.RecordingSync
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Runs [RoadAnalyzer] on live sensor and GPS readings and stages only its derived observations.
 * All sensor/location callbacks and file writes run on one worker thread.
 */
class RecorderService : Service(), SensorEventListener, LocationListener {

    companion object {
        private const val ACTION_START = "com.rconegliam.bumpmap.recorder.START"
        private const val ACTION_STOP = "com.rconegliam.bumpmap.recorder.STOP"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val SENSOR_PERIOD_US = 10_000 // 100 Hz
        private const val GPS_INTERVAL_MS = 1_000L
        private const val PUBLISH_INTERVAL_MS = 1_000L
        private const val SUMMARY_INTERVAL_MS = 5 * 60_000L
        private const val SUMMARY_CLOSE_GRACE_MS = 1_000L
        private const val WAKE_LOCK_TIMEOUT_MS = SUMMARY_INTERVAL_MS + 60_000L
        private const val GRAVITY_LOW_PASS = 0.9f

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, intent(context, ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(intent(context, ACTION_STOP))
        }

        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

        private fun intent(context: Context, action: String) =
            Intent(context, RecorderService::class.java).setAction(action)
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var locationManager: LocationManager
    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private var recording = false

    // Accessed only on the worker thread.
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var tripId: UUID
    private var block = 0
    private var summaryFile: File? = null
    private var detectionWriter: BufferedWriter? = null
    private var analyzer: RoadAnalyzer? = null
    private var liveTrip = LiveTripBuffer()
    private var liveTripChanged = false
    private lateinit var tripPrivacy: TripPrivacy
    private var closingSummary = false
    private var potholes = 0
    private var speedBumps = 0
    private var lastSegment: RoadSegment? = null
    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var hasGravitySensor = false
    private val shake = RollingRms(windowNs = 1_000_000_000L)
    private var sensorSamples = 0L
    private var speedKmh: Float? = null
    private var accuracyM: Float? = null
    private var latitude: Double? = null

    private val checkpoint = Runnable {
        val activeAnalyzer = analyzer ?: return@Runnable
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        activeAnalyzer.flushSegment()
        closingSummary = true
        worker.postDelayed(checkpointDeadline, SUMMARY_CLOSE_GRACE_MS)
        advanceObservations(activeAnalyzer)
    }

    private val checkpointDeadline = Runnable { completeCheckpoint() }

    private val publisher = object : Runnable {
        override fun run() {
            if (analyzer == null) return
            publishStatus()
            worker.postDelayed(this, PUBLISH_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(SensorManager::class.java)
        locationManager = getSystemService(LocationManager::class.java)
        workerThread = HandlerThread("bumpmap-recorder").apply { start() }
        worker = Handler(workerThread.looper)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (recording) return
        if (!hasLocationPermission(this)) {
            stopSelf()
            return
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )
        recording = true
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val startedAtMs = System.currentTimeMillis()

        worker.post {
            tripId = UUID.randomUUID()
            block = 0
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BumpMap:recording")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
            resetCounters(gravitySensor != null)
            tripPrivacy = TripPrivacy(SummaryObservations(::writeDetection))
            analyzer = RoadAnalyzer(onSegment = ::onSegment, onEvent = ::onEvent)
            scheduleCheckpoint()
            worker.postDelayed(publisher, PUBLISH_INTERVAL_MS)
        }
        listOfNotNull(accelerometer, gravitySensor).forEach { sensor ->
            sensorManager.registerListener(this, sensor, SENSOR_PERIOD_US, worker)
        }
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            GPS_INTERVAL_MS,
            0f,
            this,
            workerThread.looper,
        )
        RecorderState.update {
            RecorderStatus(
                isRecording = true,
                startedAtMs = startedAtMs,
            )
        }
    }

    private fun stopRecording() {
        if (!recording) {
            stopSelf()
            return
        }
        stopListening()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopListening() {
        recording = false
        sensorManager.unregisterListener(this)
        locationManager.removeUpdates(this)
        worker.post {
            worker.removeCallbacks(checkpoint)
            worker.removeCallbacks(checkpointDeadline)
            worker.removeCallbacks(publisher)
            closingSummary = false
            analyzer?.let { activeAnalyzer ->
                activeAnalyzer.flushSegment()
                tripPrivacy.pendingSegmentEndNs?.let {
                    activeAnalyzer.finishEventsThrough(it, SystemClock.elapsedRealtimeNanos())
                }
                tripPrivacy.finish()
            }
            finishSummary()
            analyzer = null
            LiveTripState.publish(LiveTrip())
            wakeLock?.takeIf { it.isHeld }?.release()
            wakeLock = null
            RecorderState.update { RecorderStatus() }
        }
    }

    override fun onDestroy() {
        if (recording) stopListening()
        workerThread.quitSafely()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val activeAnalyzer = analyzer ?: return
        val v = event.values
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                sensorSamples++
                if (!hasGravitySensor) {
                    // Phones without a gravity sensor: estimate gravity with a low-pass filter.
                    for (i in 0..2) {
                        gravity[i] = if (hasGravity) GRAVITY_LOW_PASS * gravity[i] + (1 - GRAVITY_LOW_PASS) * v[i] else v[i]
                    }
                    hasGravity = true
                }
                if (hasGravity) {
                    val vertical = SignalMath.verticalLinear(v[0], v[1], v[2], gravity[0], gravity[1], gravity[2])
                    shake.add(event.timestamp, vertical)
                    activeAnalyzer.onVertical(event.timestamp, vertical)
                    advanceObservations(activeAnalyzer)
                }
            }
            Sensor.TYPE_GRAVITY -> {
                v.copyInto(gravity, endIndex = 3)
                hasGravity = true
                sensorSamples++
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        val activeAnalyzer = analyzer ?: return
        activeAnalyzer.onLocation(
            tNs = location.elapsedRealtimeNanos,
            lat = location.latitude,
            lon = location.longitude,
            speedMps = if (location.hasSpeed()) location.speed.toDouble() else Double.NaN,
            bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else Double.NaN,
            accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else Double.NaN,
        )
        advanceObservations(activeAnalyzer)
        speedKmh = if (location.hasSpeed()) location.speed * 3.6f else null
        accuracyM = if (location.hasAccuracy()) location.accuracy else null
        latitude = location.latitude
    }

    private fun onSegment(segment: RoadSegment) {
        lastSegment = segment
        liveTrip.add(segment)
        liveTripChanged = true
        tripPrivacy.addSegment(segment)
    }

    private fun onEvent(event: RoadEvent) {
        when (event.type) {
            EventType.POTHOLE -> potholes++
            EventType.SPEED_BUMP -> speedBumps++
        }
        liveTrip.add(event)
        liveTripChanged = true
        tripPrivacy.addEvent(event)
        publishStatus()
    }

    private fun writeDetection(feature: String) {
        try {
            val out = detectionWriter ?: RecordingStore.newSummary(this, tripId, block++).let { file ->
                summaryFile = file
                file.bufferedWriter().also { detectionWriter = it }
            }
            out.appendLine(feature)
            out.flush()
        } catch (error: IOException) {
            Log.e("BumpMap", "Cannot save map measurements", error)
            analyzer = null
            stopSelf()
        }
    }

    // Overridden explicitly: these have no default implementation before Android 11.
    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) = Unit

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private fun resetCounters(gravitySensorPresent: Boolean) {
        hasGravitySensor = gravitySensorPresent
        hasGravity = false
        sensorSamples = 0
        speedKmh = null
        accuracyM = null
        latitude = null
        potholes = 0
        speedBumps = 0
        lastSegment = null
        liveTrip = LiveTripBuffer()
        liveTripChanged = false
        LiveTripState.publish(LiveTrip())
    }

    private fun publishStatus() {
        if (analyzer == null) return
        if (liveTripChanged) {
            LiveTripState.publish(liveTrip.snapshot())
            liveTripChanged = false
        }
        RecorderState.update {
            it.copy(
                sensorSamples = sensorSamples,
                speedKmh = speedKmh,
                accuracyM = accuracyM,
                latitude = latitude,
                shakeRms = shake.value,
                potholes = potholes,
                speedBumps = speedBumps,
                roadScore = lastSegment?.score,
                roadQuality = lastSegment?.quality,
            )
        }
    }

    private fun advanceObservations(activeAnalyzer: RoadAnalyzer) {
        tripPrivacy.advance(activeAnalyzer.eventsResolvedThroughNs, activeAnalyzer.nextSegmentStartNs)
        if (closingSummary && tripPrivacy.pendingSegmentEndNs == null) completeCheckpoint()
    }

    private fun scheduleCheckpoint() =
        worker.postDelayed(checkpoint, SUMMARY_INTERVAL_MS - SUMMARY_CLOSE_GRACE_MS)

    private fun completeCheckpoint() {
        closingSummary = false
        worker.removeCallbacks(checkpointDeadline)
        analyzer?.let { activeAnalyzer ->
            tripPrivacy.pendingSegmentEndNs?.let {
                activeAnalyzer.finishEventsThrough(it, SystemClock.elapsedRealtimeNanos())
            }
            tripPrivacy.advance(activeAnalyzer.eventsResolvedThroughNs, activeAnalyzer.nextSegmentStartNs)
        }
        finishSummary()
        if (analyzer != null) scheduleCheckpoint()
    }

    private fun finishSummary() {
        runCatching { detectionWriter?.close() }
        detectionWriter = null
        summaryFile?.let { file ->
            RecordingStore.finish(file)
            RecordingSync.notifyPendingChanged()
            RecordingSync.enqueueSummaries(this)
        }
        summaryFile = null
    }

    private fun buildNotification(): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.notification_channel_name))
                .build(),
        )
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            intent(this, ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, getString(R.string.notification_stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
