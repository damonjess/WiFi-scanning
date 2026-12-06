package com.damon.wifiaudit.ui.map

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.preference.PreferenceManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.damon.wifiaudit.scan.ScanStatusRepository
import com.damon.wifiaudit.ui.theme.TextMuted
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Overlay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapTabScreen(
    viewModel: MapViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    onNavigateToDevice: (macAddress: String, type: String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val wifiPoints by viewModel.wifiPoints.collectAsState()
    val blePoints by viewModel.blePoints.collectAsState()
    val ringPoints by viewModel.ringPoints.collectAsState()
    val total by viewModel.totalPoints.collectAsState()
    val showWifi by viewModel.showWifi.collectAsState()
    val showBle by viewModel.showBle.collectAsState()
    val showRing by viewModel.showRing.collectAsState()
    val selected by viewModel.selectedPoint.collectAsState()
    val liveSnapshot by ScanStatusRepository.snapshot.collectAsState()

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var liveLocationOverlay by remember { mutableStateOf<LiveLocationOverlay?>(null) }
    var followLiveLocation by remember { mutableStateOf(true) }
    var initialHistoricViewportApplied by remember { mutableStateOf(false) }
    var expandedClusterId by remember { mutableStateOf<Long?>(null) }
    val clusters = remember(wifiPoints, blePoints, ringPoints, showWifi, showBle, showRing) {
        val visibleWifi = (if (showWifi) wifiPoints else emptyList()).filter(::hasValidMapCoordinate)
        val visibleBle = (if (showBle) blePoints else emptyList()).filter(::hasValidMapCoordinate)
        val visibleRing = (if (showRing) ringPoints else emptyList()).filter(::hasValidMapCoordinate)
        buildLocationClusters(visibleWifi + visibleBle + visibleRing)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSheet by remember { mutableStateOf(false) }

    LaunchedEffect(selected) { showSheet = selected != null }

    // Init osmdroid once
    LaunchedEffect(Unit) {
        Configuration.getInstance().load(
            context,
            PreferenceManager.getDefaultSharedPreferences(context)
        )
        Configuration.getInstance().userAgentValue = context.packageName
    }

    // Lifecycle
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapViewRef?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapViewRef?.onDetach()
        }
    }

    // The collapsed layer draws one numbered marker per recorded location,
    // rather than every Wi-Fi/BLE reading. This removes thousands of paths and
    // bitmaps from the render loop, which keeps map pan and zoom responsive.
    LaunchedEffect(mapViewRef, clusters, expandedClusterId) {
        val map = mapViewRef ?: return@LaunchedEffect
        val toRemove = map.overlays.filter { it is Marker || it is Polyline }
        if (toRemove.isNotEmpty()) {
            map.overlays.removeAll(toRemove)
        }

        val expandedCluster = clusters.firstOrNull { it.id == expandedClusterId }
        if (expandedCluster == null && expandedClusterId != null) {
            expandedClusterId = null
        }

        if (expandedCluster != null) {
            val expandedPoints = expandedCluster.points
                .asSequence()
                .sortedByDescending { it.rssi }
                .take(MAX_EXPANDED_MARKERS)
                .toList()
                    expandedPoints.forEachIndexed { index, point ->
                map.overlays.add(
                    createMarker(
                        map = map,
                        pt = point,
                        pointType = point.type,
                        displayPosition = spiderfyPosition(expandedCluster, index, expandedPoints.size),
                    )
                )
            }
        } else {
            clusters.take(MAX_VISIBLE_CLUSTERS).forEach { cluster ->
                map.overlays.add(createClusterMarker(map, cluster) {
                    expandedClusterId = cluster.id
                    val centre = GeoPoint(cluster.latitude, cluster.longitude)
                    map.controller.animateTo(centre, map.zoomLevelDouble.coerceAtLeast(EXPANDED_CLUSTER_ZOOM), 250L)
                })
            }
        }

        // Fit historical data only once. Later database updates must never pull
        // the camera away from the user while they navigate the map.
        if (!initialHistoricViewportApplied && clusters.isNotEmpty()) {
            initialHistoricViewportApplied = true
            val bounds = BoundingBox(
                clusters.maxOf { it.latitude },
                clusters.maxOf { it.longitude },
                clusters.minOf { it.latitude },
                clusters.minOf { it.longitude }
            )
            map.post { map.zoomToBoundingBox(bounds, true, 100, 18.0, 500L) }
        }
        map.postInvalidate()
    }

    // Follow the actual validated GPS fix from the running scanner. Historical
    // scan markers are never used for this action, so Locate Me cannot snap to
    // an old home-address observation.
    LaunchedEffect(
        mapViewRef,
        liveSnapshot.latitude,
        liveSnapshot.longitude,
        liveSnapshot.locationTimeMillis,
        followLiveLocation
    ) {
        val map = mapViewRef ?: return@LaunchedEffect
        if (!liveSnapshot.hasUsableLiveLocation()) return@LaunchedEffect

        val point = GeoPoint(liveSnapshot.latitude!!, liveSnapshot.longitude!!)
        map.post {
            val overlay = liveLocationOverlay ?: LiveLocationOverlay().also {
                map.overlays.add(it)
                liveLocationOverlay = it
            }
            overlay.position = point
            if (followLiveLocation) {
                map.controller.animateTo(point, map.zoomLevelDouble.coerceAtLeast(17.0), 350L)
            }
            map.invalidate()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // OSM Map
        AndroidView(
            factory = { ctx ->
                MapView(ctx).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    isTilesScaledToDpi = true
                    controller.setZoom(15.0)
                    mapViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { /* overlays handled by LaunchedEffect */ }
        )

        // --- TOP BAR ---
        Surface(
            color = Color(0xFF1A1A23).copy(alpha = 0.95f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = 48.dp, start = 16.dp, end = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Map Points & Filters",
                        fontSize = 12.sp,
                        color = TextMuted,
                        fontWeight = FontWeight.Medium
                    )
                    Surface(
                        color = Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "$total pts",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = showWifi,
                        onClick = { viewModel.toggleWifi() },
                        label = { Text("WiFi ${wifiPoints.size}", fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(Icons.Default.Wifi, null, tint = Color(0xFF00BCD4), modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF00BCD4).copy(alpha = 0.15f),
                            selectedLabelColor = Color(0xFF00BCD4)
                        ),
                        modifier = Modifier.height(32.dp)
                    )

                    FilterChip(
                        selected = showBle,
                        onClick = { viewModel.toggleBle() },
                        label = { Text("BLE ${blePoints.size}", fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(Icons.Default.Bluetooth, null, tint = Color(0xFFE040FB), modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFE040FB).copy(alpha = 0.15f),
                            selectedLabelColor = Color(0xFFE040FB)
                        ),
                        modifier = Modifier.height(32.dp)
                    )

                    FilterChip(
                        selected = showRing,
                        onClick = { viewModel.toggleRing() },
                        label = { Text("Ring ${ringPoints.size}", fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(Icons.Default.Videocam, null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFFF6B6B).copy(alpha = 0.15f),
                            selectedLabelColor = Color(0xFFFF6B6B)
                        ),
                        modifier = Modifier.height(32.dp)
                    )
                }
            }
        }

        // --- COMPACT LEGEND (bottom-left, clear of the filter card) ---
        CompactLegend(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 24.dp)
        )

        // OSM tile usage policy requires visible attribution.
        Text(
            text = "© OpenStreetMap contributors",
            fontSize = 9.sp,
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 4.dp)
        )

        // --- RIGHT CONTROLS ---
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 16.dp, top = 160.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MapControlButton(Icons.Default.MyLocation) {
                followLiveLocation = true
                if (liveSnapshot.hasUsableLiveLocation()) {
                    val point = GeoPoint(liveSnapshot.latitude!!, liveSnapshot.longitude!!)
                    val map = mapViewRef
                    if (map != null) {
                        map.post {
                            map.controller.animateTo(point, map.zoomLevelDouble.coerceAtLeast(17.0), 350L)
                        }
                    }
                }
            }
            if (expandedClusterId != null) {
                MapControlButton(Icons.Default.Close) { expandedClusterId = null }
            }
            MapControlButton(Icons.Default.Add) { mapViewRef?.controller?.zoomIn() }
            MapControlButton(Icons.Default.Remove) { mapViewRef?.controller?.zoomOut() }
        }

        // --- EMPTY STATE ---
        if (total == 0) {
            Surface(
                color = Color(0xFF0F0F15).copy(alpha = 0.9f),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.Center)
            ) {
                Column(
                    modifier = Modifier.padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.Map, null, tint = Color(0xFF8C9EFF), modifier = Modifier.size(48.dp))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("No wardriving data yet", color = Color.White, fontSize = 16.sp)
                    Text(
                        "Scan with GPS enabled to populate the map.",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }

    // --- BOTTOM SHEET (Modal, not fixed overlay) ---
    if (showSheet && selected != null) {
        ModalBottomSheet(
            onDismissRequest = {
                showSheet = false
                viewModel.selectPoint(null)
            },
            sheetState = sheetState,
            containerColor = Color(0xFF1A1A23),
            scrimColor = Color.Black.copy(alpha = 0.3f)
        ) {
            PointDetailContent(
                point = selected!!,
                onDismiss = {
                    showSheet = false
                    viewModel.selectPoint(null)
                },
                onOpenDevice = { mac, type ->
                    showSheet = false
                    viewModel.selectPoint(null)
                    onNavigateToDevice(mac, type) // <-- NAVIGATION WIRED
                }
            )
        }
    }
}

private const val MAX_VISIBLE_CLUSTERS = 350
private const val MAX_EXPANDED_MARKERS = 120
private const val EXPANDED_CLUSTER_ZOOM = 18.0
private const val METERS_PER_DEGREE_LATITUDE = 111_320.0

private data class LocationCluster(
    val id: Long,
    val latitude: Double,
    val longitude: Double,
    val points: List<MapViewModel.MapPoint>,
) {
    val wifiCount: Int get() = points.count { it.type == MapViewModel.PointType.WIFI }
    val bleCount: Int get() = points.count { it.type == MapViewModel.PointType.BLE }
    val ringCount: Int get() = points.count { it.type == MapViewModel.PointType.RING }
    val strongestPoint: MapViewModel.MapPoint get() = points.maxBy { it.rssi }
}

private fun hasValidMapCoordinate(point: MapViewModel.MapPoint): Boolean =
    point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0

/**
 * A scan cycle stores all radio observations under the same location ID. Group
 * by that ID so a numbered marker represents a real capture location, not an
 * arbitrary screen-space bucket that changes while a user is panning.
 */
private fun buildLocationClusters(points: List<MapViewModel.MapPoint>): List<LocationCluster> =
    points.groupBy { it.locationId }
        .map { (locationId, locationPoints) ->
            val latest = locationPoints.maxBy { it.timestamp }
            LocationCluster(
                id = locationId,
                latitude = latest.latitude,
                longitude = latest.longitude,
                points = locationPoints,
            )
        }
        .sortedByDescending { it.points.maxOf { point -> point.timestamp } }

private fun createClusterMarker(
    map: MapView,
    cluster: LocationCluster,
    onExpand: () -> Unit,
): Marker = Marker(map).apply {
    position = GeoPoint(cluster.latitude, cluster.longitude)
    icon = createClusterIcon(map.context, cluster)
    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
    title = buildString {
        append("${cluster.points.size} readings")
        append(" • ${cluster.wifiCount} WiFi")
        append(" • ${cluster.bleCount} BLE")
        if (cluster.ringCount > 0) append(" • ${cluster.ringCount} Ring")
        append("\\nTap to expand this location")
    }
    setOnMarkerClickListener { _, _ ->
        onExpand()
        true
    }
}

private fun createClusterIcon(context: Context, cluster: LocationCluster): BitmapDrawable {
    val diameter = 76
    val bitmap = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = clusterColor(cluster)
    }
    val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = if (cluster.points.size >= 100) 22f else 28f
        typeface = Typeface.DEFAULT_BOLD
    }
    val centre = diameter / 2f
    canvas.drawCircle(centre, centre, 34f, fillPaint)
    canvas.drawCircle(centre, centre, 34f, ringPaint)
    val baseline = centre - (textPaint.ascent() + textPaint.descent()) / 2f
    canvas.drawText(cluster.points.size.toString(), centre, baseline, textPaint)
    return BitmapDrawable(context.resources, bitmap)
}

private fun clusterColor(cluster: LocationCluster): Int {
    // The cluster colour remains data-driven: it is the radio type and signal
    // band of the strongest observation captured at that GPS location.
    val strongest = cluster.strongestPoint
    return markerColor(
        rssi = strongest.rssi,
        pointType = strongest.type
    ).toArgb()
}

private fun markerColor(rssi: Int, pointType: MapViewModel.PointType): Color = when (pointType) {
    MapViewModel.PointType.WIFI -> {
        when {
            rssi >= -50 -> Color(0xFF00E676)
            rssi >= -70 -> Color(0xFF00BCD4)
            else -> Color(0xFF01579B)
        }
    }
    MapViewModel.PointType.BLE -> {
        when {
            rssi >= -50 -> Color(0xFFEA80FC)
            rssi >= -70 -> Color(0xFFE040FB)
            else -> Color(0xFFAA00FF)
        }
    }
    MapViewModel.PointType.RING -> {
        when {
            rssi >= -50 -> Color(0xFFFF5252)
            rssi >= -70 -> Color(0xFFFF6B6B)
            else -> Color(0xFFC62828)
        }
    }
}

/** Renders the device’s current GPS position independently of scan markers. */
private class LiveLocationOverlay : Overlay() {
    var position: GeoPoint? = null

    private val accuracyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(48, 33, 150, 243)
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(33, 150, 243)
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val currentPosition = position ?: return
        val pixel = mapView.projection.toPixels(currentPosition, null) ?: return
        canvas.drawCircle(pixel.x.toFloat(), pixel.y.toFloat(), 26f, accuracyPaint)
        canvas.drawCircle(pixel.x.toFloat(), pixel.y.toFloat(), 10f, corePaint)
        canvas.drawCircle(pixel.x.toFloat(), pixel.y.toFloat(), 10f, outlinePaint)
    }
}

/**
 * Spreads individual readings in a compact radial layout around their shared
 * GPS fix. The data remains tied to the original coordinate in the detail
 * sheet, while the visual offset makes each coloured reading tappable.
 */
private fun spiderfyPosition(cluster: LocationCluster, index: Int, total: Int): GeoPoint {
    if (total <= 1) return GeoPoint(cluster.latitude, cluster.longitude)

    val markersPerRing = 12
    val ring = index / markersPerRing
    val slot = index % markersPerRing
    val slotsInRing = minOf(markersPerRing, total - ring * markersPerRing)
    val angle = (2.0 * Math.PI * slot / slotsInRing) + (ring * 0.45)
    val radiusMeters = 8.0 + ring * 5.0
    val latitudeOffset = radiusMeters * kotlin.math.cos(angle) / METERS_PER_DEGREE_LATITUDE
    val longitudeScale = METERS_PER_DEGREE_LATITUDE * kotlin.math.cos(Math.toRadians(cluster.latitude))
    val longitudeOffset = radiusMeters * kotlin.math.sin(angle) / longitudeScale.coerceAtLeast(1.0)
    return GeoPoint(cluster.latitude + latitudeOffset, cluster.longitude + longitudeOffset)
}

// --- Marker factory ---
private fun createMarker(
    map: MapView,
    pt: MapViewModel.MapPoint,
    pointType: MapViewModel.PointType,
    displayPosition: GeoPoint = GeoPoint(pt.latitude, pt.longitude),
): Marker {
    return Marker(map).apply {
        position = displayPosition
        icon = createRssiDot(map.context, pt.rssi, pointType)
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        title = "${pt.name}\n${pt.macAddress}\n${pt.rssi} dBm"
        setOnMarkerClickListener { _, _ ->
            // Access ViewModel through a shared holder or callback
            // Since Marker callback doesn't easily reach Compose, we use a static bridge
            MapMarkerBridge.pendingSelection = pt
            true
        }
    }
}

// Bridge to communicate marker taps back to Compose
object MapMarkerBridge {
    var onSelect: ((MapViewModel.MapPoint) -> Unit)? = null
    var pendingSelection: MapViewModel.MapPoint? = null
        set(value) {
            field = value
            value?.let { onSelect?.invoke(it) }
        }
}

// In your ViewModel init or LaunchedEffect, set the bridge:
// MapMarkerBridge.onSelect = { pt -> viewModel.selectPoint(pt) }

// --- Dot drawable ---
private fun createRssiDot(context: Context, rssi: Int, pointType: MapViewModel.PointType): BitmapDrawable {
    val size = 56
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    val color = markerColor(rssi, pointType)

    paint.color = color.copy(alpha = 0.3f).toArgb()
    canvas.drawCircle(size / 2f, size / 2f, size / 2f - 2f, paint)

    paint.color = color.toArgb()
    canvas.drawCircle(size / 2f, size / 2f, size / 4f, paint)

    paint.color = Color.White.copy(alpha = 0.9f).toArgb()
    canvas.drawCircle(size / 2f, size / 2f, size / 10f, paint)

    return BitmapDrawable(context.resources, bitmap)
}

@Composable
private fun MapControlButton(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = Color(0xFF1A1A23).copy(alpha = 0.9f),
        modifier = Modifier.size(44.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun CompactLegend(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = Color(0xFF1A1A23).copy(alpha = 0.9f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { expanded = !expanded }
            ) {
                Text("Signal", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.Gray,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    LegendRow(Color(0xFF00E676), "Strong (-50+)")
                    LegendRow(Color(0xFF00BCD4), "Fair (-50 to -70)")
                    LegendRow(Color(0xFF01579B), "Weak (< -70)")
                    HorizontalDivider(color = Color.White.copy(alpha = 0.1f), modifier = Modifier.padding(vertical = 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(8.dp).background(Color(0xFF00BCD4), CircleShape))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("WiFi", fontSize = 10.sp, color = Color.White.copy(alpha = 0.7f))
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(modifier = Modifier.size(8.dp).background(Color(0xFFE040FB), CircleShape))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("BLE", fontSize = 10.sp, color = Color.White.copy(alpha = 0.7f))
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(modifier = Modifier.size(8.dp).background(Color(0xFFFF6B6B), CircleShape))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Ring", fontSize = 10.sp, color = Color.White.copy(alpha = 0.7f))
                    }
                    Text(
                        "Numbered dots group readings. Tap one to expand.",
                        fontSize = 10.sp,
                        color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendRow(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Box(modifier = Modifier.size(8.dp).background(color, CircleShape))
        Spacer(modifier = Modifier.width(6.dp))
        Text(label, fontSize = 10.sp, color = Color.White.copy(alpha = 0.8f))
    }
}

@Composable
private fun PointDetailContent(
    point: MapViewModel.MapPoint,
    onDismiss: () -> Unit,
    onOpenDevice: (mac: String, type: String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.width(36.dp).height(4.dp).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(2.dp)))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val iconColor = when (point.type) {
                    MapViewModel.PointType.WIFI -> Color(0xFF00BCD4)
                    MapViewModel.PointType.BLE -> Color(0xFFE040FB)
                    MapViewModel.PointType.RING -> Color(0xFFFF6B6B)
                }
                val icon = when (point.type) {
                    MapViewModel.PointType.WIFI -> Icons.Default.Wifi
                    MapViewModel.PointType.BLE -> Icons.Default.Bluetooth
                    MapViewModel.PointType.RING -> Icons.Default.Videocam
                }
                Icon(
                    icon,
                    null,
                    tint = iconColor,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(point.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(point.macAddress, fontSize = 12.sp, color = Color.Gray, fontFamily = FontFamily.Monospace)
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, null, tint = Color.Gray)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            StatColumn("RSSI", "${point.rssi} dBm", rssiColor(point.rssi))
            StatColumn("Lat", String.format("%.5f", point.latitude), Color.White)
            StatColumn("Lng", String.format("%.5f", point.longitude), Color.White)
        }

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = {
                val type = when (point.type) {
                    MapViewModel.PointType.WIFI -> "WIFI"
                    MapViewModel.PointType.BLE -> "BLE"
                    MapViewModel.PointType.RING -> "RING"
                }
                onOpenDevice(point.macAddress, type)
            },
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C9EFF)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Open Device Details", fontWeight = FontWeight.SemiBold, color = Color.Black)
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = valueColor)
        Text(label, fontSize = 10.sp, color = Color.Gray)
    }
}

private fun rssiColor(rssi: Int) = when {
    rssi >= -50 -> Color(0xFF00E676)
    rssi >= -70 -> Color(0xFF00BCD4)
    else -> Color(0xFFFF3D00)
}
