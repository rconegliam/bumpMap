package com.rconegliam.bumpmap.map

import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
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
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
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

@Composable
internal fun MapScreen(
    followMode: MapFollowMode,
    onFollowModeChange: (MapFollowMode) -> Unit,
    mapTarget: MapTarget?,
    onMapTargetConsumed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val language = currentLocale().language
    val preferences = remember(context) { context.getSharedPreferences("map-settings", Context.MODE_PRIVATE) }
    var orientation by remember(preferences) {
        mutableStateOf(MapOrientation.fromPreference(preferences.getString("orientation", null)))
    }
    var showLegend by remember(preferences) { mutableStateOf(preferences.getBoolean("legend_open", false)) }
    val mapView = remember { MapView(context) }
    MapLifecycle(mapView)
    val recorderStatus by RecorderState.status.collectAsStateWithLifecycle()
    val isRecording = recorderStatus.isRecording
    val liveTrip by LiveTripState.trip.collectAsStateWithLifecycle()
    val sync = rememberSyncState()
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var pilotViewport by remember { mutableStateOf<PilotViewport?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    val viewport = remember { MutableStateFlow<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(MapFilter.ALL) }
    var speedPreference by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val showSpeed = speedPreference ?: isRecording
    var selection by remember(isRecording) { mutableStateOf<RoadSelection?>(null) }
    val tapRadius = with(LocalDensity.current) { 12.dp.toPx() }
    val targetPadding = with(LocalDensity.current) { 32.dp.roundToPx() }
    val compassTop = with(LocalDensity.current) { 68.dp.roundToPx() }
    val compassEnd = with(LocalDensity.current) { 12.dp.roundToPx() }
    val features = remember(pilotViewport) {
        pilotViewport?.features.orEmpty().distinctBy { it.id() }.onEach { feature ->
            RoadMapMetrics.from(feature)?.let { feature.addStringProperty(MAP_QUALITY, it.quality.code) }
        }
    }

    // Shared road observations are fetched separately from the current trip.
    LaunchedEffect(viewport) {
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
    LaunchedEffect(loadedStyle, filter, showSpeed, isRecording) {
        loadedStyle?.applyFilters(filter, showSpeed, isRecording)
    }
    LaunchedEffect(map, loadedStyle, mapSize, mapTarget, targetPadding) {
        val currentMap = map ?: return@LaunchedEffect
        val target = mapTarget ?: return@LaunchedEffect
        if (loadedStyle == null || mapSize.width <= 0 || mapSize.height <= 0) return@LaunchedEffect
        val padding = minOf(targetPadding, mapSize.width / 4, mapSize.height / 4)
        currentMap.cameraPosition = when (target) {
            is MapTarget.Point -> CameraPosition.Builder()
                .target(LatLng(target.latitude, target.longitude)).zoom(target.zoom).build()
            is MapTarget.Bounds -> {
                val bounds = LatLngBounds.from(target.north, target.east, target.south, target.west)
                val camera = currentMap.getCameraForLatLngBounds(bounds, IntArray(4) { padding })
                if (camera != null) CameraPosition.Builder(camera).zoom(minOf(camera.zoom, target.maxZoom)).build()
                else CameraPosition.Builder().target(bounds.center).zoom(target.maxZoom).build()
            }
        }
        viewport.value = currentMap.viewportBbox()
        onMapTargetConsumed()
    }
    DisposableEffect(map, tapRadius, isRecording) {
        val currentMap = map ?: return@DisposableEffect onDispose {}
        val idleListener = MapLibreMap.OnCameraIdleListener { viewport.value = currentMap.viewportBbox() }
        val clickListener = MapLibreMap.OnMapClickListener { position ->
            val pixel = currentMap.projection.toScreenLocation(position)
            selection = currentMap.nearestRoad(pixel, tapRadius, isRecording)
            selection != null
        }
        currentMap.addOnMapClickListener(clickListener)
        currentMap.addOnCameraIdleListener(idleListener)
        onDispose {
            currentMap.removeOnMapClickListener(clickListener)
            currentMap.removeOnCameraIdleListener(idleListener)
        }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize().onSizeChanged { mapSize = it },
            factory = {
                mapView.apply {
                    getMapAsync { readyMap ->
                        readyMap.cameraPosition = START_POSITION
                        readyMap.uiSettings.setCompassMargins(0, compassTop, compassEnd, 0)
                        readyMap.setStyle(Style.Builder().fromUri(STYLE_URL)) { style ->
                            localizeLabels(style, language)
                            DetectionLayers.entries.forEach { style.addDetectionLayers(it) }
                            loadedStyle = style
                            viewport.value = readyMap.viewportBbox()
                        }
                        map = readyMap
                    }
                }
            },
        )
        val visibleBox by viewport.collectAsStateWithLifecycle()
        val notice = when {
            loadedStyle == null -> null
            visibleBox == null || pilotViewport?.hasMore == true -> R.string.map_zoom_for_more
            isRecording -> null
            unavailable -> R.string.map_unavailable
            pilotViewport != null && features.isEmpty() -> R.string.map_no_data
            else -> null
        }
        Column(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MapFilterBar(
                filter = filter,
                showSpeed = showSpeed,
                onFilter = {
                    filter = it
                    selection = null
                },
                onShowSpeed = { speedPreference = !showSpeed },
            )
            notice?.let { MapNotice(stringResource(it)) }
        }
        Column(
            // Leaves room for the filters above and for the map credits below.
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = 12.dp, top = 72.dp, end = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    selection?.let { RoadDetails(it) }
                    if (sync.pending.groups > 0) PendingUploads(sync.pending.groups, sync.message)
                    if (showLegend) MapLegend(filter, isRecording)
                }
                Column(Modifier.padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MapOrientationButton(orientation) {
                        orientation = it
                        preferences.edit().putString("orientation", it.key).apply()
                    }
                    MapLocationButton(
                        map, loadedStyle, mapSize, recorderStatus, mapView.pixelRatio,
                        orientation, followMode, onFollowModeChange,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LegendButton(showLegend) {
                    showLegend = !showLegend
                    preferences.edit().putBoolean("legend_open", showLegend).apply()
                }
                Spacer(Modifier.weight(1f))
                RecordingButton(isRecording)
            }
        }
    }
}

private fun MapLibreMap.nearestRoad(pixel: PointF, radius: Float, isRecording: Boolean): RoadSelection? {
    val area = RectF(pixel.x - radius, pixel.y - radius, pixel.x + radius, pixel.y + radius)
    val candidates = if (isRecording) {
        queryRenderedFeatures(area, DetectionLayers.LIVE.segments, DetectionLayers.SHARED.segments)
    } else queryRenderedFeatures(area, DetectionLayers.SHARED.segments)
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
    val west = bounds.longitudeWest
    val east = bounds.longitudeEast
    val south = bounds.latitudeSouth
    val north = bounds.latitudeNorth
    if (west !in -180.0..180.0 || east !in -180.0..180.0 ||
        east - west !in 0.000001..1.0 || north - south !in 0.000001..1.0
    ) return null
    return "$west,$south,$east,$north"
}

private val PillShape = RoundedCornerShape(percent = 50)

@Composable
private fun MapSurface(modifier: Modifier = Modifier, shape: Shape = PillShape, content: @Composable () -> Unit) {
    Surface(modifier, shape = shape, shadowElevation = 3.dp, content = content)
}

/** Which obstacles to show and whether to label speeds. Wraps when large text does not fit in one line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MapFilterBar(
    filter: MapFilter,
    showSpeed: Boolean,
    onFilter: (MapFilter) -> Unit,
    onShowSpeed: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MapSurface {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(3.dp).selectableGroup()) {
                MapFilter.entries.forEach { option ->
                    PillOption(
                        label = stringResource(option.label),
                        selected = filter == option,
                        modifier = Modifier.selectable(filter == option, role = Role.RadioButton) { onFilter(option) },
                    )
                }
            }
        }
        val speedLabel = stringResource(R.string.map_show_speed)
        MapSurface {
            PillOption(
                label = stringResource(R.string.map_speed_unit),
                selected = showSpeed,
                modifier = Modifier
                    .toggleable(showSpeed, role = Role.Switch) { onShowSpeed() }
                    .semantics { contentDescription = speedLabel },
                outerPadding = 3.dp,
            )
        }
    }
}

@Composable
private fun PillOption(label: String, selected: Boolean, modifier: Modifier, outerPadding: Dp = 0.dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .padding(outerPadding)
            .clip(PillShape)
            .background(if (selected) colors.primary else ComposeColor.Transparent)
            .then(modifier)
            .heightIn(min = 40.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

@Composable
private fun MapNotice(text: String) {
    MapSurface(shape = RoundedCornerShape(18.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun LegendButton(expanded: Boolean, onClick: () -> Unit) {
    val state = stringResource(if (expanded) R.string.map_hide_legend else R.string.map_show_legend)
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.semantics { onClick(label = state, action = null) },
        shape = PillShape,
        color = if (expanded) colors.primaryContainer else colors.surface,
        shadowElevation = 3.dp,
    ) {
        Row(
            Modifier.heightIn(min = 40.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QualityScale(Modifier.width(24.dp).height(7.dp))
            Text(stringResource(R.string.map_legend), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun QualityScale(modifier: Modifier = Modifier) {
    Row(modifier.clip(PillShape)) {
        RoadQuality.entries.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(ComposeColor(it.color))) }
    }
}

@Composable
private fun MapLegend(filter: MapFilter, isRecording: Boolean) {
    MapSurface(shape = RoundedCornerShape(14.dp)) {
        Column(
            Modifier.widthIn(min = 232.dp).width(IntrinsicSize.Max).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QualityScale(Modifier.fillMaxWidth().height(6.dp))
            Row {
                RoadQuality.entries.forEach {
                    Text(
                        stringResource(it.labelRes),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                EventType.entries.filter { filter.event == null || it == filter.event }.forEach { type ->
                    LegendRow(ComposeColor(type.color), stringResource(type.labelRes), isLine = false)
                }
            }
            if (isRecording) Text(stringResource(R.string.map_current_trip), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PendingUploads(blocks: Int, message: Int?) {
    MapSurface(shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                pluralStringResource(R.plurals.map_pending_upload_blocks, blocks, blocks),
                style = MaterialTheme.typography.labelMedium,
            )
            message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun RoadDetails(selection: RoadSelection) {
    MapSurface(shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val source = if (selection.isLive) R.string.map_live_segment else R.string.map_shared_segment
            Text(stringResource(source), style = MaterialTheme.typography.labelMedium)
            LegendRow(ComposeColor(selection.quality.color), stringResource(selection.quality.labelRes), isLine = true)
            val details = MaterialTheme.typography.bodyMedium
            Text(stringResource(R.string.map_mean_speed_value, selection.meanSpeedKmh), style = details)
            selection.sharedMetrics?.let { metrics ->
                Text(stringResource(R.string.map_obstacle_counts, metrics.potholes, metrics.speedBumps), style = details)
                Text(stringResource(R.string.map_penalty_points, metrics.penaltyPoints), style = details)
            }
        }
    }
}

@Composable
private fun LegendRow(color: ComposeColor, label: String, isLine: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .size(width = if (isLine) 18.dp else 10.dp, height = if (isLine) 5.dp else 10.dp)
                .background(color, if (isLine) RoundedCornerShape(2.dp) else CircleShape)
                .then(if (isLine) Modifier else Modifier.border(1.dp, ComposeColor.White, CircleShape)),
        )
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

private fun Style.applyFilters(filter: MapFilter, showSpeed: Boolean, isRecording: Boolean) {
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
        getLayerAs<LineLayer>(layers.segments)?.setFilter(lines)
        getLayerAs<CircleLayer>(layers.events)?.setFilter(eventFilter)
        getLayerAs<SymbolLayer>(layers.speed)?.apply {
            setFilter(if (layers == DetectionLayers.LIVE) {
                Expression.eq(Expression.get("kind"), Expression.literal("speed"))
            } else lines)
            val visible = showSpeed && (layers == DetectionLayers.LIVE) == isRecording
            setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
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
