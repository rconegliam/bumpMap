package com.rconegliam.bumpmap.map

import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.detection.EventType
import com.rconegliam.bumpmap.detection.Geo
import com.rconegliam.bumpmap.detection.MAP_QUALITY
import com.rconegliam.bumpmap.detection.MEAN_SPEED
import com.rconegliam.bumpmap.detection.POTHOLE_COUNT
import com.rconegliam.bumpmap.detection.SPEED_BUMP_COUNT
import com.rconegliam.bumpmap.detection.RoadMapMetrics
import com.rconegliam.bumpmap.detection.RoadQuality
import com.rconegliam.bumpmap.detection.color
import com.rconegliam.bumpmap.detection.labelRes
import com.rconegliam.bumpmap.recorder.LiveTripState
import com.rconegliam.bumpmap.recorder.RecorderState
import com.rconegliam.bumpmap.recorder.RecordingButton
import com.rconegliam.bumpmap.sync.PilotMapApi
import com.rconegliam.bumpmap.sync.PilotViewport
import com.rconegliam.bumpmap.sync.RecordingSync
import com.rconegliam.bumpmap.sync.rememberSyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import com.rconegliam.bumpmap.ui.currentLocale
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection

private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val VIEWPORT_REFRESH_DELAY_MS = 1_500L

private enum class DetectionLayers(val prefix: String) {
    SHARED("bumpmap"), LIVE("bumpmap-live");

    val source = "$prefix-detections"
    val segments = "$prefix-segments"
    val events = "$prefix-events"
    val speed = "$prefix-speeds"
}

// Between Barueri and São Paulo, the beta cities.
private val START_POSITION = CameraPosition.Builder()
    .target(LatLng(-23.53, -46.76))
    .zoom(10.5)
    .build()

private enum class MapFilter(val label: Int, val event: EventType?, val count: String?) {
    ALL(R.string.map_filter_all, null, null),
    POTHOLES(R.string.map_filter_potholes, EventType.POTHOLE, POTHOLE_COUNT),
    BUMPS(R.string.map_filter_bumps, EventType.SPEED_BUMP, SPEED_BUMP_COUNT),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MapScreen(
    followMode: MapFollowMode,
    onFollowModeChange: (MapFollowMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val language = currentLocale().language
    val preferences = remember(context) { context.getSharedPreferences("map-settings", Context.MODE_PRIVATE) }
    var orientation by remember(preferences) {
        mutableStateOf(MapOrientation.fromPreference(preferences.getString("orientation", null)))
    }
    var showLegend by remember(preferences) { mutableStateOf(preferences.getBoolean("show_legend", true)) }
    var showShared by remember(preferences) { mutableStateOf(preferences.getBoolean("show_shared", true)) }
    val mapView = remember { MapView(context) }
    MapLifecycle(mapView)
    val recorderStatus by RecorderState.status.collectAsStateWithLifecycle()
    val isRecording = recorderStatus.isRecording
    val liveTrip by LiveTripState.trip.collectAsStateWithLifecycle()
    val sync = rememberSyncState()
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var pilotViewport by remember(showShared) { mutableStateOf<PilotViewport?>(null) }
    var unavailable by remember(showShared) { mutableStateOf(false) }
    val viewport = remember { MutableStateFlow<String?>(null) }
    val bbox by viewport.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(MapFilter.ALL) }
    var speedPreference by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val showSpeed = speedPreference ?: isRecording
    var selection by remember(isRecording) { mutableStateOf<RoadSelection?>(null) }
    val tapRadius = with(LocalDensity.current) { 12.dp.toPx() }
    val features = remember(pilotViewport, showShared, bbox != null) {
        if (!showShared || bbox == null) return@remember emptyList()
        pilotViewport?.features.orEmpty().distinctBy { it.id() }.onEach { feature ->
            RoadMapMetrics.from(feature)?.let { feature.addStringProperty(MAP_QUALITY, it.quality.code) }
        }
    }

    // Shared road observations are fetched separately from the current trip.
    LaunchedEffect(viewport, showShared) {
        if (!showShared) return@LaunchedEffect
        viewport.combine(RecordingSync.publishedVersion) { bbox, _ -> bbox }
            .conflate()
            .collect { bbox ->
                if (bbox == null) {
                    pilotViewport = null
                    unavailable = false
                    return@collect
                }
                val result = withContext(Dispatchers.IO) { runCatching { PilotMapApi.readViewport(bbox) } }
                val failure = result.exceptionOrNull()
                if (failure is CancellationException) throw failure
                unavailable = result.isFailure
                pilotViewport = result.getOrNull()
                // Following GPS can move the camera on every animation frame.
                delay(VIEWPORT_REFRESH_DELAY_MS)
            }
    }
    LaunchedEffect(loadedStyle, features) {
        loadedStyle?.getSourceAs<GeoJsonSource>(DetectionLayers.SHARED.source)
            ?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
    LaunchedEffect(loadedStyle, liveTrip, isRecording) {
        val style = loadedStyle ?: return@LaunchedEffect
        val geoJson = if (isRecording) withContext(Dispatchers.Default) { liveTrip.toGeoJson() }
            else FeatureCollection.fromFeatures(emptyArray<Feature>())
        style.getSourceAs<GeoJsonSource>(DetectionLayers.LIVE.source)?.setGeoJson(geoJson)
    }
    LaunchedEffect(loadedStyle, filter, showSpeed, isRecording, showShared) {
        loadedStyle?.applyFilters(filter, showSpeed, isRecording, showShared)
    }
    LaunchedEffect(map, loadedStyle, mapSize) {
        if (loadedStyle != null && mapSize != IntSize.Zero) viewport.value = map?.viewportBbox()
    }
    DisposableEffect(map, loadedStyle) {
        val currentMap = map ?: return@DisposableEffect onDispose {}
        if (loadedStyle == null) return@DisposableEffect onDispose {}
        val idleListener = MapLibreMap.OnCameraIdleListener { viewport.value = currentMap.viewportBbox() }
        currentMap.addOnCameraIdleListener(idleListener)
        onDispose { currentMap.removeOnCameraIdleListener(idleListener) }
    }
    DisposableEffect(map, tapRadius, isRecording, showShared) {
        val currentMap = map ?: return@DisposableEffect onDispose {}
        val clickListener = MapLibreMap.OnMapClickListener { position ->
            val pixel = currentMap.projection.toScreenLocation(position)
            selection = currentMap.nearestRoad(pixel, tapRadius, isRecording, showShared)
            selection != null
        }
        currentMap.addOnMapClickListener(clickListener)
        onDispose { currentMap.removeOnMapClickListener(clickListener) }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize().onSizeChanged { mapSize = it },
            factory = {
                mapView.apply {
                    getMapAsync { readyMap ->
                        readyMap.cameraPosition = START_POSITION
                        readyMap.setStyle(Style.Builder().fromUri(STYLE_URL)) { style ->
                            localizeLabels(style, language)
                            DetectionLayers.entries.forEach { style.addDetectionLayers(it) }
                            loadedStyle = style
                        }
                        map = readyMap
                    }
                }
            },
        )
        val notice = when {
            !showShared || loadedStyle == null || mapSize == IntSize.Zero -> null
            bbox == null -> R.string.map_zoom_for_more
            unavailable -> R.string.map_unavailable
            pilotViewport != null && features.isEmpty() -> R.string.map_no_data
            else -> null
        }
        Column(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = showShared,
                onClick = {
                    showShared = !showShared
                    preferences.edit().putBoolean("show_shared", showShared).apply()
                    if (!showShared && selection?.isLive == false) selection = null
                },
                label = { Text(stringResource(R.string.map_website_data)) },
                colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface),
            )
            if (notice != null && !isRecording) {
                Card {
                    Text(
                        text = stringResource(notice),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            if (features.isNotEmpty() || isRecording) {
                MapControls(
                    filter = filter,
                    showSpeed = showSpeed,
                    canZoomForMore = showShared && bbox != null && pilotViewport?.hasMore == true,
                    isRecording = isRecording,
                    showLegend = showLegend,
                    onFilter = {
                        filter = it
                        selection = null
                    },
                    onShowSpeed = { speedPreference = !showSpeed },
                    onToggleLegend = {
                        showLegend = !showLegend
                        preferences.edit().putBoolean("show_legend", showLegend).apply()
                    },
                )
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomEnd).padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val pendingBlocks = sync.pending.groups
            if (selection != null || pendingBlocks > 0) {
                // Reserve space for the buttons before measuring the cards.
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    selection?.let { RoadDetails(it) }
                    if (pendingBlocks > 0) {
                        Card {
                            Column(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    pluralStringResource(
                                        R.plurals.map_pending_upload_blocks, pendingBlocks, pendingBlocks,
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                sync.message?.let {
                                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MapOrientationButton(orientation) {
                    orientation = it
                    preferences.edit().putString("orientation", it.key).apply()
                }
                SmallFloatingActionButton(onClick = { map?.stepZoom(1) }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.map_zoom_in))
                }
                SmallFloatingActionButton(onClick = { map?.stepZoom(-1) }) {
                    Icon(painterResource(R.drawable.map_zoom_out), contentDescription = stringResource(R.string.map_zoom_out))
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MapModeControls(
                    map, loadedStyle, mapSize, recorderStatus, mapView.pixelRatio,
                    orientation, followMode, onFollowModeChange,
                )
                RecordingButton(isRecording)
            }
        }
    }
}

private fun MapLibreMap.stepZoom(step: Int) {
    val zoom = (cameraPosition.zoom + step).coerceIn(minZoomLevel, maxZoomLevel)
    val component = locationComponent
    if (component.isLocationComponentActivated && component.isLocationComponentEnabled &&
        (component.cameraMode == CameraMode.TRACKING || component.cameraMode == CameraMode.TRACKING_GPS)
    ) {
        component.zoomWhileTracking(zoom)
    } else {
        animateCamera(CameraUpdateFactory.zoomTo(zoom))
    }
}

private fun MapLibreMap.nearestRoad(
    pixel: PointF,
    radius: Float,
    isRecording: Boolean,
    showShared: Boolean,
): RoadSelection? {
    val layers = buildList {
        if (isRecording) add(DetectionLayers.LIVE.segments)
        if (showShared) add(DetectionLayers.SHARED.segments)
    }
    if (layers.isEmpty()) return null
    val area = RectF(pixel.x - radius, pixel.y - radius, pixel.x + radius, pixel.y + radius)
    val candidates = queryRenderedFeatures(area, *layers.toTypedArray())
    return nearestRoad(candidates, radius.toDouble()) { line ->
        val points = line.coordinates().map { projection.toScreenLocation(LatLng(it.latitude(), it.longitude())) }
        points.zipWithNext { a, b ->
            Geo.distanceToSegment(
                (a.x - pixel.x).toDouble(), (a.y - pixel.y).toDouble(),
                (b.x - pixel.x).toDouble(), (b.y - pixel.y).toDouble(),
            )
        }.minOrNull() ?: Double.POSITIVE_INFINITY
    }
}

private fun MapLibreMap.viewportBbox(): String? {
    val bounds = projection.visibleRegion.latLngBounds
    return sharedViewportBbox(bounds.longitudeWest, bounds.latitudeSouth, bounds.longitudeEast, bounds.latitudeNorth)
}

@Composable
private fun MapControls(
    filter: MapFilter,
    showSpeed: Boolean,
    canZoomForMore: Boolean,
    isRecording: Boolean,
    showLegend: Boolean,
    onFilter: (MapFilter) -> Unit,
    onShowSpeed: () -> Unit,
    onToggleLegend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MapFilter.entries.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { onFilter(option) },
                        label = { Text(stringResource(option.label)) },
                    )
                }
            }
            if (showLegend) {
                if (isRecording) {
                    Text(stringResource(R.string.map_current_trip), style = MaterialTheme.typography.labelMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoadQuality.entries.forEach { quality ->
                        LegendRow(ComposeColor(quality.color), stringResource(quality.labelRes), isLine = true)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EventType.entries.filter { filter.event == null || it == filter.event }.forEach { type ->
                        LegendRow(ComposeColor(type.color), stringResource(type.labelRes), isLine = false)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = showSpeed,
                    onClick = onShowSpeed,
                    label = { Text(stringResource(R.string.map_show_speed)) },
                )
                TextButton(onClick = onToggleLegend) {
                    Text(stringResource(if (showLegend) R.string.map_hide_legend else R.string.map_show_legend))
                }
            }
            if (canZoomForMore) {
                Text(stringResource(R.string.map_zoom_for_more), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RoadDetails(selection: RoadSelection) {
    Card {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val source = if (selection.isLive) R.string.map_live_segment else R.string.map_shared_segment
            Text(stringResource(source), style = MaterialTheme.typography.labelMedium)
            LegendRow(ComposeColor(selection.quality.color), stringResource(selection.quality.labelRes), isLine = true)
            Text(stringResource(R.string.map_mean_speed_value, selection.meanSpeedKmh))
            selection.sharedMetrics?.let { metrics ->
                Text(stringResource(R.string.map_obstacle_counts, metrics.potholes, metrics.speedBumps))
                Text(stringResource(R.string.map_penalty_points, metrics.penaltyPoints))
            }
        }
    }
}

@Composable
private fun LegendRow(color: ComposeColor, label: String, isLine: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = if (isLine) 18.dp else 10.dp, height = if (isLine) 5.dp else 10.dp)
                .background(color, if (isLine) RoundedCornerShape(2.dp) else CircleShape),
        )
        Spacer(Modifier.width(if (isLine) 6.dp else 14.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

/** Road segments colored by quality, with potholes and speed bumps as dots on top. */
private fun Style.addDetectionLayers(layers: DetectionLayers) {
    val live = layers == DetectionLayers.LIVE
    addSource(GeoJsonSource(layers.source, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val segments = LineLayer(layers.segments, layers.source)
        .withFilter(Expression.eq(Expression.get("kind"), Expression.literal("segment")))
        .withProperties(
            PropertyFactory.lineColor(
                Expression.match(
                    Expression.get(MAP_QUALITY),
                    Expression.color(Color.GRAY),
                    *RoadQuality.entries.map { Expression.stop(it.code, Expression.color(it.color)) }.toTypedArray(),
                ),
            ),
            PropertyFactory.lineWidth(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(10, 2f),
                    Expression.stop(16, 7f),
                ),
            ),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    if (live) {
        segments.setProperties(PropertyFactory.lineDasharray(arrayOf(2f, 1f)))
        addLayerBelow(segments, DetectionLayers.SHARED.events)
    } else addLayer(segments)
    addLayer(
        CircleLayer(layers.events, layers.source)
            .withFilter(Expression.eq(Expression.get("kind"), Expression.literal("event")))
            .withProperties(
                PropertyFactory.circleColor(
                    Expression.match(
                        Expression.get("type"),
                        Expression.color(Color.GRAY),
                        *EventType.entries.map { Expression.stop(it.code, Expression.color(it.color)) }.toTypedArray(),
                    ),
                ),
                PropertyFactory.circleRadius(obstacleCircleSize(if (live) 8f else 6f)),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(obstacleCircleSize(2f)),
            ),
    )
    addLayer(
        SymbolLayer(layers.speed, layers.source)
            .withProperties(
                PropertyFactory.visibility(Property.NONE),
                PropertyFactory.symbolPlacement(
                    if (live) Property.SYMBOL_PLACEMENT_POINT else Property.SYMBOL_PLACEMENT_LINE_CENTER,
                ),
                PropertyFactory.textField(
                    Expression.concat(
                        Expression.toString(Expression.round(Expression.get(MEAN_SPEED))),
                        Expression.literal(" km/h"),
                    ),
                ),
                PropertyFactory.textSize(12f),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textColor(Color.BLACK),
                PropertyFactory.textHaloColor(Color.WHITE),
                PropertyFactory.textHaloWidth(2f),
            ),
    )
}

internal fun obstacleCircleSize(defaultSize: Float): Expression =
    Expression.match(
        Expression.get("type"),
        Expression.literal(defaultSize),
        Expression.stop(EventType.POTHOLE.code, defaultSize / 2),
    )

private fun Style.applyFilters(filter: MapFilter, showSpeed: Boolean, isRecording: Boolean, showShared: Boolean) {
    val segments = Expression.eq(Expression.get("kind"), Expression.literal("segment"))
    val events = Expression.eq(Expression.get("kind"), Expression.literal("event"))
    val segmentFilter = filter.count?.let {
        Expression.all(segments, Expression.gt(Expression.get(it), Expression.literal(0)))
    } ?: segments
    val eventFilter = filter.event?.let {
        Expression.all(events, Expression.eq(Expression.get("type"), Expression.literal(it.code)))
    } ?: events
    DetectionLayers.entries.forEach { layers ->
        val lines = if (layers == DetectionLayers.SHARED) segmentFilter else segments
        val visible = layers == DetectionLayers.LIVE || showShared
        val visibility = PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)
        getLayerAs<LineLayer>(layers.segments)?.apply {
            setFilter(lines)
            setProperties(visibility)
        }
        getLayerAs<CircleLayer>(layers.events)?.apply {
            setFilter(eventFilter)
            setProperties(visibility)
        }
        getLayerAs<SymbolLayer>(layers.speed)?.apply {
            setFilter(if (layers == DetectionLayers.LIVE) {
                Expression.eq(Expression.get("kind"), Expression.literal("speed"))
            } else lines)
            val showLabels = visible && showSpeed && (layers == DetectionLayers.LIVE) == isRecording
            setProperties(PropertyFactory.visibility(if (showLabels) Property.VISIBLE else Property.NONE))
        }
    }
}

@Composable
private fun MapLifecycle(mapView: MapView) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_CREATE -> mapView.onCreate(null)
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> {
                    mapView.onDestroy()
                    destroyed = true
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!destroyed) {
                val state = lifecycle.currentState
                if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
                if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
                mapView.onDestroy()
            }
        }
    }
}

/** Shows street and place names in the app language when OpenStreetMap has a translation. */
private fun localizeLabels(style: Style, language: String) {
    val localizedName = Expression.coalesce(
        Expression.get("name:$language"),
        Expression.get("name"),
    )
    style.layers.filterIsInstance<SymbolLayer>().forEach { layer ->
        runCatching {
            val textField = layer.textField
            val text = when {
                textField.isExpression -> textField.expression.toString()
                textField.isValue -> textField.value?.formattedSections?.joinToString { it.text }.orEmpty()
                else -> ""
            }
            if (text.contains("name")) {
                layer.setProperties(PropertyFactory.textField(localizedName))
            }
        }
    }
}
