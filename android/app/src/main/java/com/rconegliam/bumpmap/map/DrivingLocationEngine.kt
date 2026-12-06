package com.rconegliam.bumpmap.map

import android.annotation.SuppressLint
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import com.rconegliam.bumpmap.detection.GeoPoint
import org.maplibre.android.location.engine.LocationEngine
import org.maplibre.android.location.engine.LocationEngineCallback
import org.maplibre.android.location.engine.LocationEngineRequest
import org.maplibre.android.location.engine.LocationEngineResult

@SuppressLint("MissingPermission")
internal class DrivingLocationEngine(
    private val engine: LocationEngine,
    private val onHeadingAvailable: (Boolean) -> Unit,
) : LocationEngine by engine {
    private val callbacks = mutableMapOf<LocationEngineCallback<LocationEngineResult>, LocationEngineCallback<LocationEngineResult>>()

    override fun requestLocationUpdates(
        request: LocationEngineRequest,
        callback: LocationEngineCallback<LocationEngineResult>,
        looper: Looper?,
    ) {
        val listener = callbacks.getOrPut(callback) {
            onHeadingAvailable(false)
            withHeading(callback)
        }
        engine.requestLocationUpdates(request, listener, looper)
    }

    override fun removeLocationUpdates(callback: LocationEngineCallback<LocationEngineResult>) {
        callbacks.remove(callback)?.let(engine::removeLocationUpdates)
    }

    private fun withHeading(
        callback: LocationEngineCallback<LocationEngineResult>,
    ): LocationEngineCallback<LocationEngineResult> {
        // The delegated last-known location is used for positioning only.
        val startedAtNs = SystemClock.elapsedRealtimeNanos()
        val heading = DrivingHeading()
        return object : LocationEngineCallback<LocationEngineResult> {
            override fun onSuccess(result: LocationEngineResult) {
                if (callbacks[callback] !== this) return
                val fix = result.lastLocation ?: return callback.onSuccess(result)
                if (fix.elapsedRealtimeNanos < startedAtNs) return
                val gpsBearing = fix.bearing.takeIf { fix.hasBearing() && it.isFinite() }
                val bearing = heading.update(
                    GeoPoint(fix.latitude, fix.longitude),
                    fix.elapsedRealtimeNanos,
                    fix.accuracy,
                    gpsBearing,
                )
                if (bearing == null || bearing == gpsBearing) callback.onSuccess(result)
                else callback.onSuccess(LocationEngineResult.create(Location(fix).apply { this.bearing = bearing }))
                // Switch modes after MapLibre has accepted the bearing on the updated fix.
                onHeadingAvailable(bearing != null)
            }

            override fun onFailure(exception: Exception) {
                if (callbacks[callback] === this) callback.onFailure(exception)
            }
        }
    }
}
