package com.hurghadanav.app.map

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.hurghadanav.app.data.*
import com.hurghadanav.app.util.GeoMath
import kotlin.math.*

class HurghadaMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val MIN_ZOOM = 0.04f
        private const val MAX_ZOOM = 22.0f
    }

    var onMapLongPress: ((LatLon) -> Unit)? = null
    var onFollowChanged: ((Boolean) -> Unit)? = null

    private var mapData: HurghadaMapData? = null
    private var segFrameStamp: IntArray = IntArray(0)
    private var frameCounter: Int = 0
    private var visibleSegsBuf: IntArray = IntArray(2048)

    private var activeRoute: NavRoute? = null
    private var routeTrimSegIdx: Int = 0
    private var routeTrimStartPt: LatLon? = null
    private var bumps: List<SpeedBump> = emptyList()
    private var routeBumpIds: HashSet<Long> = HashSet()
    private var avoidedWayIds: Set<Long> = emptySet()
    private var savedPlaces: List<SavedPlace> = emptyList()
    private var customShortcuts: List<CustomShortcut> = emptyList()
    private var userLoc: LiveLocationState = LiveLocationState()
    private var compassBearingDeg: Float = -1f
    private var destination: LatLon? = null

    private var safeTopPx: Float = 150f
    private var safeBottomPx: Float = 260f

    private val autoFollowHandler = Handler(Looper.getMainLooper())
    private var autoFollowPausedForDialog = false
    private val autoFollowRunnable = Runnable {
        if (!autoFollowPausedForDialog && userLoc.hasGpsFix && !followUser) {
            followUser = true
        }
    }

    var centerLat: Double = 27.2579
        private set
    var centerLon: Double = 33.8116
        private set
    private var pxPerMeter: Float = 1.65f
    var followUser: Boolean = true
        set(value) {
            field = value
            onFollowChanged?.invoke(value)
            if (value) {
                autoFollowHandler.removeCallbacks(autoFollowRunnable)
                if (userLoc.hasGpsFix) {
                    centerLat = userLoc.lat
                    centerLon = userLoc.lon
                    invalidate()
                }
            }
        }
    var headingUp: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private fun effectiveBearing(): Float {
        return if (userLoc.speedKmh < 6f && compassBearingDeg >= 0f) compassBearingDeg else userLoc.bearing
    }

    // Shift rider anchor lower on screen in heading-up follow mode for better forward visibility
    private fun pivotY(): Float {
        return if (headingUp && followUser && userLoc.hasGpsFix) height * 0.63f else height * 0.50f
    }

    private val paintBg = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private val paintSeaFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#06182A"); style = Paint.Style.FILL }
    private val paintSeaShore = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#18517D"); style = Paint.Style.STROKE; strokeWidth = 3f }

    private val paintRoadCasing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#182430"); strokeCap = Paint.Cap.ROUND }
    private val paintPrimary = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5B84A8"); strokeCap = Paint.Cap.ROUND }
    private val paintSecondary = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#476987"); strokeCap = Paint.Cap.ROUND }
    private val paintTertiary = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38546B"); strokeCap = Paint.Cap.ROUND }
    private val paintResidential = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A3F52"); strokeCap = Paint.Cap.ROUND }
    private val paintService = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1F2F3D"); strokeCap = Paint.Cap.ROUND }

    private val paintAvoided = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFF3D57")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val paintOnewayChevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#77D8EEFF")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val paintRouteGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4400E5FF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintRoute = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintRouteCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3FFFFFF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val paintBumpRouteHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55FF9100"); style = Paint.Style.FILL }
    private val paintBumpFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF9100"); style = Paint.Style.FILL }
    private val paintBumpPendingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#66FF9100"); style = Paint.Style.FILL }
    private val paintBumpPendingRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFB74D")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(6f, 5f), 0f)
    }
    private val paintPotholeHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55FF2E88"); style = Paint.Style.FILL }
    private val paintPotholeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF2E88"); style = Paint.Style.FILL }
    private val paintBumpRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0D1218"); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val paintBumpHump = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#11161C"); style = Paint.Style.FILL }
    private val paintBumpDir = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFD180"); style = Paint.Style.FILL }
    private val paintShortcutLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA00E676")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(12f, 9f), 0f)
    }

    private val paintPoiMajorDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4FC3F7"); style = Paint.Style.FILL }
    private val paintPoiMinorDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#78909C"); style = Paint.Style.FILL }
    private val paintPoiLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B3E5FC"); textSize = 24f; textAlign = Paint.Align.CENTER }
    private val paintPoiMinorLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#90A4AE"); textSize = 21f; textAlign = Paint.Align.CENTER }
    private val paintDistrictLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#80DEEA"); textSize = 31f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    private val paintLabelHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D9000000")
        style = Paint.Style.STROKE
        strokeWidth = 6f
        textAlign = Paint.Align.CENTER
    }
    private val paintStreetLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DCE4EC"); textSize = 25f; textAlign = Paint.Align.CENTER }

    private val paintSavedPin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00E676"); style = Paint.Style.FILL }
    private val paintDestPin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF3D57"); style = Paint.Style.FILL }
    private val paintDestHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#44FF3D57"); style = Paint.Style.FILL }
    private val paintSavedLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#69F0AE"); textSize = 26f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    private val paintAccuracyRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2400E676"); style = Paint.Style.FILL }
    private val paintUserGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3500E676"); style = Paint.Style.FILL }
    private val paintUserArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00E676"); style = Paint.Style.FILL }
    private val paintUserBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3.5f }

    private val paintScaleBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#AA0D141C"); style = Paint.Style.FILL }
    private val paintScaleLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DCE4EC"); style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.SQUARE }
    private val paintScaleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DCE4EC"); textSize = 21f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    private val routePath = Path()
    private val arrowPath = Path()
    private val bumpPath = Path()
    private val bumpDirPath = Path()
    private val chevronPath = Path()
    private val seaPath = Path()

    // Reusable per-frame buffers (zero GC churn while panning at 60fps!)
    private val placedLabelBoxes = ArrayList<RectF>(48)
    private val streetBestDistSq = HashMap<Int, Float>(48)
    private val streetBestName = HashMap<Int, String>(48)
    private val streetBestX = HashMap<Int, Float>(48)
    private val streetBestY = HashMap<Int, Float>(48)
    private val scaleRect = RectF()

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            pxPerMeter = (pxPerMeter * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distX: Float, distY: Float): Boolean {
            if (followUser) followUser = false
            val rotRad = if (headingUp) Math.toRadians(effectiveBearing().toDouble()) else 0.0
            val cosR = cos(rotRad)
            val sinR = sin(rotRad)
            val worldDxPx = distX * cosR - distY * sinR
            val worldDyPx = distX * sinR + distY * cosR

            centerLon += (worldDxPx / pxPerMeter) / GeoMath.METERS_PER_DEG_LON
            centerLat -= (worldDyPx / pxPerMeter) / GeoMath.METERS_PER_DEG_LAT
            invalidate()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val tapped = screenToLatLon(e.x, e.y)
            val nextZoom = (pxPerMeter * 1.65f).coerceIn(MIN_ZOOM, MAX_ZOOM)
            if (!followUser) {
                centerLat = centerLat + (tapped.lat - centerLat) * 0.35
                centerLon = centerLon + (tapped.lon - centerLon) * 0.35
            }
            pxPerMeter = nextZoom
            invalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            autoFollowHandler.removeCallbacks(autoFollowRunnable)
            onMapLongPress?.invoke(screenToLatLon(e.x, e.y))
        }
    })

    fun setSafeInsets(topPx: Float, bottomPx: Float) {
        safeTopPx = topPx.coerceAtLeast(120f)
        safeBottomPx = bottomPx.coerceAtLeast(220f)
    }

    private fun scheduleAutoFollow(delayMs: Long? = null) {
        autoFollowHandler.removeCallbacks(autoFollowRunnable)
        if (autoFollowPausedForDialog || followUser || !userLoc.hasGpsFix) return
        val d = delayMs ?: if (userLoc.speedKmh >= 5f || activeRoute != null) 4500L else 6500L
        autoFollowHandler.postDelayed(autoFollowRunnable, d)
    }

    fun setAutoFollowPaused(paused: Boolean) {
        autoFollowPausedForDialog = paused
        if (paused) {
            autoFollowHandler.removeCallbacks(autoFollowRunnable)
        } else if (!followUser) {
            scheduleAutoFollow()
        }
    }

    fun setMapData(data: HurghadaMapData) {
        mapData = data
        segFrameStamp = IntArray(data.segCount)
        invalidate()
    }

    fun setRoute(route: NavRoute?, dest: LatLon? = null) {
        activeRoute = route
        routeTrimSegIdx = 0
        routeTrimStartPt = null
        destination = dest ?: route?.points?.lastOrNull()
        if (route != null && userLoc.hasGpsFix) {
            followUser = true
        }
        invalidate()
    }

    fun setRouteBumpIds(ids: Set<Long>) {
        routeBumpIds.clear()
        routeBumpIds.addAll(ids)
        invalidate()
    }

    fun setAvoidedWayIds(ids: Set<Long>) {
        avoidedWayIds = ids
        invalidate()
    }

    fun updateRouteProgressTrim(segIdx: Int, projectedPoint: LatLon) {
        routeTrimSegIdx = segIdx.coerceAtLeast(0)
        routeTrimStartPt = projectedPoint
        invalidate()
    }

    fun setBumps(list: List<SpeedBump>) {
        bumps = list
        invalidate()
    }

    fun setSavedPlaces(list: List<SavedPlace>) {
        savedPlaces = list
        invalidate()
    }

    fun setCustomShortcuts(list: List<CustomShortcut>) {
        customShortcuts = list
        invalidate()
    }

    fun updateCompassHeading(headingDeg: Float) {
        compassBearingDeg = headingDeg
        if (userLoc.hasGpsFix && userLoc.speedKmh < 6f) {
            invalidate()
        }
    }

    fun updateUserLocation(loc: LiveLocationState) {
        val firstLock = !userLoc.hasGpsFix && loc.hasGpsFix
        val startedMoving = userLoc.speedKmh < 5f && loc.speedKmh >= 6f
        userLoc = loc
        if (loc.hasGpsFix && (followUser || firstLock)) {
            centerLat = loc.lat
            centerLon = loc.lon
        } else if (startedMoving && !autoFollowPausedForDialog) {
            scheduleAutoFollow(2500L)
        }
        invalidate()
    }

    fun focusOn(lat: Double, lon: Double, zoom: Float = 2.0f) {
        followUser = false
        centerLat = lat
        centerLon = lon
        pxPerMeter = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        invalidate()
        scheduleAutoFollow(8000L)
    }

    fun fitRouteBounds(route: NavRoute) {
        if (route.points.size < 2 || width <= 0 || height <= 0) return
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (p in route.points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        followUser = false
        centerLat = (minLat + maxLat) * 0.5
        centerLon = (minLon + maxLon) * 0.5
        val spanM_Y = ((maxLat - minLat) * GeoMath.METERS_PER_DEG_LAT).coerceAtLeast(180.0)
        val spanM_X = ((maxLon - minLon) * GeoMath.METERS_PER_DEG_LON).coerceAtLeast(180.0)
        val usableW = (width * 0.72).coerceAtLeast(200.0)
        val usableH = (height - safeTopPx - safeBottomPx - 120f).coerceAtLeast(220f).toDouble()
        val zoomX = (usableW / spanM_X).toFloat()
        val zoomY = (usableH / spanM_Y).toFloat()
        pxPerMeter = min(zoomX, zoomY).coerceIn(MIN_ZOOM, 3.5f)
        invalidate()
        scheduleAutoFollow(9000L)
    }

    fun zoomIn() {
        pxPerMeter = (pxPerMeter * 1.55f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        invalidate()
    }

    fun zoomOut() {
        pxPerMeter = (pxPerMeter / 1.55f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> autoFollowHandler.removeCallbacks(autoFollowRunnable)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!followUser) scheduleAutoFollow()
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onDetachedFromWindow() {
        autoFollowHandler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun latLonToWorldScreenX(lon: Double): Float {
        val dxMeters = (lon - centerLon) * GeoMath.METERS_PER_DEG_LON
        return width * 0.5f + (dxMeters * pxPerMeter).toFloat()
    }

    private fun latLonToWorldScreenY(lat: Double, pY: Float): Float {
        val dyMeters = (lat - centerLat) * GeoMath.METERS_PER_DEG_LAT
        return pY - (dyMeters * pxPerMeter).toFloat()
    }

    private fun screenToLatLon(sx: Float, sy: Float): LatLon {
        val cx = width * 0.5f
        val cy = pivotY()
        val dx = sx - cx
        val dy = sy - cy
        val rotRad = if (headingUp) Math.toRadians(effectiveBearing().toDouble()) else 0.0
        val cosR = cos(rotRad)
        val sinR = sin(rotRad)
        val wx = dx * cosR - dy * sinR
        val wy = dx * sinR + dy * cosR
        val lon = centerLon + (wx / pxPerMeter) / GeoMath.METERS_PER_DEG_LON
        val lat = centerLat - (wy / pxPerMeter) / GeoMath.METERS_PER_DEG_LAT
        return LatLon(lat, lon)
    }

    private fun tryDrawLabel(
        canvas: Canvas,
        text: String,
        wx: Float,
        wy: Float,
        paint: Paint,
        mapRot: Float,
        pY: Float
    ): Boolean {
        if (placedLabelBoxes.size >= 40) return false
        val cx = width * 0.5f
        val sx: Float
        val sy: Float
        if (headingUp) {
            val rad = Math.toRadians(mapRot.toDouble())
            val dx = wx - cx
            val dy = wy - pY
            sx = (cx + dx * cos(rad) - dy * sin(rad)).toFloat()
            sy = (pY + dx * sin(rad) + dy * cos(rad)).toFloat()
        } else {
            sx = wx
            sy = wy
        }

        // Reject offscreen / behind-chrome labels BEFORE calling expensive measureText()
        if (sx < 28f || sx > width - 28f || sy < safeTopPx || sy > height - safeBottomPx) return false

        val clipped = if (text.length > 26) text.substring(0, 25) + "…" else text
        val tw = paint.measureText(clipped)
        val th = paint.textSize

        val box = RectF(sx - tw * 0.5f - 8f, sy - th - 4f, sx + tw * 0.5f + 8f, sy + 6f)
        for (existing in placedLabelBoxes) {
            if (RectF.intersects(box, existing)) return false
        }
        placedLabelBoxes.add(box)

        paintLabelHalo.textSize = paint.textSize
        paintLabelHalo.isFakeBoldText = paint.isFakeBoldText
        canvas.save()
        if (headingUp) canvas.rotate(-mapRot, wx, wy)
        canvas.drawText(clipped, wx, wy, paintLabelHalo)
        canvas.drawText(clipped, wx, wy, paint)
        canvas.restore()
        return true
    }

    private fun roadPaintForClass(rc: Int): Paint = when (rc) {
        1 -> paintPrimary
        2 -> paintSecondary
        3 -> paintTertiary
        4 -> paintResidential
        else -> paintService
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintBg)
        val data = mapData ?: return

        frameCounter++
        placedLabelBoxes.clear()
        streetBestDistSq.clear()
        streetBestName.clear()
        streetBestX.clear()
        streetBestY.clear()

        val cx = width * 0.5f
        val pY = pivotY()
        val bearing = effectiveBearing()
        val mapRot = if (headingUp) -bearing else 0f

        canvas.save()
        if (headingUp) {
            canvas.rotate(mapRot, cx, pY)
        }

        val diagMeters = hypot(width.toDouble(), height.toDouble()) * 0.70 / pxPerMeter
        val dLat = diagMeters / GeoMath.METERS_PER_DEG_LAT
        val dLon = diagMeters / GeoMath.METERS_PER_DEG_LON
        val eastEdgeLon = max(34.15, centerLon + dLon + 0.15)

        // 1. Red Sea coastlines (all stitched chains) & islands
        for (coast in data.coastLines) {
            if (coast.size < 6) continue
            seaPath.reset()
            seaPath.moveTo(latLonToWorldScreenX(coast[1]), latLonToWorldScreenY(coast[0], pY))
            var i = 2
            while (i < coast.size) {
                seaPath.lineTo(latLonToWorldScreenX(coast[i + 1]), latLonToWorldScreenY(coast[i], pY))
                i += 2
            }
            val endLat = coast[coast.size - 2]
            val startLat = coast[0]
            seaPath.lineTo(latLonToWorldScreenX(eastEdgeLon), latLonToWorldScreenY(endLat - 0.15, pY))
            seaPath.lineTo(latLonToWorldScreenX(eastEdgeLon), latLonToWorldScreenY(startLat + 0.15, pY))
            seaPath.close()
            canvas.drawPath(seaPath, paintSeaFill)
            canvas.drawPath(seaPath, paintSeaShore)
        }
        for (isl in data.islands) {
            if (isl.size < 6) continue
            seaPath.reset()
            seaPath.moveTo(latLonToWorldScreenX(isl[1]), latLonToWorldScreenY(isl[0], pY))
            var i = 2
            while (i < isl.size) {
                seaPath.lineTo(latLonToWorldScreenX(isl[i + 1]), latLonToWorldScreenY(isl[i], pY))
                i += 2
            }
            seaPath.close()
            canvas.drawPath(seaPath, paintBg)
            canvas.drawPath(seaPath, paintSeaShore)
        }

        val minGx = floor((centerLon - dLon) / HurghadaMapData.GRID_CELL_DEG).toInt()
        val maxGx = floor((centerLon + dLon) / HurghadaMapData.GRID_CELL_DEG).toInt()
        val minGy = floor((centerLat - dLat) / HurghadaMapData.GRID_CELL_DEG).toInt()
        val maxGy = floor((centerLat + dLat) / HurghadaMapData.GRID_CELL_DEG).toInt()

        paintPrimary.strokeWidth = (12.0f * pxPerMeter).coerceIn(4.5f, 118f)
        paintSecondary.strokeWidth = (10.0f * pxPerMeter).coerceIn(3.5f, 94f)
        paintTertiary.strokeWidth = (8.5f * pxPerMeter).coerceIn(2.6f, 78f)
        paintResidential.strokeWidth = (6.8f * pxPerMeter).coerceIn(2.0f, 64f)
        paintService.strokeWidth = (5.0f * pxPerMeter).coerceIn(1.5f, 46f)
        paintAvoided.strokeWidth = (7.0f * pxPerMeter).coerceIn(5.0f, 20f)

        val showResidential = pxPerMeter >= 0.14f
        val showService = pxPerMeter >= 0.30f
        val showCasing = pxPerMeter >= 0.90f
        val showOnewayArrows = pxPerMeter >= 1.35f
        val showStreetLabels = pxPerMeter >= 0.45f
        val showResStreetLabels = pxPerMeter >= 0.85f

        var visCount = 0
        for (gx in minGx..maxGx) {
            for (gy in minGy..maxGy) {
                val key = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
                val segs = data.segGrid[key] ?: continue
                for (s in segs) {
                    if (segFrameStamp[s] == frameCounter) continue
                    segFrameStamp[s] = frameCounter
                    val rc = data.segClass[s].toInt()
                    if (rc == 4 && !showResidential) continue
                    if (rc >= 5 && !showService) continue
                    if (visCount >= visibleSegsBuf.size) {
                        visibleSegsBuf = visibleSegsBuf.copyOf(visibleSegsBuf.size * 2)
                    }
                    visibleSegsBuf[visCount++] = s
                }
            }
        }

        // PASS 1: Road outer casings
        if (showCasing) {
            val casingPad = (5f + pxPerMeter * 0.6f).coerceIn(5f, 10f)
            for (i in 0 until visCount) {
                val s = visibleSegsBuf[i]
                val rc = data.segClass[s].toInt()
                val u = data.segN1[s]
                val v = data.segN2[s]
                paintRoadCasing.strokeWidth = roadPaintForClass(rc).strokeWidth + casingPad
                canvas.drawLine(
                    latLonToWorldScreenX(data.nodeLon[u]),
                    latLonToWorldScreenY(data.nodeLat[u], pY),
                    latLonToWorldScreenX(data.nodeLon[v]),
                    latLonToWorldScreenY(data.nodeLat[v], pY),
                    paintRoadCasing
                )
            }
        }

        // PASS 2: Road fills cleanly from minor (5) up to major (1)
        val hasAvoided = avoidedWayIds.isNotEmpty()
        for (targetClass in 5 downTo 1) {
            if (targetClass == 4 && !showResidential) continue
            if (targetClass == 5 && !showService) continue
            val p = roadPaintForClass(targetClass)
            for (i in 0 until visCount) {
                val s = visibleSegsBuf[i]
                if (data.segClass[s].toInt() != targetClass) continue
                val u = data.segN1[s]
                val v = data.segN2[s]
                val x1 = latLonToWorldScreenX(data.nodeLon[u])
                val y1 = latLonToWorldScreenY(data.nodeLat[u], pY)
                val x2 = latLonToWorldScreenX(data.nodeLon[v])
                val y2 = latLonToWorldScreenY(data.nodeLat[v], pY)
                canvas.drawLine(x1, y1, x2, y2, p)

                if (hasAvoided && avoidedWayIds.contains(data.segWayId[s])) {
                    canvas.drawLine(x1, y1, x2, y2, paintAvoided)
                }

                if (showOnewayArrows && targetClass <= 4) {
                    val ow = data.segOneway[s].toInt()
                    if (ow != 0) {
                        val dx = x2 - x1
                        val dy = y2 - y1
                        val segPx = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        if (segPx >= 42f) {
                            val mx = (x1 + x2) * 0.5f
                            val my = (y1 + y2) * 0.5f
                            var angDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                            if (ow == -1) angDeg += 180f
                            val sz = (p.strokeWidth * 0.22f).coerceIn(5f, 11f)
                            canvas.save()
                            canvas.translate(mx, my)
                            canvas.rotate(angDeg)
                            chevronPath.reset()
                            chevronPath.moveTo(-sz, -sz * 0.8f)
                            chevronPath.lineTo(sz * 0.6f, 0f)
                            chevronPath.lineTo(-sz, sz * 0.8f)
                            canvas.drawPath(chevronPath, paintOnewayChevron)
                            canvas.restore()
                        }
                    }
                }

                if (showStreetLabels && (targetClass <= 3 || (showResStreetLabels && targetClass == 4))) {
                    val nIdx = data.segNameIdx[s]
                    if (nIdx > 0) {
                        val mx = (x1 + x2) * 0.5f
                        val my = (y1 + y2) * 0.5f - 10f
                        val dSq = (mx - cx) * (mx - cx) + (my - pY) * (my - pY)
                        val prev = streetBestDistSq[nIdx]
                        if (prev == null || dSq < prev) {
                            streetBestDistSq[nIdx] = dSq
                            streetBestName[nIdx] = data.names[nIdx]
                            streetBestX[nIdx] = mx
                            streetBestY[nIdx] = my
                        }
                    }
                }
            }
        }

        // 2b. Personal & Discovered Shortcuts (emerald dashed overlay)
        if (customShortcuts.isNotEmpty() && pxPerMeter >= 0.30f) {
            paintShortcutLine.strokeWidth = (4.8f * pxPerMeter).coerceIn(3.5f, 12f)
            for (sc in customShortcuts) {
                if (sc.points.size < 2) continue
                routePath.reset()
                routePath.moveTo(latLonToWorldScreenX(sc.points[0].lon), latLonToWorldScreenY(sc.points[0].lat, pY))
                for (i in 1 until sc.points.size) {
                    routePath.lineTo(latLonToWorldScreenX(sc.points[i].lon), latLonToWorldScreenY(sc.points[i].lat, pY))
                }
                paintShortcutLine.alpha = if (sc.confirmed) 185 else 95
                canvas.drawPath(routePath, paintShortcutLine)
            }
        }

        // 3. Active navigation route polyline
        val route = activeRoute
        if (route != null && route.points.size >= 2) {
            routePath.reset()
            val startPt = routeTrimStartPt ?: route.points[0]
            val firstNextIdx = (routeTrimSegIdx + 1).coerceIn(1, route.points.lastIndex)
            routePath.moveTo(latLonToWorldScreenX(startPt.lon), latLonToWorldScreenY(startPt.lat, pY))
            for (i in firstNextIdx until route.points.size) {
                val pt = route.points[i]
                routePath.lineTo(latLonToWorldScreenX(pt.lon), latLonToWorldScreenY(pt.lat, pY))
            }
            val baseW = (6.5f * pxPerMeter).coerceIn(7f, 24f)
            paintRouteGlow.strokeWidth = baseW * 1.9f
            paintRoute.strokeWidth = baseW
            paintRouteCore.strokeWidth = (baseW * 0.28f).coerceAtLeast(2f)
            canvas.drawPath(routePath, paintRouteGlow)
            canvas.drawPath(routePath, paintRoute)
            canvas.drawPath(routePath, paintRouteCore)
        }

        val minLat = centerLat - dLat
        val maxLat = centerLat + dLat
        val minLon = centerLon - dLon
        val maxLon = centerLon + dLon

        // 4. District Names
        if (pxPerMeter <= 1.2f) {
            for (dist in data.districts) {
                if (dist.lat < minLat || dist.lat > maxLat || dist.lon < minLon || dist.lon > maxLon) continue
                tryDrawLabel(
                    canvas,
                    dist.name,
                    latLonToWorldScreenX(dist.lon),
                    latLonToWorldScreenY(dist.lat, pY),
                    paintDistrictLabel,
                    mapRot,
                    pY
                )
            }
        }

        // 5. Saved User Places
        for (sp in savedPlaces) {
            if (sp.lat < minLat || sp.lat > maxLat || sp.lon < minLon || sp.lon > maxLon) continue
            val sx = latLonToWorldScreenX(sp.lon)
            val sy = latLonToWorldScreenY(sp.lat, pY)
            canvas.drawCircle(sx, sy, 11f, paintSavedPin)
            canvas.drawCircle(sx, sy, 11f, paintUserBorder)
            tryDrawLabel(canvas, sp.name, sx, sy - 20f, paintSavedLabel, mapRot, pY)
        }

        // 6. Landmarks / POIs
        if (pxPerMeter >= 0.35f) {
            val showMinorPois = pxPerMeter >= 0.85f
            for (gx in minGx..maxGx) {
                for (gy in minGy..maxGy) {
                    val key = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
                    val pIndices = data.poiGrid[key] ?: continue
                    for (pi in pIndices) {
                        val poi = data.pois[pi]
                        if (poi.priority > 1 && !showMinorPois) continue
                        val px = latLonToWorldScreenX(poi.lon)
                        val py = latLonToWorldScreenY(poi.lat, pY)
                        val dotPaint = if (poi.priority == 1) paintPoiMajorDot else paintPoiMinorDot
                        val lblPaint = if (poi.priority == 1) paintPoiLabel else paintPoiMinorLabel
                        val radius = if (poi.priority == 1) 6.5f else 4.5f
                        canvas.drawCircle(px, py, radius, dotPaint)
                        tryDrawLabel(canvas, poi.nameAr, px, py - 12f, lblPaint, mapRot, pY)
                    }
                }
            }
        }

        // 7. Center-weighted Street Name Labels
        if (streetBestName.isNotEmpty()) {
            val sortedEntries = streetBestDistSq.entries.sortedBy { it.value }
            var drawn = 0
            for (e in sortedEntries) {
                if (drawn >= 24) break
                val name = streetBestName[e.key] ?: continue
                val mx = streetBestX[e.key] ?: continue
                val my = streetBestY[e.key] ?: continue
                if (tryDrawLabel(canvas, name, mx, my, paintStreetLabel, mapRot, pY)) drawn++
            }
        }

        // 8. Speed Bump & Deep Pothole Markers (confirmed vs pending "محتمل")
        for (b in bumps) {
            if (b.lat < minLat || b.lat > maxLat || b.lon < minLon || b.lon > maxLon) continue
            val bx = latLonToWorldScreenX(b.lon)
            val by = latLonToWorldScreenY(b.lat, pY)
            val isPothole = b.hazardType == HazardType.POTHOLE
            if (routeBumpIds.contains(b.id)) {
                canvas.drawCircle(bx, by, 23f, if (isPothole) paintPotholeHalo else paintBumpRouteHalo)
            }
            if (b.bearing >= 0f && pxPerMeter >= 1.2f) {
                canvas.save()
                canvas.translate(bx, by)
                canvas.rotate(b.bearing)
                bumpDirPath.reset()
                bumpDirPath.moveTo(0f, -22f)
                bumpDirPath.lineTo(7f, -13f)
                bumpDirPath.lineTo(-7f, -13f)
                bumpDirPath.close()
                canvas.drawPath(bumpDirPath, paintBumpDir)
                canvas.restore()
            }
            val fill = when {
                isPothole -> paintPotholeFill
                b.confirmed -> paintBumpFill
                else -> paintBumpPendingFill
            }
            val ring = if (b.confirmed) paintBumpRing else paintBumpPendingRing
            canvas.drawCircle(bx, by, 14f, fill)
            canvas.drawCircle(bx, by, 14f, ring)
            canvas.save()
            canvas.translate(bx, by)
            if (headingUp) canvas.rotate(-mapRot)
            bumpPath.reset()
            if (isPothole) {
                // Inverted dip icon for potholes
                bumpPath.moveTo(-8.5f, -3.5f)
                bumpPath.lineTo(-4.5f, -3.5f)
                bumpPath.cubicTo(-2.8f, -3.5f, -2.2f, 5f, 0f, 5f)
                bumpPath.cubicTo(2.2f, 5f, 2.8f, -3.5f, 4.5f, -3.5f)
                bumpPath.lineTo(8.5f, -3.5f)
                bumpPath.lineTo(8.5f, -6f)
                bumpPath.lineTo(-8.5f, -6f)
            } else {
                bumpPath.moveTo(-8.5f, 3f)
                bumpPath.lineTo(-4.5f, 3f)
                bumpPath.cubicTo(-2.8f, 3f, -2.2f, -4.5f, 0f, -4.5f)
                bumpPath.cubicTo(2.2f, -4.5f, 2.8f, 3f, 4.5f, 3f)
                bumpPath.lineTo(8.5f, 3f)
                bumpPath.lineTo(8.5f, 5.5f)
                bumpPath.lineTo(-8.5f, 5.5f)
            }
            bumpPath.close()
            canvas.drawPath(bumpPath, paintBumpHump)
            canvas.restore()
        }

        // 9. Destination Pin
        destination?.let { dest ->
            val dx = latLonToWorldScreenX(dest.lon)
            val dy = latLonToWorldScreenY(dest.lat, pY)
            canvas.drawCircle(dx, dy, 26f, paintDestHalo)
            canvas.drawCircle(dx, dy, 15f, paintDestPin)
            canvas.drawCircle(dx, dy, 15f, paintUserBorder)
        }

        // 10. Rider Directional Arrow
        if (userLoc.hasGpsFix) {
            val ux = latLonToWorldScreenX(userLoc.lon)
            val uy = latLonToWorldScreenY(userLoc.lat, pY)
            if (userLoc.accuracyM > 20f) {
                val accPx = (userLoc.accuracyM * pxPerMeter).coerceIn(22f, 170f)
                canvas.drawCircle(ux, uy, accPx, paintAccuracyRing)
            }
            canvas.drawCircle(ux, uy, 24f, paintUserGlow)
            canvas.save()
            canvas.translate(ux, uy)
            canvas.rotate(bearing)
            arrowPath.reset()
            arrowPath.moveTo(0f, -21f)
            arrowPath.lineTo(14f, 15f)
            arrowPath.lineTo(0f, 8f)
            arrowPath.lineTo(-14f, 15f)
            arrowPath.close()
            canvas.drawPath(arrowPath, paintUserArrow)
            canvas.drawPath(arrowPath, paintUserBorder)
            canvas.restore()
        }

        canvas.restore()

        // 11. Subtle Scale Bar (screen space, bottom-right above dock)
        drawScaleBar(canvas)
    }

    private fun drawScaleBar(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val targetMeters = 110f / pxPerMeter
        val niceMeters = when {
            targetMeters >= 4000f -> 5000f
            targetMeters >= 1800f -> 2000f
            targetMeters >= 800f -> 1000f
            targetMeters >= 400f -> 500f
            targetMeters >= 180f -> 200f
            targetMeters >= 80f -> 100f
            targetMeters >= 40f -> 50f
            else -> 25f
        }
        val barPx = (niceMeters * pxPerMeter).coerceIn(48f, 170f)
        val label = if (niceMeters >= 1000f) "${(niceMeters / 1000f).toInt()} كم" else "${niceMeters.toInt()} م"

        val right = width - 28f
        val left = right - barPx
        val bottom = height - (safeBottomPx - 14f).coerceAtLeast(180f)
        scaleRect.set(left - 12f, bottom - 32f, right + 12f, bottom + 10f)
        canvas.drawRoundRect(scaleRect, 12f, 12f, paintScaleBg)
        canvas.drawLine(left, bottom, right, bottom, paintScaleLine)
        canvas.drawLine(left, bottom - 8f, left, bottom, paintScaleLine)
        canvas.drawLine(right, bottom - 8f, right, bottom, paintScaleLine)
        canvas.drawText(label, (left + right) * 0.5f, bottom - 9f, paintScaleText)
    }
}
