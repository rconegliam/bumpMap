package com.rconegliam.bumpmap.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PointF
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.recorder.RecorderStatus
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.engine.LocationEngineDefault
import org.maplibre.android.location.engine.LocationEngineRequest
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private val locationPermissions = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
)

@Composable
internal fun MapLocationButton(
    map: MapLibreMap?,
    style: Style?,
    mapSize: IntSize,
    recorderStatus: RecorderStatus,
    pixelRatio: Float,
    orientation: MapOrientation,
    followMode: MapFollowMode,
    onFollowModeChange: (MapFollowMode) -> Unit,
) {
    val context = LocalContext.current
    val isRecording = recorderStatus.isRecording
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var permissionGranted by remember(context) { mutableStateOf(hasMapLocationPermission(context)) }
    var hasPreciseHeading by remember(map) { mutableStateOf(false) }
    var initialZoomApplied by remember(map, recorderStatus.startedAtMs) { mutableStateOf(false) }
    val initialZoom = if (!initialZoomApplied && isRecording && mapSize.width > 0) {
        recorderStatus.latitude?.let { drivingZoom((mapSize.width / pixelRatio).toDouble(), it) }
    } else null
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionGranted = hasMapLocationPermission(context)
        if (permissionGranted) onFollowModeChange(MapFollowMode.FOLLOWING)
        else Toast.makeText(context, R.string.map_location_permission_denied, Toast.LENGTH_SHORT).show()
    }

    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionGranted = hasMapLocationPermission(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isRecording) {
        // Recording may have granted precise location in its own permission prompt.
        permissionGranted = hasMapLocationPermission(context)
    }
    LaunchedEffect(isRecording, permissionGranted, followMode) {
        if (isRecording && permissionGranted) onFollowModeChange(followMode.onRecordingStarted())
    }
    val follow = permissionGranted && followMode.isFollowing
    val cameraMode = orientation.cameraMode(follow, permissionGranted && hasPreciseHeading)
    DisposableEffect(map, style, mapSize, permissionGranted, cameraMode, initialZoom, orientation) {
        if (map == null) return@DisposableEffect onDispose {}
        val allowsRotation = orientation.allowsRotation
        map.uiSettings.isRotateGesturesEnabled = allowsRotation
        map.uiSettings.isCompassEnabled = allowsRotation
        if (orientation == MapOrientation.NORTH_UP && map.cameraPosition.bearing != 0.0) {
            map.moveCamera(CameraUpdateFactory.bearingTo(0.0))
        }
        if (style == null) return@DisposableEffect onDispose {}
        val focalPoint = if (follow && mapSize != IntSize.Zero) {
            PointF(mapSize.width / 2f, mapSize.height / 2f)
        } else null
        if (follow && initialZoom != null) {
            map.moveCamera(CameraUpdateFactory.zoomTo(initialZoom))
            initialZoomApplied = true
        }
        updateLocationComponent(context, map, style, follow, cameraMode) { hasPreciseHeading = it }
        map.uiSettings.isScrollGesturesEnabled = !follow
        map.uiSettings.focalPoint = focalPoint
        if (cameraMode == CameraMode.NONE) return@DisposableEffect onDispose {}

        val component = map.locationComponent
        val restoreTracking = MapLibreMap.OnCameraIdleListener {
            // MapLibre dismisses tracking for compass resets and pan gestures.
            // Restore the selected mode once the gesture or animation ends.
            if (component.isLocationComponentActivated && component.isLocationComponentEnabled &&
                component.cameraMode != cameraMode && hasMapLocationPermission(context)
            ) {
                component.cameraMode = cameraMode
                map.uiSettings.focalPoint = focalPoint
            }
        }
        map.addOnCameraIdleListener(restoreTracking)
        onDispose { map.removeOnCameraIdleListener(restoreTracking) }
    }

    val followState = stringResource(if (followMode.isFollowing) R.string.map_follow_on else R.string.map_follow_off)
    val colors = MaterialTheme.colorScheme
    Surface(
        checked = followMode.isFollowing,
        modifier = Modifier.semantics {
            role = Role.Checkbox
            stateDescription = followState
        },
        shape = CircleShape,
        color = if (followMode.isFollowing) colors.primary else colors.surface,
        shadowElevation = 3.dp,
        onCheckedChange = { checked ->
            permissionGranted = hasMapLocationPermission(context)
            if (!checked || permissionGranted) onFollowModeChange(followMode.toggle())
            else permissionLauncher.launch(locationPermissions)
        },
    ) {
        Icon(
            if (followMode.isFollowing) Icons.Filled.Place else Icons.Outlined.Place,
            contentDescription = stringResource(R.string.map_my_location),
            modifier = Modifier.padding(10.dp),
        )
    }
}

private fun hasMapLocationPermission(context: Context): Boolean = locationPermissions.any {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

@SuppressLint("MissingPermission")
private fun updateLocationComponent(
    context: Context,
    map: MapLibreMap,
    style: Style,
    follow: Boolean,
    @CameraMode.Mode cameraMode: Int,
    onPreciseHeading: (Boolean) -> Unit,
) {
    val component = map.locationComponent
    if (!hasMapLocationPermission(context)) {
        onPreciseHeading(false)
        if (component.isLocationComponentActivated) {
            component.cameraMode = CameraMode.NONE
            component.isLocationComponentEnabled = false
        }
        return
    }
    if (!component.isLocationComponentActivated) {
        val request = LocationEngineRequest.Builder(1_000L)
            .setPriority(LocationEngineRequest.PRIORITY_HIGH_ACCURACY)
            .build()
        val options = LocationComponentOptions.builder(context)
            .gpsDrawable(R.drawable.map_car_triangle)
            .backgroundTintColor(Color.TRANSPARENT)
            .backgroundStaleTintColor(Color.TRANSPARENT)
            .foregroundStaleTintColor(Color.GRAY)
            .build()
        val engine = DrivingLocationEngine(LocationEngineDefault.getDefaultLocationEngine(context)) { hasHeading ->
            val precise = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasPreciseHeading = hasHeading && precise
            val mode = if (hasPreciseHeading) RenderMode.GPS else RenderMode.NORMAL
            if (component.renderMode != mode) component.renderMode = mode
            onPreciseHeading(hasPreciseHeading)
        }
        component.activateLocationComponent(
            LocationComponentActivationOptions.builder(context, style)
                .locationComponentOptions(options)
                .locationEngine(engine)
                .locationEngineRequest(request)
                .build(),
        )
    }
    if (!component.isLocationComponentEnabled) component.isLocationComponentEnabled = true
    if (component.cameraMode != cameraMode) {
        if (!follow) map.cancelTransitions()
        component.cameraMode = cameraMode
    }
}
