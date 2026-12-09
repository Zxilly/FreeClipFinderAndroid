package dev.zxilly.freeclipfinder.ui.devices

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.view.MotionEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.LocalUiPreferences
import dev.zxilly.freeclipfinder.ui.theme.MapApp
import java.io.File
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon

/**
 * Interactive embedded map powered by osmdroid (zero API key, zero GMS).
 * Automatically renders Amap Retina GCJ-02 tiles inside Mainland China (exact road alignment)
 * and CartoDB Retina WGS-84 tiles outside China or when Google Maps is selected.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
internal fun EmbeddedLocationMap(
    positions: List<Position>,
    selectedIndex: Int,
    recenterToken: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dark = LocalFinderColors.current.dark
    val mapPref = LocalUiPreferences.current.map
    val primaryColor = MaterialTheme.colorScheme.primary.toArgb()
    val secondaryColor = MaterialTheme.colorScheme.outline.toArgb()

    val selected = positions.getOrNull(selectedIndex) ?: positions.firstOrNull() ?: return
    val useAmap = useAmapTiles(selected.wgs84, mapPref)

    remember(context) {
        configureOsmdroid(context)
        true
    }

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    val primaryIcon = remember(context, primaryColor) { createBeaconDrawable(context, primaryColor, selected = true) }
    val secondaryIcon = remember(context, secondaryColor) { createBeaconDrawable(context, secondaryColor, selected = false) }

    DisposableEffect(lifecycleOwner, mapViewRef) {
        val mapView = mapViewRef
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView?.onPause()
            mapView?.onDetach()
        }
    }

    LaunchedEffect(mapViewRef, selected.wgs84, selected.gcj02, useAmap, recenterToken) {
        val mapView = mapViewRef ?: return@LaunchedEffect
        val target = selected.geoPoint(useAmap)
        mapView.controller.setZoom(DEFAULT_ZOOM)
        mapView.controller.animateTo(target, DEFAULT_ZOOM, 350L)
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            MapView(ctx).apply {
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 4.0
                maxZoomLevel = 19.0
                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        }

                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    false
                }
                applyTileSource(this, useAmap, dark)
                controller.setZoom(DEFAULT_ZOOM)
                controller.setCenter(selected.geoPoint(useAmap))
                onResume()
                mapViewRef = this
            }
        },
        update = { mapView ->
            applyTileSource(mapView, useAmap, dark)
            updateOverlays(
                mapView = mapView,
                positions = positions,
                selectedIndex = selectedIndex,
                useAmap = useAmap,
                primaryColor = primaryColor,
                primaryIcon = primaryIcon,
                secondaryIcon = secondaryIcon
            )
            mapView.invalidate()
        }
    )
}

private fun configureOsmdroid(context: Context) {
    val config = Configuration.getInstance()
    config.userAgentValue = context.packageName
    val base = File(context.cacheDir, "osmdroid")
    val tiles = File(base, "tiles")
    base.mkdirs()
    tiles.mkdirs()
    config.osmdroidBasePath = base
    config.osmdroidTileCache = tiles
}

private fun useAmapTiles(wgs: Point, preference: MapApp): Boolean {
    if (preference == MapApp.GOOGLE) return false
    val inChina = wgs.longitude in 73.66..135.05 && wgs.latitude in 3.86..53.55
    return preference == MapApp.AMAP || inChina
}

private fun Position.geoPoint(useAmap: Boolean): GeoPoint {
    val point = if (useAmap) gcj02 else wgs84
    return GeoPoint(point.latitude, point.longitude)
}

private fun applyTileSource(mapView: MapView, useAmap: Boolean, dark: Boolean) {
    val desiredSource = when {
        useAmap -> AMAP_RETINA_SOURCE
        dark -> CARTO_DARK_SOURCE
        else -> CARTO_LIGHT_SOURCE
    }
    if (mapView.tileProvider.tileSource.name() != desiredSource.name()) {
        mapView.setTileSource(desiredSource)
    }
    mapView.overlayManager.tilesOverlay.setColorFilter(
        if (useAmap && dark) DARK_MAP_FILTER else null
    )
}

private fun updateOverlays(
    mapView: MapView,
    positions: List<Position>,
    selectedIndex: Int,
    useAmap: Boolean,
    primaryColor: Int,
    primaryIcon: BitmapDrawable,
    secondaryIcon: BitmapDrawable
) {
    mapView.overlays.clear()
    val selected = positions.getOrNull(selectedIndex) ?: positions.firstOrNull() ?: return
    val center = selected.geoPoint(useAmap)

    val accuracyMeters = (selected.accuracy ?: 25.0).coerceIn(10.0, 500.0)
    val circle = Polygon(mapView).apply {
        points = Polygon.pointsAsCircle(center, accuracyMeters)
        fillPaint.color = withAlpha(primaryColor, 0x26)
        outlinePaint.color = withAlpha(primaryColor, 0x99)
        outlinePaint.strokeWidth = 2.5f
        infoWindow = null
    }
    mapView.overlays.add(circle)

    positions.forEachIndexed { index, position ->
        if (index == selectedIndex) return@forEachIndexed
        val marker = Marker(mapView).apply {
            this.position = position.geoPoint(useAmap)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = secondaryIcon
            infoWindow = null
        }
        mapView.overlays.add(marker)
    }

    val selectedMarker = Marker(mapView).apply {
        this.position = center
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        icon = primaryIcon
        infoWindow = null
    }
    mapView.overlays.add(selectedMarker)
}

private fun createBeaconDrawable(context: Context, color: Int, selected: Boolean): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val sizeDp = if (selected) 26f else 16f
    val sizePx = (sizeDp * density).toInt().coerceAtLeast(16)
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (selected) {
        paint.color = withAlpha(AndroidColor.BLACK, 0x38)
        canvas.drawCircle(cx, cy + 1.5f * density, cx - 1.5f * density, paint)
    }
    paint.color = AndroidColor.WHITE
    canvas.drawCircle(cx, cy, cx - 2f * density, paint)
    paint.color = color
    canvas.drawCircle(cx, cy, cx - (if (selected) 5f else 4f) * density, paint)
    return BitmapDrawable(context.resources, bitmap)
}

private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

private const val DEFAULT_ZOOM = 16.5

private val AMAP_RETINA_SOURCE = object : OnlineTileSourceBase(
    "AmapRetina",
    3,
    18,
    512,
    ".png",
    arrayOf(
        "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=2&style=8",
        "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=2&style=8",
        "https://webrd03.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=2&style=8",
        "https://webrd04.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=2&style=8"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "$baseUrl&x=$x&y=$y&z=$z"
    }
}

private val CARTO_LIGHT_SOURCE = object : OnlineTileSourceBase(
    "CartoVoyager",
    3,
    19,
    512,
    "@2x.png",
    arrayOf(
        "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://c.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://d.basemaps.cartocdn.com/rastertiles/voyager/"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "$baseUrl$z/$x/$y@2x.png"
    }
}

private val CARTO_DARK_SOURCE = object : OnlineTileSourceBase(
    "CartoDarkMatter",
    3,
    19,
    512,
    "@2x.png",
    arrayOf(
        "https://a.basemaps.cartocdn.com/rastertiles/dark_all/",
        "https://b.basemaps.cartocdn.com/rastertiles/dark_all/",
        "https://c.basemaps.cartocdn.com/rastertiles/dark_all/",
        "https://d.basemaps.cartocdn.com/rastertiles/dark_all/"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "$baseUrl$z/$x/$y@2x.png"
    }
}

// Luminance-inverted + 180-degree hue-rotated color matrix for crisp dark-mode map tiles.
private val DARK_MAP_FILTER = ColorMatrixColorFilter(
    ColorMatrix(
        floatArrayOf(
            -0.574f, 1.430f, 0.144f, 0f, 0f,
            0.426f, 0.430f, 0.144f, 0f, 0f,
            0.426f, 1.430f, -0.856f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    ).apply {
        val invert = ColorMatrix(
            floatArrayOf(
                -0.88f, 0f, 0f, 0f, 252f,
                0f, -0.88f, 0f, 0f, 256f,
                0f, 0f, -0.88f, 0f, 262f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        postConcat(invert)
    }
)
