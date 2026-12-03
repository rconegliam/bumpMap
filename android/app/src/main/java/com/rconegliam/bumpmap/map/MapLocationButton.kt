package com.rconegliam.bumpmap.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rconegliam.bumpmap.R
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
internal fun MapLocationButton(map: MapLibreMap?, style: Style?, isRecording: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var permissionGranted by remember(context) { mutableStateOf(hasMapLocationPermission(context)) }
    var followRequested by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionGranted = hasMapLocationPermission(context)
        if (permissionGranted) followRequested = true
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
        if (isRecording) followRequested = true
    }
    LaunchedEffect(map, style, permissionGranted, followRequested) {
        if (map == null || style == null) return@LaunchedEffect
        updateLocationComponent(context, map, style, followRequested)
        if (followRequested && permissionGranted) followRequested = false
    }

    FilledTonalIconButton(
        onClick = {
            permissionGranted = hasMapLocationPermission(context)
            if (permissionGranted) followRequested = true
            else permissionLauncher.launch(locationPermissions)
        },
    ) {
        Icon(Icons.Filled.Place, contentDescription = stringResource(R.string.map_my_location))
    }
}

private fun hasMapLocationPermission(context: Context): Boolean = locationPermissions.any {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

@SuppressLint("MissingPermission")
private fun updateLocationComponent(context: Context, map: MapLibreMap, style: Style, follow: Boolean) {
    val component = map.locationComponent
    if (!hasMapLocationPermission(context)) {
        if (component.isLocationComponentActivated) component.isLocationComponentEnabled = false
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
            val mode = if (hasHeading && precise) RenderMode.GPS else RenderMode.NORMAL
            if (component.renderMode != mode) component.renderMode = mode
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
    if (follow) component.cameraMode = CameraMode.TRACKING
}
