package com.rconegliam.bumpmap.map

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import kotlin.coroutines.resume

internal data class MapStartView(val latitude: Double, val longitude: Double, val zoom: Double) {
    fun toCameraPosition(): CameraPosition = CameraPosition.Builder()
        .target(LatLng(latitude, longitude)).zoom(zoom).build()

    companion object {
        private val brazil = MapStartView(-14.0, -54.0, 2.3)

        fun choose(location: Pair<Double, Double>?, saved: MapStartView?): MapStartView =
            location?.let { (latitude, longitude) -> MapStartView(latitude, longitude, 14.0) }
                ?.takeIf { it.isValid() }
                ?: saved?.takeIf { it.isValid() }
                ?: brazil
    }

    private fun isValid() =
        latitude in -85.0..85.0 && longitude in -180.0..180.0 && zoom in 0.0..25.5
}

internal fun SharedPreferences.savedMapView(): MapStartView? {
    if (!contains("camera_zoom")) return null
    return MapStartView(
        getFloat("camera_latitude", Float.NaN).toDouble(),
        getFloat("camera_longitude", Float.NaN).toDouble(),
        getFloat("camera_zoom", Float.NaN).toDouble(),
    )
}

internal fun SharedPreferences.saveMapView(camera: CameraPosition) {
    val target = camera.target ?: return
    edit {
        putFloat("camera_latitude", target.latitude.toFloat())
        putFloat("camera_longitude", target.longitude.toFloat())
        putFloat("camera_zoom", camera.zoom.toFloat())
    }
}

@SuppressLint("MissingPermission")
internal suspend fun currentMapLocation(context: Context): Pair<Double, Double>? {
    if (!hasMapLocationPermission(context)) return null
    val manager = context.getSystemService(LocationManager::class.java)
    val providers = manager.getProviders(true)
    val now = SystemClock.elapsedRealtimeNanos()
    val recent = providers.mapNotNull { provider ->
        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
    }.filter { now - it.elapsedRealtimeNanos in 0..120_000_000_000L }
        .maxByOrNull { it.elapsedRealtimeNanos }
    if (recent != null) return recent.latitude to recent.longitude
    return withTimeoutOrNull(5_000L) {
        suspendCancellableCoroutine { continuation ->
            val provider = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
            }.firstOrNull { it in providers }
            if (provider == null) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(
                    manager, provider, cancellation, ContextCompat.getMainExecutor(context),
                ) { location -> continuation.resume(location?.let { it.latitude to it.longitude }) }
            } catch (_: SecurityException) {
                continuation.resume(null)
            } catch (_: IllegalArgumentException) {
                continuation.resume(null)
            }
        }
    }
}
