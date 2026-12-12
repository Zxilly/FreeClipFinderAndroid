package dev.zxilly.freeclipfinder.ui.devices

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point as ScreenPoint
import android.view.MotionEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.zxilly.freeclipfinder.BuildConfig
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
import org.osmdroid.views.overlay.Overlay

/**
 * Interactive embedded map powered by osmdroid (zero API key, zero GMS).
 * Automatically renders Amap GCJ-02 tiles inside Mainland China (exact road alignment)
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

    val mapHolder = remember { arrayOfNulls<MapView>(1) }
    val overlay = remember(context) { LocationBeaconOverlay(context.resources.displayMetrics.density) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapHolder[0]?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapHolder[0]?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(selected.wgs84, selected.gcj02, useAmap, recenterToken) {
        val mapView = mapHolder[0] ?: return@LaunchedEffect
        val target = selected.geoPoint(useAmap)
        mapView.controller.animateTo(target, DEFAULT_ZOOM, 350L)
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            MapView(ctx).apply {
                setUseDataConnection(true)
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 4.0
                maxZoomLevel = 18.0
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
                overlay.update(positions, selectedIndex, useAmap, primaryColor, secondaryColor)
                overlays.add(overlay)
                controller.setZoom(DEFAULT_ZOOM)
                controller.setCenter(selected.geoPoint(useAmap))
                onResume()
                mapHolder[0] = this
            }
        },
        update = { mapView ->
            applyTileSource(mapView, useAmap, dark)
            overlay.update(positions, selectedIndex, useAmap, primaryColor, secondaryColor)
            mapView.invalidate()
        },
        onRelease = { mapView ->
            mapHolder[0] = null
            mapView.onPause()
            mapView.onDetach()
        }
    )
}

private fun configureOsmdroid(context: Context) {
    val config = Configuration.getInstance()
    config.userAgentValue = "FreeClipFinder/${BuildConfig.VERSION_NAME} (Android)"
    config.tileDownloadThreads = 6
    config.tileFileSystemThreads = 4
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
        useAmap -> AMAP_ROAD_SOURCE
        dark -> CARTO_DARK_SOURCE
        else -> CARTO_LIGHT_SOURCE
    }
    if (mapView.tileProvider.tileSource.name() != desiredSource.name()) {
        mapView.setTileSource(desiredSource)
    }
    val overlay = mapView.overlayManager.tilesOverlay
    overlay.loadingBackgroundColor = if (dark) 0xFF161B22.toInt() else 0xFFEFEFEF.toInt()
    overlay.loadingLineColor = if (dark) 0xFF262C36.toInt() else 0xFFDADADA.toInt()
    overlay.setColorFilter(if (useAmap && dark) DARK_MAP_FILTER else null)
}

private class LocationBeaconOverlay(private val density: Float) : Overlay() {
    private var positions: List<Position> = emptyList()
    private var selectedIndex: Int = 0
    private var useAmap: Boolean = true
    private var primaryColor: Int = 0xFF3B82F6.toInt()
    private var secondaryColor: Int = 0xFF6B7280.toInt()

    private val screenPoint = ScreenPoint()
    private val accuracyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accuracyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = withAlpha(AndroidColor.BLACK, 0x40)
    }
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = AndroidColor.WHITE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun update(
        positions: List<Position>,
        selectedIndex: Int,
        useAmap: Boolean,
        primaryColor: Int,
        secondaryColor: Int
    ) {
        this.positions = positions
        this.selectedIndex = selectedIndex
        this.useAmap = useAmap
        this.primaryColor = primaryColor
        this.secondaryColor = secondaryColor
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || positions.isEmpty()) return
        val projection = mapView.projection
        val selected = positions.getOrNull(selectedIndex) ?: positions.first()
        val selectedGeo = selected.geoPoint(useAmap)
        projection.toPixels(selectedGeo, screenPoint)
        val cx = screenPoint.x.toFloat()
        val cy = screenPoint.y.toFloat()

        val accuracyMeters = (selected.accuracy ?: 25.0).coerceIn(10.0, 500.0).toFloat()
        val radiusPx = projection.metersToPixels(accuracyMeters, selectedGeo.latitude, mapView.zoomLevelDouble)
            .coerceIn(18f * density, 140f * density)

        accuracyFillPaint.color = withAlpha(primaryColor, 0x26)
        accuracyStrokePaint.color = withAlpha(primaryColor, 0x88)
        canvas.drawCircle(cx, cy, radiusPx, accuracyFillPaint)
        canvas.drawCircle(cx, cy, radiusPx, accuracyStrokePaint)

        positions.forEachIndexed { index, item ->
            if (index == selectedIndex) return@forEachIndexed
            projection.toPixels(item.geoPoint(useAmap), screenPoint)
            val sx = screenPoint.x.toFloat()
            val sy = screenPoint.y.toFloat()
            canvas.drawCircle(sx, sy, 6.5f * density, whitePaint)
            dotPaint.color = secondaryColor
            canvas.drawCircle(sx, sy, 4.5f * density, dotPaint)
        }

        canvas.drawCircle(cx, cy + 1.5f * density, 11f * density, shadowPaint)
        canvas.drawCircle(cx, cy, 10.5f * density, whitePaint)
        dotPaint.color = primaryColor
        canvas.drawCircle(cx, cy, 7.5f * density, dotPaint)
    }
}

private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

private const val DEFAULT_ZOOM = 16.5

// Amap public HTTPS vector-rendered road tiles (256x256 PNGs, scale=2 for crisp mobile labels, GCJ-02).
private val AMAP_ROAD_SOURCE = object : OnlineTileSourceBase(
    "AmapRoad256",
    3,
    18,
    256,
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
