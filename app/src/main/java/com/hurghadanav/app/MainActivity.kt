package com.hurghadanav.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import com.hurghadanav.app.data.*
import com.hurghadanav.app.map.HurghadaMapData
import com.hurghadanav.app.map.HurghadaMapView
import com.hurghadanav.app.map.HurghadaRouter
import com.hurghadanav.app.map.MapFeatureHit
import com.hurghadanav.app.service.OrderCaptureBus
import com.hurghadanav.app.service.OrderCaptureParser
import com.hurghadanav.app.service.WorkModeBus
import com.hurghadanav.app.service.WorkModeService
import com.hurghadanav.app.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var db: AppDatabase
    private lateinit var audio: AlertAudioManager
    private lateinit var mapView: HurghadaMapView
    private lateinit var messageReader: OfflineMessageReader
    private val routeLearning = RouteLearningManager()

    private var palette: IndustrialPalette = IndustrialPalette.NIGHT

    // Main HUD views
    private lateinit var rootContainer: View
    private lateinit var topIdleBar: View
    private lateinit var viewGpsDot: View
    private lateinit var tvMapStatus: TextView
    private lateinit var tvBumpCountChip: TextView
    private lateinit var btnQuickStats: ImageButton
    private lateinit var btnThemeToggle: ImageButton
    private lateinit var navBanner: View
    private lateinit var turnArrowBox: View
    private lateinit var ivTurnArrow: ImageView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var llNextTurnPreview: View
    private lateinit var ivNextTurnArrow: ImageView
    private lateinit var tvNextTurnPreview: TextView
    private lateinit var tvRouteMeta: TextView
    private lateinit var tvStopBadge: TextView
    private lateinit var btnAddStop: ImageButton
    private lateinit var btnSaveDest: ImageButton
    private lateinit var tvBumpAlert: TextView
    private lateinit var tvVoiceBanner: TextView
    private lateinit var shortcutRecBar: View
    private lateinit var tvShortcutRecInfo: TextView
    private lateinit var orderCaptureBar: View
    private lateinit var tvOrderSource: TextView
    private lateinit var tvOrderSummary: TextView
    private lateinit var btnOrderSpeak: ImageButton
    private lateinit var gateConfirmCard: View
    private lateinit var tvGateConfirmText: TextView
    private lateinit var mapInspectorCard: View
    private lateinit var tvInspectorBadge: TextView
    private lateinit var tvInspectorTitle: TextView
    private lateinit var tvInspectorMeta: TextView
    private lateinit var btnInspectorPrimary: Button
    private lateinit var btnInspectorSecondary: Button
    private lateinit var btnInspectorDelete: Button
    private lateinit var undoBumpBar: View
    private lateinit var tvUndoText: TextView
    private lateinit var speedoCircle: View
    private lateinit var tvSpeedValue: TextView
    private lateinit var tvSpeedUnit: TextView
    private lateinit var dockCard: View
    private lateinit var btnWorkMode: Button
    private lateinit var btnQuickOrder: Button
    private lateinit var btnHeadingMode: Button
    private lateinit var btnVoiceToggle: ImageButton
    private lateinit var zoomGroupCard: View
    private lateinit var zoomDivider: View
    private lateinit var btnZoomIn: ImageButton
    private lateinit var btnZoomOut: ImageButton
    private lateinit var btnRecenter: ImageButton
    private lateinit var ivDockSearch: ImageView
    private lateinit var tvDockSearch: TextView
    private lateinit var ivDockPower: ImageView
    private lateinit var tvDockPower: TextView
    private lateinit var ivDockAvoid: ImageView
    private lateinit var tvDockAvoid: TextView
    private lateinit var ivDockSettings: ImageView
    private lateinit var tvDockSettings: TextView

    // Power-save overlay
    private lateinit var powerSaveOverlay: View
    private lateinit var tvPsBumpAlert: TextView
    private lateinit var ivPsArrow: ImageView
    private lateinit var tvPsArrow: TextView
    private lateinit var tvPsInstruction: TextView
    private lateinit var tvPsMeta: TextView

    // Navigation & multi-stop state
    private var mapData: HurghadaMapData? = null
    private var activeRoute: NavRoute? = null
    private var activeRouteBumps: List<RouteBumpHit> = emptyList()
    private var routeProgressSegIdx: Int = 0
    private var currentManeuverIdx: Int = 0
    private var activeDest: LatLon? = null
    private var activeDestName: String = ""
    private val routeStops = ArrayList<Pair<LatLon, String>>()
    private var currentStopIndex: Int = 0
    private var lastAnnouncedManeuverIdx = -1
    private var lastRerouteMs = 0L
    private var isPowerSaveScreen = false

    // In-memory DB caches
    private var cachedBumps: List<SpeedBump> = emptyList()
    private var cachedSavedPlaces: List<SavedPlace> = emptyList()
    private var cachedAvoidedIds: Set<Long> = emptySet()
    private var cachedShortcuts: List<CustomShortcut> = emptyList()
    private var cachedEdgeSpeeds: Map<Long, Float> = emptyMap()
    private var cachedEdgeSpeedBucket: Int = -1

    // Banner priority state
    private var hasActiveOrderBanner = false
    private var hasActiveGateBanner = false
    private var hasActiveVoiceBanner = false

    // Phase 3 captured order & gate memory state
    private var activeOrderEvent: CapturedOrderEvent? = null
    private var pendingGateLandmark: String? = null
    private var pendingGateSourceApp: String = ""
    private var pendingGateRawText: String = ""
    private var gatePromptedForCurrentOrder = false
    private var movedSinceOrderCapture = false
    private var stoppedAtOrderSinceMs = 0L

    // Undo bar
    private var lastLoggedBumpId: Long = -1L
    private var lastManualTapMs: Long = 0L
    private val undoHandler = Handler(Looper.getMainLooper())
    private val hideUndoRunnable = Runnable {
        undoBumpBar.visibility = View.GONE
        lastLoggedBumpId = -1L
    }

    // Voice & Search
    private var searchJob: Job? = null
    private lateinit var voiceManager: VoiceCommandManager
    private var activeSearchDialog: Dialog? = null
    private var activeSearchEditText: EditText? = null
    private var activeSearchStatusTv: TextView? = null
    private var startMapVoiceAfterMicPerm = false
    private var startSingleVoiceAfterMicPerm = false
    private var fgProviderReceiverRegistered = false
    private var activeResolverWebView: WebView? = null
    private val resolverHandler = Handler(Looper.getMainLooper())

    private val fgGpsProviderReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != LocationManager.PROVIDERS_CHANGED_ACTION) return
            if (WorkModeBus.isWorkModeActive.value) return
            handleForegroundGpsToggle()
        }
    }
    private var pendingIntentToHandle: Intent? = null
    private lateinit var fgLocationManager: LocationManager
    private val fgStabilizer = LocationStabilizer()
    private lateinit var compassHelper: CompassHelper
    private var startWorkAfterPermission = false
    private val speedDecayHandler = Handler(Looper.getMainLooper())
    private val speedZeroRunnable = Runnable {
        val cur = WorkModeBus.locationState.value
        if (cur.timestampMs > 0L && (System.currentTimeMillis() - cur.timestampMs) >= 5500L) {
            tvSpeedValue.text = "0"
            if (cur.speedKmh > 0f) {
                WorkModeBus.locationState.value = cur.copy(speedKmh = 0f)
            }
        }
    }

    private val fgLocationListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (WorkModeBus.isWorkModeActive.value) return
            val prev = WorkModeBus.locationState.value
            val next = fgStabilizer.filter(loc, prev) ?: return
            WorkModeBus.locationState.value = next
        }
        override fun onProviderEnabled(provider: String) {
            if (!WorkModeBus.isWorkModeActive.value) handleForegroundGpsToggle()
        }
        override fun onProviderDisabled(provider: String) {
            if (!WorkModeBus.isWorkModeActive.value) handleForegroundGpsToggle()
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val backupCreateLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                try {
                    val json = withContext(Dispatchers.IO) { BackupManager.exportToJson(db) }
                    withContext(Dispatchers.IO) {
                        contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                    toast("تم حفظ النسخة الاحتياطية")
                } catch (e: Exception) {
                    toast("خطأ في الحفظ: ${e.message}")
                }
            }
        }
    }

    private val backupOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                try {
                    val json = withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText()
                    } ?: return@launch
                    val res = withContext(Dispatchers.IO) { BackupManager.importFromJson(db, json) }
                    refreshDbOnMap()
                    notifyServiceRefreshBumps()
                    val scTxt = if (res.addedShortcuts > 0) "، ${res.addedShortcuts} اختصار" else ""
                    toast("تم استرجاع ${res.addedBumps} مطب/حفرة، ${res.addedPlaces} مكان، ${res.addedAvoided} تجنّب$scTxt")
                } catch (e: Exception) {
                    toast("ملف غير صالح: ${e.message}")
                }
            }
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val granted = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            if (startWorkAfterPermission) {
                startWorkAfterPermission = false
                startWorkService()
            } else {
                startForegroundPassiveLocation()
            }
        } else {
            startWorkAfterPermission = false
            toast("اسمح بصلاحية الموقع (GPS) لعرض مكانك")
        }
    }

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when {
                startMapVoiceAfterMicPerm -> {
                    startMapVoiceAfterMicPerm = false
                    voiceManager.startMapVoiceCommand()
                }
                startSingleVoiceAfterMicPerm -> {
                    startSingleVoiceAfterMicPerm = false
                    voiceManager.startSearchDictation()
                }
            }
        } else {
            startMapVoiceAfterMicPerm = false
            startSingleVoiceAfterMicPerm = false
            toast("صلاحية الميكروفون مطلوبة للأوامر الصوتية")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        db = AppDatabase.getInstance(this)
        audio = AlertAudioManager(this)
        messageReader = OfflineMessageReader(this)
        bindViews()
        applyWindowInsets()
        applyThemePalette()
        setupListeners()
        observeServiceBus()

        fgLocationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        compassHelper = CompassHelper(this) { headingDeg ->
            if (!isPowerSaveScreen) mapView.updateCompassHeading(headingDeg)
        }

        voiceManager = VoiceCommandManager(
            context = this,
            onListeningStateChanged = { active, bannerText ->
                hasActiveVoiceBanner = active && !bannerText.isNullOrBlank()
                btnVoiceToggle.setBackgroundResource(if (active) R.drawable.bg_fab_mic_on else R.drawable.bg_fab_mic_off)
                ImageViewCompat.setImageTintList(btnVoiceToggle, ColorStateList.valueOf(if (active) Color.WHITE else palette.textPrimary))
                if (hasActiveVoiceBanner) tvVoiceBanner.text = bannerText
                syncBannerPriority()
            },
            onBumpCommand = { triggerQuickBumpLog(HazardType.BUMP) },
            onSearchCommand = { query ->
                if (query.isNullOrBlank()) showOfflineSearchSheet(autoStartVoice = true)
                else showOfflineSearchSheet(initialQuery = query, autoRouteIfStrongMatch = true)
            },
            onCloseSearchCommand = { activeSearchDialog?.dismiss() },
            onCancelRouteCommand = {
                if (activeRoute != null) {
                    clearRoute()
                    toast("تم إلغاء الطريق بالصوت")
                }
            },
            onSearchDictationPartial = { preview -> activeSearchStatusTv?.text = preview },
            onSearchDictationResult = { spoken ->
                val et = activeSearchEditText
                if (et != null) {
                    et.setText(spoken)
                    et.setSelection(spoken.length)
                    activeSearchStatusTv?.text = "سمعتك: $spoken"
                } else {
                    showOfflineSearchSheet(initialQuery = spoken, autoRouteIfStrongMatch = true)
                }
            },
            onStatusMessage = { msg ->
                activeSearchStatusTv?.text = msg
                toast(msg)
            },
            onPotholeCommand = { triggerQuickBumpLog(HazardType.POTHOLE) },
            onStartShortcutCommand = { startShortcutRecordingUi() },
            onStopShortcutCommand = { finishShortcutRecordingUi() }
        )
        pendingIntentToHandle = intent
        loadOfflineHurghadaMap()
        if (!hasLocationPermission()) {
            startWorkAfterPermission = false
            permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun prefs() = getSharedPreferences(WorkModeService.PREFS_NAME, MODE_PRIVATE)

    private fun currentThemeMode(): ThemeMode =
        ThemeMode.fromPref(prefs().getString(WorkModeService.KEY_THEME_MODE, ThemeMode.AUTO.prefValue))

    private fun applyThemePalette() {
        val mode = currentThemeMode()
        val p = IndustrialPalette.forMode(mode)
        palette = p
        mapView.applyPalette(p)

        rootContainer.setBackgroundColor(p.bg)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            val flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (p.isDay) {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            } else {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            }
        }

        val r10 = dp(10f).toFloat()
        val r12 = dp(12f).toFloat()
        val r8 = dp(8f).toFloat()

        topIdleBar.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        navBanner.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        turnArrowBox.background = p.panelBg(r8, 0, p.accent, p.accent)
        dockCard.background = p.panelBg(r12, dp(1f), p.surface, p.border)
        speedoCircle.background = p.panelBg(r10, dp(2f), p.surface, p.border)
        zoomGroupCard.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        zoomDivider.setBackgroundColor(p.border)
        btnRecenter.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        btnHeadingMode.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        btnVoiceToggle.background = p.panelBg(r10, dp(1.5f), p.surface, p.border)
        mapInspectorCard.background = p.panelBg(r10, dp(1.5f), p.surface, p.border)
        orderCaptureBar.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        gateConfirmCard.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        shortcutRecBar.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        tvVoiceBanner.background = p.panelBg(r10, dp(1f), p.surface, p.border)
        undoBumpBar.background = p.panelBg(r8, dp(1.5f), p.surface, p.warn)
        tvBumpCountChip.background = p.panelBg(dp(6f).toFloat(), dp(1f), p.surfaceElev, p.border)
        btnQuickStats.background = p.panelBg(dp(6f).toFloat(), dp(1f), p.surfaceElev, p.border)
        btnThemeToggle.background = p.panelBg(dp(6f).toFloat(), dp(1f), p.surfaceElev, p.border)
        btnQuickOrder.background = p.panelBg(r8, dp(1f), p.surfaceElev, p.border)
        btnAddStop.background = p.panelBg(r8, dp(1f), p.surfaceElev, p.border)
        btnSaveDest.background = p.panelBg(r8, dp(1f), p.surfaceElev, p.border)
        btnOrderSpeak.background = p.panelBg(r8, dp(1f), p.surfaceElev, p.border)

        tvMapStatus.setTextColor(p.textPrimary)
        tvTurnInstruction.setTextColor(p.textPrimary)
        tvNextTurnPreview.setTextColor(p.textSecondary)
        tvRouteMeta.setTextColor(p.accent)
        tvBumpCountChip.setTextColor(p.warn)
        tvSpeedValue.setTextColor(p.textPrimary)
        tvSpeedUnit.setTextColor(p.textSecondary)
        btnHeadingMode.setTextColor(if (mapView.headingUp) p.accent else p.textPrimary)
        btnQuickOrder.setTextColor(p.textPrimary)
        tvOrderSummary.setTextColor(p.textPrimary)
        tvGateConfirmText.setTextColor(p.textPrimary)
        tvInspectorTitle.setTextColor(p.textPrimary)
        tvInspectorMeta.setTextColor(p.textSecondary)
        tvUndoText.setTextColor(p.textPrimary)

        val primTint = ColorStateList.valueOf(p.textPrimary)
        val secTint = ColorStateList.valueOf(p.textSecondary)
        ImageViewCompat.setImageTintList(btnQuickStats, primTint)
        ImageViewCompat.setImageTintList(btnThemeToggle, primTint)
        btnThemeToggle.setImageResource(if (p.isDay) R.drawable.ic_moon else R.drawable.ic_sun)
        ImageViewCompat.setImageTintList(btnZoomIn, primTint)
        ImageViewCompat.setImageTintList(btnZoomOut, primTint)
        ImageViewCompat.setImageTintList(btnRecenter, primTint)
        ImageViewCompat.setImageTintList(btnVoiceToggle, primTint)
        ImageViewCompat.setImageTintList(btnAddStop, primTint)
        ImageViewCompat.setImageTintList(btnOrderSpeak, primTint)
        ImageViewCompat.setImageTintList(ivNextTurnArrow, secTint)

        ImageViewCompat.setImageTintList(ivDockSearch, primTint)
        tvDockSearch.setTextColor(p.textPrimary)
        ImageViewCompat.setImageTintList(ivDockPower, secTint)
        tvDockPower.setTextColor(p.textSecondary)
        ImageViewCompat.setImageTintList(ivDockAvoid, ColorStateList.valueOf(p.warn))
        tvDockAvoid.setTextColor(p.textSecondary)
        ImageViewCompat.setImageTintList(ivDockSettings, secTint)
        tvDockSettings.setTextColor(p.textSecondary)
        updateSpeedoRing(WorkModeBus.locationState.value.speedKmh.roundToInt(), WorkModeBus.activeBumpWarningMeters.value)
    }

    private fun applyWindowInsets() {
        val density = resources.displayMetrics.density
        val topContainer = findViewById<View>(R.id.topOverlayContainer)
        val bottomDock = findViewById<View>(R.id.bottomDock)
        val speedo = findViewById<View>(R.id.speedoCircle)
        val undoBar = findViewById<View>(R.id.undoBumpBar)
        val inspector = findViewById<View>(R.id.mapInspectorCard)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topContainer.setPadding((12 * density).toInt(), bars.top + (10 * density).toInt(), (12 * density).toInt(), 0)
            bottomDock.setPadding((12 * density).toInt(), 0, (12 * density).toInt(), bars.bottom + (10 * density).toInt())
            powerSaveOverlay.setPadding((20 * density).toInt(), bars.top + (20 * density).toInt(), (20 * density).toInt(), bars.bottom + (20 * density).toInt())
            (speedo.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom + (132 * density).toInt()
                speedo.layoutParams = lp
            }
            (undoBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom + (136 * density).toInt()
                undoBar.layoutParams = lp
            }
            (inspector.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom + (132 * density).toInt()
                inspector.layoutParams = lp
            }
            mapView.setSafeInsets(topPx = bars.top + 110 * density, bottomPx = bars.bottom + 178 * density)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        applyThemePalette()
        if (!isPowerSaveScreen) compassHelper.start()
        if (!fgProviderReceiverRegistered) {
            val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(fgGpsProviderReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(fgGpsProviderReceiver, filter)
            }
            fgProviderReceiverRegistered = true
        }
        if (hasLocationPermission() && !WorkModeBus.isWorkModeActive.value) {
            startForegroundPassiveLocation(acceptCached = true)
        }
    }

    override fun onPause() {
        super.onPause()
        compassHelper.stop()
        voiceManager.stop()
        if (fgProviderReceiverRegistered) {
            try { unregisterReceiver(fgGpsProviderReceiver) } catch (_: Exception) { }
            fgProviderReceiverRegistered = false
        }
        stopForegroundPassiveLocation()
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)
        mapView = findViewById(R.id.mapView)
        topIdleBar = findViewById(R.id.topIdleBar)
        viewGpsDot = findViewById(R.id.viewGpsDot)
        tvMapStatus = findViewById(R.id.tvMapStatus)
        tvBumpCountChip = findViewById(R.id.tvBumpCountChip)
        btnQuickStats = findViewById(R.id.btnQuickStats)
        btnThemeToggle = findViewById(R.id.btnThemeToggle)
        navBanner = findViewById(R.id.navBanner)
        turnArrowBox = findViewById(R.id.turnArrowBox)
        ivTurnArrow = findViewById(R.id.ivTurnArrow)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        llNextTurnPreview = findViewById(R.id.llNextTurnPreview)
        ivNextTurnArrow = findViewById(R.id.ivNextTurnArrow)
        tvNextTurnPreview = findViewById(R.id.tvNextTurnPreview)
        tvRouteMeta = findViewById(R.id.tvRouteMeta)
        tvStopBadge = findViewById(R.id.tvStopBadge)
        btnAddStop = findViewById(R.id.btnAddStop)
        btnSaveDest = findViewById(R.id.btnSaveDest)
        tvBumpAlert = findViewById(R.id.tvBumpAlert)
        tvVoiceBanner = findViewById(R.id.tvVoiceBanner)
        shortcutRecBar = findViewById(R.id.shortcutRecBar)
        tvShortcutRecInfo = findViewById(R.id.tvShortcutRecInfo)
        orderCaptureBar = findViewById(R.id.orderCaptureBar)
        tvOrderSource = findViewById(R.id.tvOrderSource)
        tvOrderSummary = findViewById(R.id.tvOrderSummary)
        btnOrderSpeak = findViewById(R.id.btnOrderSpeak)
        gateConfirmCard = findViewById(R.id.gateConfirmCard)
        tvGateConfirmText = findViewById(R.id.tvGateConfirmText)
        mapInspectorCard = findViewById(R.id.mapInspectorCard)
        tvInspectorBadge = findViewById(R.id.tvInspectorBadge)
        tvInspectorTitle = findViewById(R.id.tvInspectorTitle)
        tvInspectorMeta = findViewById(R.id.tvInspectorMeta)
        btnInspectorPrimary = findViewById(R.id.btnInspectorPrimary)
        btnInspectorSecondary = findViewById(R.id.btnInspectorSecondary)
        btnInspectorDelete = findViewById(R.id.btnInspectorDelete)
        undoBumpBar = findViewById(R.id.undoBumpBar)
        tvUndoText = findViewById(R.id.tvUndoText)
        speedoCircle = findViewById(R.id.speedoCircle)
        tvSpeedValue = findViewById(R.id.tvSpeedValue)
        tvSpeedUnit = findViewById(R.id.tvSpeedUnit)
        dockCard = findViewById(R.id.dockCard)
        btnWorkMode = findViewById(R.id.btnWorkMode)
        btnQuickOrder = findViewById(R.id.btnQuickOrder)
        btnHeadingMode = findViewById(R.id.btnHeadingMode)
        btnVoiceToggle = findViewById(R.id.btnVoiceToggle)
        zoomGroupCard = findViewById(R.id.zoomGroupCard)
        zoomDivider = findViewById(R.id.zoomDivider)
        btnZoomIn = findViewById(R.id.btnZoomIn)
        btnZoomOut = findViewById(R.id.btnZoomOut)
        btnRecenter = findViewById(R.id.btnRecenter)
        ivDockSearch = findViewById(R.id.ivDockSearch)
        tvDockSearch = findViewById(R.id.tvDockSearch)
        ivDockPower = findViewById(R.id.ivDockPower)
        tvDockPower = findViewById(R.id.tvDockPower)
        ivDockAvoid = findViewById(R.id.ivDockAvoid)
        tvDockAvoid = findViewById(R.id.tvDockAvoid)
        ivDockSettings = findViewById(R.id.ivDockSettings)
        tvDockSettings = findViewById(R.id.tvDockSettings)

        powerSaveOverlay = findViewById(R.id.powerSaveOverlay)
        tvPsBumpAlert = findViewById(R.id.tvPsBumpAlert)
        ivPsArrow = findViewById(R.id.ivPsArrow)
        tvPsArrow = findViewById(R.id.tvPsArrow)
        tvPsInstruction = findViewById(R.id.tvPsInstruction)
        tvPsMeta = findViewById(R.id.tvPsMeta)
    }

    private fun setupListeners() {
        btnZoomIn.setOnClickListener { mapView.zoomIn() }
        btnZoomOut.setOnClickListener { mapView.zoomOut() }
        btnQuickStats.setOnClickListener { showStatsSheet() }
        btnThemeToggle.setOnClickListener {
            val next = if (palette.isDay) ThemeMode.NIGHT else ThemeMode.DAY
            prefs().edit().putString(WorkModeService.KEY_THEME_MODE, next.prefValue).apply()
            applyThemePalette()
            toast(if (next == ThemeMode.DAY) "وضع النهار (الشمس)" else "وضع الليل (AMOLED)")
        }

        btnRecenter.setOnClickListener {
            if (!hasLocationPermission()) {
                startWorkAfterPermission = false
                permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                return@setOnClickListener
            }
            mapView.followUser = true
            if (!WorkModeBus.locationState.value.hasGpsFix) {
                startForegroundPassiveLocation()
                toast("جاري تحديد موقعك الحالي")
            }
        }
        btnHeadingMode.setOnClickListener {
            mapView.headingUp = !mapView.headingUp
            btnHeadingMode.text = if (mapView.headingUp) "H" else "N"
            btnHeadingMode.setTextColor(if (mapView.headingUp) palette.accent else palette.textPrimary)
            toast(if (mapView.headingUp) "الخريطة بتلف مع اتجاهك" else "الشمال لفوق ثابت")
        }

        btnWorkMode.setOnClickListener {
            if (WorkModeBus.isWorkModeActive.value) {
                flushTripStatsAsync("تم حفظ بيانات الرحلة وتحديث التعلم")
                stopWorkService()
            } else {
                ensureShiftStarted()
                routeLearning.resetTrip(activeRoute?.totalDistanceM ?: 0f)
                ensurePermissionsAndStartWork()
            }
        }

        btnQuickOrder.setOnClickListener {
            val next = prefs().getInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0) + 1
            prefs().edit().putInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, next).apply()
            btnQuickOrder.text = "$next أوردر +"
            toast("تم تسجيل أوردر رقم $next")
        }

        tvBumpCountChip.setOnClickListener { showManageBumpsDialog() }

        navBanner.setOnClickListener {
            activeRoute?.let {
                mapView.fitRouteBounds(it)
                toast("معاينة المسار بالكامل")
            }
        }

        btnAddStop.setOnClickListener {
            showOfflineSearchSheet(addAsStop = true)
        }
        findViewById<View>(R.id.btnCancelRoute).setOnClickListener { clearRoute() }
        btnSaveDest.setOnClickListener {
            val dest = activeDest ?: return@setOnClickListener
            promptSavePlace(dest, prefillName = activeDestName)
        }

        findViewById<View>(R.id.btnAddBump).setOnClickListener { triggerQuickBumpLog(HazardType.BUMP) }
        findViewById<View>(R.id.btnAddBump).setOnLongClickListener {
            triggerQuickBumpLog(HazardType.POTHOLE)
            true
        }
        findViewById<View>(R.id.btnPsAddBump).setOnClickListener { triggerQuickBumpLog(HazardType.BUMP) }

        findViewById<View>(R.id.btnFinishShortcutRec).setOnClickListener { finishShortcutRecordingUi() }
        findViewById<View>(R.id.btnCancelShortcutRec).setOnClickListener {
            routeLearning.cancelShortcutRecording()
            shortcutRecBar.visibility = View.GONE
            toast("تم إلغاء تسجيل الاختصار")
        }

        btnOrderSpeak.setOnClickListener {
            val ev = activeOrderEvent ?: return@setOnClickListener
            if (messageReader.isSpeaking()) messageReader.stop() else messageReader.speak(ev.rawText)
        }
        findViewById<View>(R.id.btnOrderRoute).setOnClickListener {
            val ev = activeOrderEvent ?: return@setOnClickListener
            hasActiveOrderBanner = false
            syncBannerPriority()
            if (!ev.extractedUrl.isNullOrBlank()) {
                handleIncomingLocationIntent(Intent(Intent.ACTION_VIEW, Uri.parse(ev.extractedUrl)))
            } else if (!ev.extractedLandmark.isNullOrBlank()) {
                showOfflineSearchSheet(initialQuery = ev.extractedLandmark, autoRouteIfStrongMatch = false)
            }
        }
        findViewById<View>(R.id.btnOrderDismiss).setOnClickListener {
            messageReader.stop()
            hasActiveOrderBanner = false
            activeOrderEvent = null
            syncBannerPriority()
        }

        findViewById<View>(R.id.btnGateSave).setOnClickListener {
            val name = pendingGateLandmark ?: return@setOnClickListener
            val loc = WorkModeBus.locationState.value
            val pos = if (loc.hasGpsFix) LatLon(loc.lat, loc.lon) else LatLon(mapView.centerLat, mapView.centerLon)
            db.insertSavedPlace(SavedPlace(name = name, lat = pos.lat, lon = pos.lon, note = "بوابة $pendingGateSourceApp"))
            hasActiveGateBanner = false
            pendingGateLandmark = null
            gatePromptedForCurrentOrder = true
            syncBannerPriority()
            refreshDbOnMap()
            toast("تم حفظ «$name»")
        }
        findViewById<View>(R.id.btnGateIgnore).setOnClickListener {
            val name = pendingGateLandmark
            val loc = WorkModeBus.locationState.value
            if (!name.isNullOrBlank() && loc.hasGpsFix) {
                db.insertPendingGate(PendingGate(sourceApp = pendingGateSourceApp, landmarkName = name, rawText = pendingGateRawText, lat = loc.lat, lon = loc.lon, status = 0))
            }
            hasActiveGateBanner = false
            pendingGateLandmark = null
            gatePromptedForCurrentOrder = true
            syncBannerPriority()
            toast("تأجيل لمراجعة آخر اليوم")
        }

        findViewById<View>(R.id.btnInspectorClose).setOnClickListener {
            mapInspectorCard.visibility = View.GONE
            speedoCircle.visibility = if (isPowerSaveScreen) View.GONE else View.VISIBLE
        }

        findViewById<View>(R.id.btnUndoBump).setOnClickListener {
            val idToUndo = lastLoggedBumpId
            if (idToUndo > 0L) {
                undoHandler.removeCallbacks(hideUndoRunnable)
                undoBumpBar.visibility = View.GONE
                lastLoggedBumpId = -1L
                db.deleteBump(idToUndo)
                refreshDbOnMap()
                notifyServiceUndoBump(idToUndo)
                toast("تم التراجع والحذف")
            }
        }

        btnVoiceToggle.setOnClickListener { toggleHandsFreeVoice() }
        findViewById<View>(R.id.btnSearch).setOnClickListener { showOfflineSearchSheet() }
        findViewById<View>(R.id.btnPowerSave).setOnClickListener { setPowerSaveMode(true) }
        findViewById<View>(R.id.btnExitPowerSave).setOnClickListener { setPowerSaveMode(false) }
        findViewById<View>(R.id.btnAvoidRoad).setOnClickListener { avoidCurrentStreet() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { showSettingsSheet() }

        mapView.onFollowChanged = { following -> btnRecenter.alpha = if (following) 1.0f else 0.65f }
        mapView.onMapLongPress = { ll -> showLongPressOptions(ll) }
        mapView.onMapFeatureTap = { hit -> showMapInspector(hit) }
    }

    // Banner Priority Slot prevents stacked banners from covering the map during riding
    private fun syncBannerPriority() {
        val hazardActive = WorkModeBus.activeBumpWarningMeters.value != null
        tvBumpAlert.visibility = if (hazardActive) View.VISIBLE else View.GONE
        tvVoiceBanner.visibility = if (!hazardActive && hasActiveVoiceBanner) View.VISIBLE else View.GONE
        orderCaptureBar.visibility = if (!hazardActive && !hasActiveVoiceBanner && hasActiveOrderBanner) View.VISIBLE else View.GONE
        gateConfirmCard.visibility = if (!hazardActive && !hasActiveVoiceBanner && !hasActiveOrderBanner && hasActiveGateBanner) View.VISIBLE else View.GONE
    }

    private fun ensureShiftStarted() {
        val p = prefs()
        if (p.getLong(WorkModeService.KEY_SHIFT_STARTED_MS, 0L) == 0L) {
            p.edit()
                .putLong(WorkModeService.KEY_SHIFT_STARTED_MS, System.currentTimeMillis())
                .putInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0)
                .apply()
        }
    }

    private fun showMapInspector(hit: MapFeatureHit) {
        val loc = WorkModeBus.locationState.value
        speedoCircle.visibility = View.GONE
        mapInspectorCard.visibility = View.VISIBLE

        when (hit) {
            is MapFeatureHit.Bump -> {
                val b = hit.bump
                val isPothole = b.hazardType == HazardType.POTHOLE
                val dM = GeoMath.fastDistanceMeters(loc.lat, loc.lon, b.lat, b.lon).roundToInt()
                tvInspectorBadge.text = if (b.confirmed) "${b.hazardType.labelAr} مؤكد" else "${b.hazardType.labelAr} محتمل"
                tvInspectorBadge.setTextColor(if (isPothole) palette.danger else palette.warn)
                tvInspectorTitle.text = b.note
                tvInspectorMeta.text = String.format(Locale.US, "المسافة: %s  •  التكرار: %d", formatDistAr(dM), b.hitCount)

                btnInspectorPrimary.text = if (b.confirmed) "تركيز" else "تأكيد"
                btnInspectorPrimary.setOnClickListener {
                    if (!b.confirmed) {
                        db.promoteBumpHit(b.id, "${b.hazardType.labelAr} مؤكد")
                        refreshDbOnMap()
                        notifyServiceRefreshBumps()
                        toast("تم تأكيد الـ ${b.hazardType.labelAr}")
                    } else {
                        mapView.focusOn(b.lat, b.lon, 3.0f)
                    }
                    closeInspector()
                }
                btnInspectorSecondary.text = "توجيه لهنا"
                btnInspectorSecondary.visibility = View.VISIBLE
                btnInspectorSecondary.setOnClickListener {
                    closeInspector()
                    startSingleDestination(LatLon(b.lat, b.lon), b.note)
                }
                btnInspectorDelete.setOnClickListener {
                    db.deleteBump(b.id)
                    refreshDbOnMap()
                    notifyServiceRefreshBumps()
                    closeInspector()
                    toast("تم حذف الـ ${b.hazardType.labelAr}")
                }
            }
            is MapFeatureHit.Place -> {
                val sp = hit.place
                val dM = GeoMath.fastDistanceMeters(loc.lat, loc.lon, sp.lat, sp.lon).roundToInt()
                tvInspectorBadge.text = "مكان محفوظ"
                tvInspectorBadge.setTextColor(palette.go)
                tvInspectorTitle.text = sp.name
                tvInspectorMeta.text = if (sp.note.isNotBlank()) "${sp.note} • ${formatDistAr(dM)}" else "المسافة: ${formatDistAr(dM)}"

                btnInspectorPrimary.text = "توجيه"
                btnInspectorPrimary.setOnClickListener {
                    closeInspector()
                    startSingleDestination(LatLon(sp.lat, sp.lon), sp.name)
                }
                btnInspectorSecondary.text = if (activeDest != null) "إضافة محطة" else "تعديل الاسم"
                btnInspectorSecondary.visibility = View.VISIBLE
                btnInspectorSecondary.setOnClickListener {
                    closeInspector()
                    if (activeDest != null) addStopToActiveRoute(LatLon(sp.lat, sp.lon), sp.name)
                    else promptSavePlace(LatLon(sp.lat, sp.lon), prefillName = sp.name, existingId = sp.id)
                }
                btnInspectorDelete.setOnClickListener {
                    db.deleteSavedPlace(sp.id)
                    refreshDbOnMap()
                    closeInspector()
                    toast("تم حذف ${sp.name}")
                }
            }
            is MapFeatureHit.Shortcut -> {
                val sc = hit.shortcut
                tvInspectorBadge.text = if (sc.confirmed) "اختصار مؤكد" else "مكتشف (${sc.hitCount}/2)"
                tvInspectorBadge.setTextColor(palette.go)
                tvInspectorTitle.text = sc.name
                tvInspectorMeta.text = "${sc.distanceM.roundToInt()} م" + if (sc.tags.isNotBlank()) " • ${sc.tags}" else ""

                btnInspectorPrimary.text = if (sc.confirmed) "عرض" else "تأكيد"
                btnInspectorPrimary.setOnClickListener {
                    if (!sc.confirmed) {
                        db.promoteShortcut(sc.id, 0b1111)
                        refreshDbOnMap()
                        toast("تم اعتماد الاختصار في التوجيه")
                    } else {
                        mapView.focusOn(sc.points.first().lat, sc.points.first().lon, 2.2f)
                    }
                    closeInspector()
                }
                btnInspectorSecondary.visibility = View.GONE
                btnInspectorDelete.setOnClickListener {
                    db.deleteShortcut(sc.id)
                    refreshDbOnMap()
                    closeInspector()
                    toast("تم حذف الاختصار")
                }
            }
        }
    }

    private fun closeInspector() {
        mapInspectorCard.visibility = View.GONE
        speedoCircle.visibility = if (isPowerSaveScreen) View.GONE else View.VISIBLE
    }

    private fun handleForegroundGpsToggle() {
        val gpsOn = try { fgLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        val netOn = try { fgLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        val anyOn = gpsOn || netOn
        WorkModeBus.isGpsEnabled.value = anyOn
        fgStabilizer.reset()
        WorkModeBus.locationState.value = WorkModeBus.locationState.value.copy(hasGpsFix = false, speedKmh = 0f)
        updateStatusText(WorkModeBus.locationState.value)
        if (anyOn) {
            startForegroundPassiveLocation(acceptCached = false)
            toast("جاري تحديث موقعك")
        } else {
            stopForegroundPassiveLocation()
        }
    }

    private fun startForegroundPassiveLocation(acceptCached: Boolean = true) {
        if (!hasLocationPermission()) return
        try {
            val gpsOn = fgLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            val netOn = fgLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            WorkModeBus.isGpsEnabled.value = gpsOn || netOn
            if (!gpsOn && !netOn) {
                updateStatusText(WorkModeBus.locationState.value)
                return
            }
            fgLocationManager.removeUpdates(fgLocationListener)
            if (gpsOn) fgLocationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 2f, fgLocationListener)
            if (netOn) fgLocationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3500L, 5f, fgLocationListener)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try { fgLocationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1500L, 2f, fgLocationListener) } catch (_: Exception) { }
            }
            if (acceptCached) {
                val providers = mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) providers.add(0, LocationManager.FUSED_PROVIDER)
                var best: Location? = null
                for (p in providers) {
                    try {
                        val l = fgLocationManager.getLastKnownLocation(p) ?: continue
                        if (best == null || l.time > best.time) best = l
                    } catch (_: Exception) { }
                }
                if (best != null && (System.currentTimeMillis() - best.time) < 2 * 60 * 1000L) {
                    fgLocationListener.onLocationChanged(best)
                }
            }
        } catch (_: Exception) { }
    }

    private fun stopForegroundPassiveLocation() {
        try { fgLocationManager.removeUpdates(fgLocationListener) } catch (_: Exception) { }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (mapData != null) handleIncomingLocationIntent(intent) else pendingIntentToHandle = intent
    }

    private fun loadOfflineHurghadaMap() {
        uiScope.launch {
            tvMapStatus.text = "جاري تحميل خريطة الغردقة"
            try {
                val data = withContext(Dispatchers.IO) { HurghadaMapData.loadFromAssets(this@MainActivity) }
                mapData = data
                mapView.setMapData(data)
                refreshDbOnMap()
                pendingIntentToHandle?.let {
                    handleIncomingLocationIntent(it)
                    pendingIntentToHandle = null
                }
            } catch (e: Exception) {
                tvMapStatus.text = "خطأ في تحميل الخريطة"
                toast("${e.message}")
            }
        }
    }

    private fun observeServiceBus() {
        var prevWorkActive = WorkModeBus.isWorkModeActive.value
        uiScope.launch {
            WorkModeBus.isWorkModeActive.collectLatest { active ->
                if (active) {
                    if (!prevWorkActive) {
                        ensureShiftStarted()
                        if (!routeLearning.hasMeaningfulTrip()) routeLearning.resetTrip(activeRoute?.totalDistanceM ?: 0f)
                    }
                    btnWorkMode.text = "إنهاء الشغل"
                    btnWorkMode.setBackgroundResource(R.drawable.bg_work_stop)
                    btnWorkMode.setTextColor(Color.WHITE)
                    val curOrders = prefs().getInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0)
                    btnQuickOrder.text = "$curOrders أوردر +"
                    btnQuickOrder.visibility = View.VISIBLE
                } else {
                    if (prevWorkActive && routeLearning.hasMeaningfulTrip()) {
                        flushTripStatsAsync("تم حفظ بيانات الرحلة")
                    }
                    btnWorkMode.text = "بدء الشغل"
                    btnWorkMode.setBackgroundResource(R.drawable.bg_work_start)
                    btnWorkMode.setTextColor(Color.parseColor("#0A0D10"))
                    btnQuickOrder.visibility = View.GONE
                }
                prevWorkActive = active
            }
        }

        uiScope.launch {
            WorkModeBus.locationState.collectLatest { loc ->
                if (!isPowerSaveScreen) mapView.updateUserLocation(loc)
                val spd = loc.speedKmh.roundToInt().coerceAtLeast(0)
                tvSpeedValue.text = spd.toString()
                updateSpeedoRing(spd, WorkModeBus.activeBumpWarningMeters.value)
                speedDecayHandler.removeCallbacks(speedZeroRunnable)
                if (spd > 0) speedDecayHandler.postDelayed(speedZeroRunnable, 6000L)
                if (WorkModeBus.isWorkModeActive.value || routeLearning.isRecordingShortcut) {
                    routeLearning.onLocationTick(loc)
                    if (routeLearning.isRecordingShortcut) {
                        tvShortcutRecInfo.text = "جاري تسجيل اختصار (${routeLearning.currentShortcutPointCount()} نقطة)"
                    }
                }
                maybeShowArrivalGatePrompt(loc)
                updateStatusText(loc)
                updateNavigationProgress(loc)
            }
        }

        uiScope.launch {
            WorkModeBus.activeBumpWarningMeters.collectLatest { meters ->
                val curSpd = WorkModeBus.locationState.value.speedKmh.roundToInt()
                updateSpeedoRing(curSpd, meters)
                if (meters != null) {
                    val isPothole = WorkModeBus.activeHazardType.value == HazardType.POTHOLE
                    val msg = if (isPothole) "حفرة قدامك — $meters م" else "مطب قدامك — $meters م"
                    val bgRes = if (isPothole) R.drawable.bg_alert_pothole else R.drawable.bg_alert_bump
                    tvBumpAlert.setBackgroundResource(bgRes)
                    tvBumpAlert.setTextColor(if (isPothole) Color.WHITE else Color.parseColor("#0A0D10"))
                    tvBumpAlert.text = msg
                    tvPsBumpAlert.setBackgroundResource(bgRes)
                    tvPsBumpAlert.setTextColor(if (isPothole) Color.WHITE else Color.parseColor("#0A0D10"))
                    tvPsBumpAlert.text = msg
                    tvPsBumpAlert.visibility = View.VISIBLE
                } else {
                    tvPsBumpAlert.visibility = View.INVISIBLE
                }
                syncBannerPriority()
            }
        }

        uiScope.launch {
            WorkModeBus.bumpLoggedEvent.collectLatest { bump ->
                refreshDbOnMap()
                val label = when {
                    bump.hazardType == HazardType.POTHOLE && !bump.confirmed -> "تم رصد حفرة محتملة"
                    bump.hazardType == HazardType.POTHOLE -> "تم تسجيل حفرة (${cachedBumps.size})"
                    !bump.confirmed -> "تم رصد مطب محتمل"
                    else -> "تم تسجيل مطب (${cachedBumps.size})"
                }
                showUndoBumpBar(bump.id, label)
            }
        }

        uiScope.launch {
            WorkModeBus.bumpPromotedEvent.collectLatest { bump ->
                refreshDbOnMap()
                toast("تم تأكيد ${bump.hazardType.labelAr} تلقائياً")
            }
        }

        uiScope.launch {
            OrderCaptureBus.events.collectLatest { ev -> handleCapturedWorkOrder(ev) }
        }
    }

    private fun handleCapturedWorkOrder(ev: CapturedOrderEvent) {
        activeOrderEvent = ev
        tvOrderSource.text = "${ev.sourceApp} • ${if (ev.extractedUrl != null) "رابط موقع" else "رسالة"}"
        tvOrderSummary.text = ev.extractedLandmark ?: ev.rawText.take(80)
        hasActiveOrderBanner = true
        syncBannerPriority()

        if (!ev.extractedLandmark.isNullOrBlank()) {
            pendingGateLandmark = ev.extractedLandmark
            pendingGateSourceApp = ev.sourceApp
            pendingGateRawText = ev.rawText
            gatePromptedForCurrentOrder = false
            movedSinceOrderCapture = false
            stoppedAtOrderSinceMs = 0L
        }
        if (prefs().getBoolean(WorkModeService.KEY_READ_MESSAGES_ENABLED, false)) {
            messageReader.speak(ev.rawText)
        }
    }

    private fun maybeShowArrivalGatePrompt(loc: LiveLocationState) {
        val landmark = pendingGateLandmark ?: return
        if (gatePromptedForCurrentOrder || !loc.hasGpsFix || loc.isCoarseNetworkFix) return
        if (loc.speedKmh >= 10f) {
            movedSinceOrderCapture = true
            stoppedAtOrderSinceMs = 0L
            return
        }
        if (movedSinceOrderCapture && loc.speedKmh < 3f) {
            val now = System.currentTimeMillis()
            if (stoppedAtOrderSinceMs == 0L) stoppedAtOrderSinceMs = now
            else if (now - stoppedAtOrderSinceMs >= 10_000L) {
                val dup = cachedSavedPlaces.any {
                    GeoMath.fastDistanceMeters(it.lat, it.lon, loc.lat, loc.lon) < 60f &&
                        it.name.contains(landmark.take(8), ignoreCase = true)
                }
                if (dup) { gatePromptedForCurrentOrder = true; return }
                tvGateConfirmText.text = "حفظ «$landmark» في موقع وقوفك؟"
                hasActiveGateBanner = true
                gatePromptedForCurrentOrder = true
                syncBannerPriority()
            }
        }
    }

    private fun updateSpeedoRing(speedKmh: Int, bumpMeters: Int?) {
        val r = dp(10f).toFloat()
        val bg = when {
            bumpMeters != null && (speedKmh >= 50 || bumpMeters <= 30) -> palette.panelBg(r, dp(2.5f), palette.dangerBg, palette.danger)
            bumpMeters != null -> palette.panelBg(r, dp(2.5f), palette.warnBg, palette.warn)
            else -> palette.panelBg(r, dp(2f), palette.surface, palette.border)
        }
        speedoCircle.background = bg
    }

    private fun showUndoBumpBar(bumpId: Long, label: String) {
        lastLoggedBumpId = bumpId
        tvUndoText.text = label
        undoBumpBar.visibility = View.VISIBLE
        undoHandler.removeCallbacks(hideUndoRunnable)
        undoHandler.postDelayed(hideUndoRunnable, 5500L)
    }

    private fun isSoundEnabled(): Boolean = prefs().getBoolean(WorkModeService.KEY_SOUND_ENABLED, true)
    private fun isVibrateEnabled(): Boolean = prefs().getBoolean(WorkModeService.KEY_VIBRATE_ENABLED, true)

    private fun triggerQuickBumpLog(type: HazardType = HazardType.BUMP) {
        val now = System.currentTimeMillis()
        if (now - lastManualTapMs < 1500L) return
        lastManualTapMs = now
        if (WorkModeBus.isWorkModeActive.value) {
            startService(Intent(this, WorkModeService::class.java).apply {
                action = if (type == HazardType.POTHOLE) WorkModeService.ACTION_LOG_POTHOLE else WorkModeService.ACTION_LOG_BUMP
            })
        } else {
            val st = WorkModeBus.locationState.value
            val pos = if (st.hasGpsFix && st.speedKmh >= 6f) {
                GeoMath.offsetPoint(st.lat, st.lon, (st.bearing + 180f) % 360f, ((st.speedKmh / 3.6) * 1.8).coerceIn(10.0, 24.0))
            } else LatLon(mapView.centerLat, mapView.centerLon)
            val bBearing = if (st.hasGpsFix && st.speedKmh >= 5f) st.bearing else -1f
            val note = if (type == HazardType.POTHOLE) "حفرة يدوية" else "مطب يدوي"
            val id = db.insertBump(SpeedBump(lat = pos.lat, lon = pos.lon, bearing = bBearing, note = note, hazardType = type))
            audio.play(if (type == HazardType.POTHOLE) AlertAudioManager.AlertKind.POTHOLE_LOGGED else AlertAudioManager.AlertKind.LOGGED, isVibrateEnabled(), isSoundEnabled())
            refreshDbOnMap()
            showUndoBumpBar(id, if (type == HazardType.POTHOLE) "تم تسجيل حفرة (${cachedBumps.size})" else "تم تسجيل مطب (${cachedBumps.size})")
        }
    }

    // --- Single & Multi-Stop Routing ---

    private fun startSingleDestination(dest: LatLon, label: String) {
        routeStops.clear()
        routeStops.add(dest to label)
        currentStopIndex = 0
        startRouteTo(dest, label, isReroute = false)
    }

    private fun addStopToActiveRoute(newStop: LatLon, label: String) {
        if (routeStops.isEmpty()) {
            startSingleDestination(newStop, label)
            return
        }
        routeStops.add(newStop to label)
        // Sort remaining stops nearest-first from current rider position
        val loc = WorkModeBus.locationState.value
        val rLat = if (loc.hasGpsFix) loc.lat else mapView.centerLat
        val rLon = if (loc.hasGpsFix) loc.lon else mapView.centerLon
        val remaining = routeStops.subList(currentStopIndex, routeStops.size).toList()
        val ordered = remaining.sortedBy { GeoMath.fastDistanceMeters(rLat, rLon, it.first.lat, it.first.lon) }
        for (i in ordered.indices) routeStops[currentStopIndex + i] = ordered[i]

        val cur = routeStops[currentStopIndex]
        toast("تم ترتيب ${ordered.size} محطات بالأقرب أولاً")
        startRouteTo(cur.first, cur.second, isReroute = false)
    }

    private fun startRouteTo(dest: LatLon, label: String, isReroute: Boolean = false) {
        val data = mapData ?: run {
            toast("الخريطة لسه بتحمل")
            return
        }
        activeDest = dest
        activeDestName = label
        lastAnnouncedManeuverIdx = -1

        val loc = WorkModeBus.locationState.value
        val startLat = if (loc.hasGpsFix) loc.lat else mapView.centerLat
        val startLon = if (loc.hasGpsFix) loc.lon else mapView.centerLon

        if (isReroute) audio.play(AlertAudioManager.AlertKind.REROUTE, vibrate = false, soundEnabled = isSoundEnabled())

        uiScope.launch {
            val avoidedSnapshot = cachedAvoidedIds
            val bucket = RouteLearningManager.timeBucketFor()
            if (cachedEdgeSpeedBucket != bucket) {
                cachedEdgeSpeeds = withContext(Dispatchers.IO) { db.getEdgeSpeedMap(bucket) }
                cachedEdgeSpeedBucket = bucket
            }
            val route = withContext(Dispatchers.Default) {
                HurghadaRouter.computeRoute(
                    map = data, startLat = startLat, startLon = startLon, endLat = dest.lat, endLon = dest.lon,
                    destinationName = label, avoidedWayIds = avoidedSnapshot,
                    startBearing = if (loc.hasGpsFix) loc.bearing else -1f,
                    hasReliableHeading = loc.hasGpsFix && loc.speedKmh >= 5f,
                    edgeSpeeds = cachedEdgeSpeeds, customShortcuts = cachedShortcuts, currentTimeBucket = bucket
                )
            }
            if (route == null) {
                toast("مفيش طريق متوصل للنقطة دي جوه حدود الغردقة")
                return@launch
            }
            if (!isReroute) routeLearning.setPlannedBaselineDistance(route.totalDistanceM)
            val routeBumps = withContext(Dispatchers.Default) { HurghadaRouter.findBumpsAlongRoute(route, cachedBumps) }
            activeRoute = route
            activeRouteBumps = routeBumps
            routeProgressSegIdx = 0
            currentManeuverIdx = 0

            val pendingExtras = if (currentStopIndex + 1 < routeStops.size) {
                routeStops.subList(currentStopIndex + 1, routeStops.size).map { it.first }
            } else emptyList()
            mapView.setRouteBumpIds(routeBumps.mapTo(HashSet()) { it.bump.id })
            mapView.setRoute(route, dest, pendingExtras)

            if (routeStops.size > 1) {
                tvStopBadge.text = "محطة ${currentStopIndex + 1} من ${routeStops.size}"
                tvStopBadge.visibility = View.VISIBLE
            } else {
                tvStopBadge.visibility = View.GONE
            }
            navBanner.visibility = View.VISIBLE
            updateNavigationProgress(loc)
            if (!WorkModeBus.isWorkModeActive.value && hasLocationPermission()) {
                ensureShiftStarted()
                startWorkService()
            }
        }
    }

    private fun turnArrowDrawableRes(t: TurnType): Int = when (t) {
        TurnType.RIGHT -> R.drawable.ic_turn_right
        TurnType.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
        TurnType.LEFT -> R.drawable.ic_turn_left
        TurnType.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
        TurnType.UTURN -> R.drawable.ic_turn_uturn
        TurnType.ROUNDABOUT_RIGHT -> R.drawable.ic_turn_rb_right
        TurnType.ROUNDABOUT_LEFT -> R.drawable.ic_turn_rb_left
        TurnType.ROUNDABOUT_STRAIGHT -> R.drawable.ic_turn_rb_straight
        TurnType.ROUNDABOUT_UTURN -> R.drawable.ic_turn_rb_uturn
        TurnType.STRAIGHT -> R.drawable.ic_turn_straight
        TurnType.ARRIVED -> R.drawable.ic_turn_arrived
    }

    private fun updateNavigationProgress(loc: LiveLocationState) {
        val route = activeRoute
        val cum = route?.pointCumDist
        if (route == null || route.points.size < 2 || cum == null || cum.size != route.points.size) {
            if (isPowerSaveScreen) {
                ivPsArrow.visibility = View.GONE
                tvPsArrow.visibility = View.VISIBLE
                tvPsArrow.text = loc.speedKmh.roundToInt().coerceAtLeast(0).toString()
                tvPsInstruction.text = "كم/س • وضع توفير البطارية"
                tvPsMeta.text = "${cachedBumps.size} مطب/حفرة"
            }
            return
        }

        val segCount = route.points.size - 1
        var bestSegIdx = routeProgressSegIdx.coerceIn(0, segCount - 1)
        var bestScore = Float.MAX_VALUE
        var bestRawDist = Float.MAX_VALUE
        var bestProj = GeoMath.projectOntoSegment(
            loc.lat, loc.lon, route.points[bestSegIdx].lat, route.points[bestSegIdx].lon,
            route.points[bestSegIdx + 1].lat, route.points[bestSegIdx + 1].lon
        )

        fun scanRange(from: Int, to: Int) {
            for (i in from..to) {
                val a = route.points[i]; val b = route.points[i + 1]
                val proj = GeoMath.projectOntoSegment(loc.lat, loc.lon, a.lat, a.lon, b.lat, b.lon)
                var score = proj.distM
                if (i < routeProgressSegIdx) score += 18f
                if (loc.hasGpsFix && loc.speedKmh >= 5f) {
                    val segBearing = GeoMath.bearingDegrees(a.lat, a.lon, b.lat, b.lon)
                    if (kotlin.math.abs(GeoMath.angleDelta(loc.bearing, segBearing)) > 105f) score += 28f
                }
                if (score < bestScore) { bestScore = score; bestRawDist = proj.distM; bestSegIdx = i; bestProj = proj }
            }
        }
        scanRange((routeProgressSegIdx - 2).coerceAtLeast(0), (routeProgressSegIdx + 18).coerceAtMost(segCount - 1))
        if (bestRawDist > 30f) scanRange(0, segCount - 1)

        val now = System.currentTimeMillis()
        if (loc.hasGpsFix && bestRawDist > 38f && (now - lastRerouteMs) > 3500L) {
            lastRerouteMs = now
            activeDest?.let { startRouteTo(it, activeDestName, isReroute = true) }
            return
        }

        if (bestSegIdx >= routeProgressSegIdx || bestRawDist < 16f) routeProgressSegIdx = bestSegIdx
        mapView.updateRouteProgressTrim(bestSegIdx, LatLon(bestProj.projLat, bestProj.projLon))

        val segLen = cum[bestSegIdx + 1] - cum[bestSegIdx]
        val totalPolyDistM = cum.last().coerceAtLeast(1f)
        val traveledM = (cum[bestSegIdx] + (bestProj.t * segLen).toFloat()).coerceIn(0f, totalPolyDistM)
        val remainingM = (totalPolyDistM - traveledM).coerceAtLeast(0f)

        while (currentManeuverIdx < route.maneuvers.lastIndex) {
            val m = route.maneuvers[currentManeuverIdx]
            val distToM = m.distanceFromStartM - traveledM
            val directD = GeoMath.fastDistanceMeters(loc.lat, loc.lon, m.lat, m.lon)
            if (distToM <= 4f || (distToM <= 14f && directD > 16f && loc.speedKmh >= 6f)) currentManeuverIdx++ else break
        }

        val nextIdx = currentManeuverIdx.coerceIn(0, route.maneuvers.lastIndex)
        val nextM = route.maneuvers[nextIdx]
        val distToTurn = (nextM.distanceFromStartM - traveledM).coerceAtLeast(0f).roundToInt()

        val distLabel = formatDistAr(distToTurn)
        val remLabel = formatDistAr(remainingM.roundToInt())
        val text = formatManeuverText(nextM, distToTurn, distLabel, remLabel, remainingM, route.destinationName)
        val streetSuffix = if (nextM.streetName.isNotBlank() && nextM.turnType != TurnType.ARRIVED) " • ${nextM.streetName}" else ""
        val etaMin = (remainingM / 533f).roundToInt().coerceAtLeast(1)
        val remainingBumpsOnRoute = activeRouteBumps.count { it.distanceFromStartM >= traveledM - 5f }
        val bumpsChip = if (remainingBumpsOnRoute > 0) " • $remainingBumpsOnRoute مطب" else ""
        val arrowRes = turnArrowDrawableRes(nextM.turnType)

        ivTurnArrow.setImageResource(arrowRes)
        tvTurnInstruction.text = "$text$streetSuffix"
        tvRouteMeta.text = "$remLabel • $etaMin د$bumpsChip • ${route.destinationName}"

        val afterIdx = nextIdx + 1
        if (afterIdx < route.maneuvers.size && distToTurn <= 220 && route.maneuvers[afterIdx].turnType != TurnType.ARRIVED) {
            val afterM = route.maneuvers[afterIdx]
            val gapM = (afterM.distanceFromStartM - nextM.distanceFromStartM).coerceAtLeast(0f).roundToInt()
            ivNextTurnArrow.setImageResource(turnArrowDrawableRes(afterM.turnType))
            tvNextTurnPreview.text = "وبعدها: ${formatShortManeuverText(afterM)} (${formatDistAr(gapM)})"
            llNextTurnPreview.visibility = View.VISIBLE
        } else {
            llNextTurnPreview.visibility = View.GONE
        }

        WorkModeBus.activeRouteSummary.value = "$text • باقي $remLabel ($etaMin د)"

        if (isPowerSaveScreen) {
            tvPsArrow.visibility = View.GONE
            ivPsArrow.visibility = View.VISIBLE
            ivPsArrow.setImageResource(arrowRes)
            tvPsInstruction.text = "$text$streetSuffix"
            tvPsMeta.text = "باقي $remLabel ($etaMin د)$bumpsChip • ${loc.speedKmh.toInt()} كم/س"
        }

        if (loc.hasGpsFix && nextIdx != lastAnnouncedManeuverIdx) {
            if (nextM.turnType == TurnType.ARRIVED && remainingM < 28f) {
                lastAnnouncedManeuverIdx = nextIdx
                audio.play(AlertAudioManager.AlertKind.ARRIVED, isVibrateEnabled(), isSoundEnabled())
                flushTripStatsAsync(null)
                // Auto-advance multi-stop route if another stop is queued!
                if (currentStopIndex + 1 < routeStops.size) {
                    currentStopIndex++
                    val nextStop = routeStops[currentStopIndex]
                    toast("وصلت للمحطة الأولى — توجيه للمحطة التالية: ${nextStop.second}")
                    startRouteTo(nextStop.first, nextStop.second, isReroute = false)
                }
            } else if (distToTurn in 12..60) {
                val alertKind = when (nextM.turnType) {
                    TurnType.RIGHT -> AlertAudioManager.AlertKind.RIGHT
                    TurnType.SLIGHT_RIGHT -> AlertAudioManager.AlertKind.SLIGHT_RIGHT
                    TurnType.LEFT -> AlertAudioManager.AlertKind.LEFT
                    TurnType.SLIGHT_LEFT -> AlertAudioManager.AlertKind.SLIGHT_LEFT
                    TurnType.UTURN -> AlertAudioManager.AlertKind.UTURN
                    TurnType.ROUNDABOUT_RIGHT -> AlertAudioManager.AlertKind.ROUNDABOUT_RIGHT
                    TurnType.ROUNDABOUT_LEFT -> AlertAudioManager.AlertKind.ROUNDABOUT_LEFT
                    TurnType.ROUNDABOUT_STRAIGHT -> AlertAudioManager.AlertKind.ROUNDABOUT_STRAIGHT
                    TurnType.ROUNDABOUT_UTURN -> AlertAudioManager.AlertKind.ROUNDABOUT_UTURN
                    TurnType.STRAIGHT -> if (nextM.streetName.startsWith("اختصارك")) AlertAudioManager.AlertKind.STRAIGHT else null
                    TurnType.ARRIVED -> null
                }
                if (alertKind != null) {
                    lastAnnouncedManeuverIdx = nextIdx
                    audio.play(alertKind, isVibrateEnabled(), isSoundEnabled())
                }
            }
        }
    }

    private fun formatDistAr(meters: Int): String = when {
        meters >= 1000 -> String.format(Locale.US, "%.1f كم", meters / 1000f)
        meters >= 100 -> "${((meters + 5) / 10) * 10} م"
        meters >= 20 -> "${((meters + 2) / 5) * 5} م"
        else -> "$meters م"
    }

    private fun formatManeuverText(m: RouteManeuver, distToTurn: Int, distLabel: String, remLabel: String, remainingM: Float, destName: String): String {
        val exitLabel = if (m.exitNumber > 0) " (مخرج ${m.exitNumber})" else ""
        return when (m.turnType) {
            TurnType.RIGHT -> if (distToTurn <= 18) "لف يمين الآن" else "لف يمين بعد $distLabel"
            TurnType.SLIGHT_RIGHT -> if (distToTurn <= 18) "اميل يمين الآن" else "اميل يمين بعد $distLabel"
            TurnType.LEFT -> if (distToTurn <= 18) "لف شمال الآن" else "لف شمال بعد $distLabel"
            TurnType.SLIGHT_LEFT -> if (distToTurn <= 18) "اميل شمال الآن" else "اميل شمال بعد $distLabel"
            TurnType.UTURN -> if (distToTurn <= 20) "يوتيرن الآن" else "يوتيرن بعد $distLabel"
            TurnType.ROUNDABOUT_UTURN -> "لف الصينية وارجع بعد $distLabel"
            TurnType.ROUNDABOUT_RIGHT -> "الصينية يمين$exitLabel بعد $distLabel"
            TurnType.ROUNDABOUT_LEFT -> "الصينية شمال$exitLabel بعد $distLabel"
            TurnType.ROUNDABOUT_STRAIGHT -> "عدّي الصينية طوالي$exitLabel بعد $distLabel"
            TurnType.STRAIGHT -> "كمل طوالي $distLabel"
            TurnType.ARRIVED -> if (remainingM < 30f) "وصلت: $destName" else "الوصول بعد $remLabel"
        }
    }

    private fun formatShortManeuverText(m: RouteManeuver): String = when (m.turnType) {
        TurnType.RIGHT -> "يمين"
        TurnType.SLIGHT_RIGHT -> "اميل يمين"
        TurnType.LEFT -> "شمال"
        TurnType.SLIGHT_LEFT -> "اميل شمال"
        TurnType.UTURN -> "يوتيرن"
        TurnType.ROUNDABOUT_UTURN -> "لف الصينية"
        TurnType.ROUNDABOUT_RIGHT -> "الصينية يمين"
        TurnType.ROUNDABOUT_LEFT -> "الصينية شمال"
        TurnType.ROUNDABOUT_STRAIGHT -> "الصينية طوالي"
        TurnType.STRAIGHT -> "طوالي"
        TurnType.ARRIVED -> "الوصول"
    }

    private fun clearRoute() {
        activeRoute = null
        activeRouteBumps = emptyList()
        activeDest = null
        routeStops.clear()
        currentStopIndex = 0
        WorkModeBus.activeRouteSummary.value = null
        navBanner.visibility = View.GONE
        llNextTurnPreview.visibility = View.GONE
        tvStopBadge.visibility = View.GONE
        mapView.setRouteBumpIds(emptySet())
        mapView.setRoute(null, null, emptyList())
    }

    // --- Google Maps Link Resolution (strict v2.0.1 exact-pin logic preserved!) ---

    private fun handleIncomingLocationIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_MAIN) return
        if (intent.action != Intent.ACTION_SEND && intent.data == null) return
        toast("جاري استخراج الموقع الدقيق")
        uiScope.launch {
            val parsed = withContext(Dispatchers.IO) { LocationIntentParser.parseIntent(intent) }
            when (parsed) {
                is ParsedLocationIntent.Coordinates -> {
                    toast("تم تحديد الموقع: ${parsed.label}")
                    startSingleDestination(parsed.latLon, parsed.label)
                }
                is ParsedLocationIntent.NeedsWebView -> resolveGoogleLinkViaWebView(parsed.url, parsed.hintLabel, parsed.fallbackCameraCoords)
                is ParsedLocationIntent.NeedsManualPick -> {
                    toast(parsed.message)
                    showOfflineSearchSheet(initialQuery = parsed.query, autoRouteIfStrongMatch = false)
                }
                is ParsedLocationIntent.SearchText -> {
                    parsed.networkHint?.let { toast(it) }
                    if (parsed.query.isNotBlank()) showOfflineSearchSheet(initialQuery = parsed.query, autoRouteIfStrongMatch = false)
                }
                null -> toast("ملقتش إحداثيات في الرابط")
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveGoogleLinkViaWebView(url: String, hintLabel: String?, initialCameraFallback: LatLon? = null) {
        destroyResolverWebView()
        var finished = false
        var bestCameraFallback: LatLon? = initialCameraFallback
        var latestUrl = url
        val queriedFtids = HashSet<String>()

        try {
            val cm = android.webkit.CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setCookie("https://www.google.com", "CONSENT=YES+cb.20240101-00-p0.en+FX+999; Domain=.google.com; Path=/")
            cm.setCookie("https://www.google.com", "SOCS=CAESHAgBEhJnd3NfMjAyNDAxMDEtMF9SQzIaAmVuIAEaBgiA_LyaBg; Domain=.google.com; Path=/")
        } catch (_: Exception) { }

        val wv = WebView(this)
        activeResolverWebView = wv

        fun complete(coords: LatLon?, label: String?, isExact: Boolean = true) {
            if (finished) return
            finished = true
            destroyResolverWebView()
            if (coords != null) {
                val finalLabel = LocationIntentParser.shortenAddressLabel(label) ?: hintLabel ?: "الموقع المستلم"
                toast(if (isExact) "تم تحديد الموقع بدقة: $finalLabel" else "أقرب نقطة: $finalLabel")
                startSingleDestination(coords, finalLabel)
            } else if (!hintLabel.isNullOrBlank()) {
                toast("اختر الفرع الصح يدوياً")
                showOfflineSearchSheet(initialQuery = hintLabel, autoRouteIfStrongMatch = false)
            } else {
                toast("تعذر فك رابط جوجل بدقة")
            }
        }

        fun tryResolvePlaceId(text: String?) {
            if (finished || text.isNullOrBlank()) return
            val ftid = LocationIntentParser.extractFtid(text)
            val cid = LocationIntentParser.extractCidDecimal(text)
            val key = "${ftid.orEmpty()}|${cid.orEmpty()}"
            if ((ftid == null && cid == null) || !queriedFtids.add(key)) return
            uiScope.launch {
                val resolved = withContext(Dispatchers.IO) { LocationIntentParser.resolvePlaceIdOnline(ftid, cid) }
                if (!finished && resolved != null) complete(resolved, hintLabel, isExact = true)
            }
        }

        fun inspectUrl(u: String?) {
            if (finished || u.isNullOrBlank()) return
            latestUrl = u
            if (bestCameraFallback == null) bestCameraFallback = LocationIntentParser.extractTightPlaceCameraCoords(u)
            LocationIntentParser.extractExactPinFromUrl(u)?.let { complete(it, hintLabel, isExact = true); return }
            tryResolvePlaceId(u)
        }

        val domProbeJs = """
            (function() {
                var out = { href: window.location.href || "", ogImage: "", canonical: "", pin: "", ftid: "" };
                try {
                    var og = document.querySelector('meta[property="og:image"]');
                    if (og) out.ogImage = og.content || "";
                    var can = document.querySelector('link[rel="canonical"]');
                    if (can) out.canonical = can.href || "";
                    var html = document.documentElement ? document.documentElement.innerHTML : "";
                    var m8 = html.match(/(?:!|%21|\\u0021)8m2(?:!|%21|\\u0021)3d(2\d\.\d{4,})(?:!|%21|\\u0021)4d(3\d\.\d{4,})/i);
                    if (m8) out.pin = "!8m2!3d" + m8[1] + "!4d" + m8[2];
                    else {
                        var m3 = html.match(/(?:!|%21|\\u0021)3d(2\d\.\d{4,})(?:!|%21|\\u0021)4d(3\d\.\d{4,})/i);
                        if (m3) out.pin = "!3d" + m3[1] + "!4d" + m3[2];
                    }
                    var mf = html.match(/(?:ftid=|!1s|%211s|\\u00211s)(0x[0-9a-fA-F]{8,}:0x[0-9a-fA-F]{8,})/i);
                    if (mf) out.ftid = mf[1];
                } catch (e) {}
                return JSON.stringify(out);
            })();
        """.trimIndent()

        fun inspectDom(view: WebView?) {
            if (finished || view == null) return
            view.evaluateJavascript(domProbeJs) { rawJs ->
                if (finished || rawJs.isNullOrBlank() || rawJs == "null") return@evaluateJavascript
                try {
                    val jsonStr = org.json.JSONTokener(rawJs).nextValue() as? String ?: rawJs
                    val obj = org.json.JSONObject(jsonStr)
                    val pin = obj.optString("pin")
                    if (pin.isNotEmpty()) {
                        LocationIntentParser.extractExactPinFromUrl(pin)?.let { complete(it, hintLabel, true); return@evaluateJavascript }
                    }
                    obj.optString("href").takeIf { it.isNotEmpty() }?.let { inspectUrl(it) }
                    if (!finished) obj.optString("canonical").takeIf { it.isNotEmpty() }?.let { inspectUrl(it) }
                    if (!finished) obj.optString("ogImage").takeIf { it.isNotEmpty() }?.let {
                        LocationIntentParser.extractExactPinFromAnyUrlOrHtml(it, latestUrl)?.let { c -> complete(c, hintLabel, true); return@evaluateJavascript }
                    }
                    if (!finished) obj.optString("ftid").takeIf { it.isNotEmpty() }?.let { tryResolvePlaceId("ftid=$it") }
                } catch (_: Exception) { }
            }
        }

        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.loadsImagesAutomatically = false
        wv.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                inspectUrl(target)
                return target.startsWith("intent:") || target.startsWith("geo:") || target.startsWith("market:")
            }
            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) = inspectUrl(pageUrl)
            override fun onPageFinished(view: WebView?, pageUrl: String?) { inspectUrl(pageUrl); inspectDom(view) }
        }
        val poll = object : Runnable {
            override fun run() {
                if (finished) return
                inspectUrl(wv.url); inspectDom(wv)
                if (!finished) resolverHandler.postDelayed(this, 450L)
            }
        }
        resolverHandler.postDelayed(poll, 450L)
        resolverHandler.postDelayed({
            complete(bestCameraFallback ?: LocationIntentParser.extractTightPlaceCameraCoords(latestUrl), hintLabel, false)
        }, 11_000L)
        wv.loadUrl(url)
    }

    private fun destroyResolverWebView() {
        resolverHandler.removeCallbacksAndMessages(null)
        try { activeResolverWebView?.stopLoading(); activeResolverWebView?.destroy() } catch (_: Exception) { }
        activeResolverWebView = null
    }

    // --- Map Long Press & Avoid Duration ---

    private fun showLongPressOptions(ll: LatLon) {
        val scAction = if (routeLearning.isRecordingShortcut) "إنهاء وحفظ الاختصار" else "بدء تسجيل اختصار"
        val items = mutableListOf("توجيه لهنا", "إضافة مطب", "إضافة حفرة", "حفظ المكان", "تجنّب الشارع", scAction)
        if (activeDest != null) items.add(1, "إضافة كمحطة تانية")
        mapView.setAutoFollowPaused(true)
        AlertDialog.Builder(this)
            .setTitle("نقطة على الخريطة")
            .setOnDismissListener { mapView.setAutoFollowPaused(false) }
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "توجيه لهنا" -> startSingleDestination(ll, "نقطة مختارة")
                    "إضافة كمحطة تانية" -> addStopToActiveRoute(ll, "محطة إضافية")
                    "إضافة مطب" -> {
                        val id = db.insertBump(SpeedBump(lat = ll.lat, lon = ll.lon, note = "مطب على الخريطة", hazardType = HazardType.BUMP))
                        refreshDbOnMap(); notifyServiceRefreshBumps(); showUndoBumpBar(id, "تم إضافة المطب")
                    }
                    "إضافة حفرة" -> {
                        val id = db.insertBump(SpeedBump(lat = ll.lat, lon = ll.lon, note = "حفرة على الخريطة", hazardType = HazardType.POTHOLE))
                        refreshDbOnMap(); notifyServiceRefreshBumps(); showUndoBumpBar(id, "تم إضافة الحفرة")
                    }
                    "حفظ المكان" -> promptSavePlace(ll)
                    "تجنّب الشارع" -> {
                        val hit = mapData?.findNearestWayInfo(ll.lat, ll.lon)
                        if (hit != null && hit.wayId > 0) promptAvoidDuration(hit.wayId, hit.name.ifBlank { "الشارع ده" })
                        else toast("مفيش شارع قريب")
                    }
                    scAction -> if (routeLearning.isRecordingShortcut) finishShortcutRecordingUi() else startShortcutRecordingUi()
                }
            }
            .show()
    }

    private fun promptAvoidDuration(wayId: Long, label: String) {
        val options = arrayOf("7 أيام", "14 يوم", "دائم (حتى ألغيه)")
        val daysArr = intArrayOf(7, 14, 0)
        AlertDialog.Builder(this)
            .setTitle("تجنّب «$label»")
            .setItems(options) { _, idx ->
                val days = daysArr[idx]
                db.addAvoidedWay(wayId, "تجنب: $label", days)
                audio.play(AlertAudioManager.AlertKind.AVOIDED, isVibrateEnabled(), isSoundEnabled())
                refreshDbOnMap()
                toast(if (days <= 0) "تم الحظر الدائم" else "تم التجنّب $days يوم")
                activeDest?.let { startRouteTo(it, activeDestName, isReroute = true) }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun avoidCurrentStreet() {
        val data = mapData ?: return
        val route = activeRoute
        val loc = WorkModeBus.locationState.value
        var targetLat = if (loc.hasGpsFix) loc.lat else mapView.centerLat
        var targetLon = if (loc.hasGpsFix) loc.lon else mapView.centerLon
        if (route != null && route.points.size >= 2) {
            val aheadIdx = (routeProgressSegIdx + 2).coerceAtMost(route.points.lastIndex)
            targetLat = route.points[aheadIdx].lat; targetLon = route.points[aheadIdx].lon
        }
        val hit = data.findNearestWayInfo(targetLat, targetLon)
        if (hit != null && hit.wayId > 0) promptAvoidDuration(hit.wayId, hit.name.ifBlank { "شارع مقفول" })
        else toast("مفيش شارع قريب")
    }

    private fun promptSavePlace(ll: LatLon, prefillName: String = "", existingId: Long = -1L) {
        val input = EditText(this).apply {
            hint = "مثال: بوابة فندق هيلتون"
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            if (prefillName.isNotBlank() && prefillName != "الموقع المستلم" && prefillName != "نقطة مختارة") {
                setText(prefillName); setSelection(prefillName.length)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(if (existingId > 0) "تعديل اسم المكان" else "حفظ المكان")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    if (existingId > 0) db.updateSavedPlace(existingId, name) else db.insertSavedPlace(SavedPlace(name = name, lat = ll.lat, lon = ll.lon))
                    refreshDbOnMap(); toast("تم حفظ $name")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun toggleHandsFreeVoice() {
        if (voiceManager.isListening) { voiceManager.stop(); return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startMapVoiceAfterMicPerm = true
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceManager.startMapVoiceCommand()
    }

    // --- Industrial Bottom Sheet Helper ---

    private fun createBottomSheet(layoutRes: Int): Pair<Dialog, View> {
        val view = layoutInflater.inflate(layoutRes, null)
        val dialog = Dialog(this, R.style.Theme_HurghadaNav_BottomSheet)
        dialog.setContentView(view)
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        return dialog to view
    }

    // --- Offline Search Sheet + 1-Tap Quick Stops ---

    private fun showOfflineSearchSheet(
        initialQuery: String = "",
        autoStartVoice: Boolean = false,
        autoRouteIfStrongMatch: Boolean = false,
        addAsStop: Boolean = false
    ) {
        val data = mapData ?: return
        mapView.setAutoFollowPaused(true)
        val (dialog, view) = createBottomSheet(R.layout.dialog_search)
        val tvTitle = view.findViewById<TextView>(R.id.tvSearchTitle)
        val et = view.findViewById<EditText>(R.id.etSearchQuery)
        val btnVoice = view.findViewById<ImageButton>(R.id.btnVoiceSearchDialog)
        val tvHint = view.findViewById<TextView>(R.id.tvSearchHintStatus)
        val lv = view.findViewById<ListView>(R.id.lvSearchResults)
        val chipContainer = view.findViewById<LinearLayout>(R.id.llCategoryChips)

        view.findViewById<View>(R.id.btnCloseSearchSheet).setOnClickListener { dialog.dismiss() }
        tvTitle.text = if (addAsStop) "إضافة محطة ثانية" else "بحث أوفلاين (${data.pois.size + cachedSavedPlaces.size})"
        activeSearchEditText = et
        activeSearchStatusTv = tvHint

        val customPois = cachedSavedPlaces.map { PoiItem(it.lat, it.lon, it.name, "", "محفوظ", priority = 0, isCustomSaved = true) }
        val allItems = customPois + data.pois
        val loc = WorkModeBus.locationState.value
        var selectedCategory = "all"
        var filtered = SearchEngine.search(allItems, "", loc.lat, loc.lon, loc.hasGpsFix, categoryFilter = selectedCategory)

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): PoiItem = filtered[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_search_result, parent, false)
                val p = filtered[position]
                row.findViewById<TextView>(R.id.tvPoiCat).text = p.category
                row.findViewById<TextView>(R.id.tvPoiPrimary).text = p.nameAr
                val tvSec = row.findViewById<TextView>(R.id.tvPoiSecondary)
                if (p.nameEn.isNotBlank() && !p.nameEn.equals(p.nameAr, ignoreCase = true)) {
                    tvSec.text = p.nameEn; tvSec.visibility = View.VISIBLE
                } else tvSec.visibility = View.GONE
                val tvDist = row.findViewById<TextView>(R.id.tvPoiDist)
                val curLoc = WorkModeBus.locationState.value
                if (curLoc.hasGpsFix) {
                    tvDist.text = formatDistAr(GeoMath.fastDistanceMeters(curLoc.lat, curLoc.lon, p.lat, p.lon).roundToInt())
                    tvDist.visibility = View.VISIBLE
                } else tvDist.visibility = View.GONE
                return row
            }
        }
        lv.adapter = adapter
        activeSearchDialog = dialog
        dialog.setOnDismissListener {
            searchJob?.cancel()
            activeSearchDialog = null
            activeSearchEditText = null
            activeSearchStatusTv = null
            voiceManager.stop()
            mapView.setAutoFollowPaused(false)
        }

        fun runQuickStop(kind: QuickStopKind) {
            val cur = WorkModeBus.locationState.value
            val refLat = if (cur.hasGpsFix) cur.lat else mapView.centerLat
            val refLon = if (cur.hasGpsFix) cur.lon else mapView.centerLon
            val hits = QuickStopFinder.findNearest(allItems, kind, refLat, refLon, 15)
            filtered = hits
            adapter.notifyDataSetChanged()
            tvHint.text = if (hits.isEmpty()) "لا توجد نتائج لـ ${kind.labelAr}" else "أقرب ${hits.size} ${kind.labelAr} مرتبة بالمسافة"
        }
        view.findViewById<View>(R.id.btnQuickFuel).setOnClickListener { runQuickStop(QuickStopKind.FUEL) }
        view.findViewById<View>(R.id.btnQuickPharmacy).setOnClickListener { runQuickStop(QuickStopKind.PHARMACY) }
        view.findViewById<View>(R.id.btnQuickMechanic).setOnClickListener { runQuickStop(QuickStopKind.MECHANIC) }
        view.findViewById<View>(R.id.btnQuickMosque).setOnClickListener { runQuickStop(QuickStopKind.MOSQUE) }

        fun runFilter(q: String, tryAutoRoute: Boolean = false) {
            searchJob?.cancel()
            searchJob = uiScope.launch {
                if (q.isNotEmpty() && !tryAutoRoute) delay(70L)
                val curLoc = WorkModeBus.locationState.value
                val cat = selectedCategory
                val results = withContext(Dispatchers.Default) {
                    SearchEngine.search(allItems, q, curLoc.lat, curLoc.lon, curLoc.hasGpsFix, categoryFilter = cat)
                }
                filtered = results
                adapter.notifyDataSetChanged()
                tvHint.text = when {
                    q.isBlank() -> "اختر خدمة قريبة أو ابحث بالاسم"
                    results.isEmpty() -> "لا توجد نتيجة أوفلاين لـ «$q»"
                    else -> "${results.size} نتيجة"
                }
                if (tryAutoRoute && results.size == 1) {
                    val only = results.first()
                    dialog.dismiss()
                    if (addAsStop) addStopToActiveRoute(LatLon(only.lat, only.lon), only.nameAr)
                    else startSingleDestination(LatLon(only.lat, only.lon), only.nameAr)
                }
            }
        }

        val chips = listOf("all" to "الكل", "saved" to "محفوظة", "hotel" to "فنادق", "hospital" to "صحة", "fuel" to "بنزين", "mall" to "مولات", "mosque" to "مساجد", "food" to "أكل", "street" to "شوارع")
        val chipViews = ArrayList<Pair<String, TextView>>()
        for ((key, label) in chips) {
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
                setOnClickListener {
                    selectedCategory = key
                    for ((k, v) in chipViews) {
                        val active = k == selectedCategory
                        v.setBackgroundResource(if (active) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
                        v.setTextColor(if (active) Color.WHITE else Color.parseColor("#8F9BA8"))
                    }
                    runFilter(et.text?.toString() ?: "")
                }
            }
            val active = key == selectedCategory
            tv.setBackgroundResource(if (active) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
            tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#8F9BA8"))
            chipViews.add(key to tv)
            chipContainer.addView(tv)
        }

        btnVoice.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                startSingleVoiceAfterMicPerm = true
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                tvHint.text = "استماع صوتي..."
                voiceManager.startSearchDictation()
            }
        }
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = runFilter(s?.toString() ?: "")
            override fun afterTextChanged(s: Editable?) {}
        })
        lv.setOnItemClickListener { _, _, position, _ ->
            val item = filtered.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            if (addAsStop) addStopToActiveRoute(LatLon(item.lat, item.lon), item.nameAr)
            else startSingleDestination(LatLon(item.lat, item.lon), item.nameAr)
        }

        dialog.show()
        if (initialQuery.isNotEmpty()) { et.setText(initialQuery); et.setSelection(initialQuery.length); runFilter(initialQuery, autoRouteIfStrongMatch) }
        else if (autoStartVoice) btnVoice.performClick()
    }

    // --- Industrial Settings Bottom Sheet ---

    private fun showSettingsSheet() {
        val p = prefs()
        val (dialog, v) = createBottomSheet(R.layout.sheet_settings)
        v.findViewById<View>(R.id.btnCloseSettings).setOnClickListener { dialog.dismiss() }

        // Theme Mode segmented selector
        val bAuto = v.findViewById<Button>(R.id.btnThemeAuto)
        val bDay = v.findViewById<Button>(R.id.btnThemeDay)
        val bNight = v.findViewById<Button>(R.id.btnThemeNight)
        fun paintThemeBtns() {
            val m = currentThemeMode()
            listOf(bAuto to ThemeMode.AUTO, bDay to ThemeMode.DAY, bNight to ThemeMode.NIGHT).forEach { (btn, mode) ->
                val sel = m == mode
                btn.setBackgroundResource(if (sel) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
                btn.setTextColor(if (sel) Color.WHITE else Color.parseColor("#8F9BA8"))
            }
        }
        paintThemeBtns()
        listOf(bAuto to ThemeMode.AUTO, bDay to ThemeMode.DAY, bNight to ThemeMode.NIGHT).forEach { (btn, mode) ->
            btn.setOnClickListener {
                p.edit().putString(WorkModeService.KEY_THEME_MODE, mode.prefValue).apply()
                paintThemeBtns()
                applyThemePalette()
            }
        }

        // Voice Pack segmented selector
        val bVAr = v.findViewById<Button>(R.id.btnVoiceAr)
        val bVEn = v.findViewById<Button>(R.id.btnVoiceEn)
        val bVTone = v.findViewById<Button>(R.id.btnVoiceTones)
        fun paintVoiceBtns() {
            val cur = audio.getVoicePack()
            listOf(bVAr to AlertAudioManager.VoicePack.AR_CLONED, bVEn to AlertAudioManager.VoicePack.EN_CLONED, bVTone to AlertAudioManager.VoicePack.TONES).forEach { (btn, pk) ->
                val sel = cur == pk
                btn.setBackgroundResource(if (sel) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
                btn.setTextColor(if (sel) Color.WHITE else Color.parseColor("#8F9BA8"))
            }
        }
        paintVoiceBtns()
        listOf(bVAr to AlertAudioManager.VoicePack.AR_CLONED, bVEn to AlertAudioManager.VoicePack.EN_CLONED, bVTone to AlertAudioManager.VoicePack.TONES).forEach { (btn, pk) ->
            btn.setOnClickListener {
                audio.setVoicePack(pk)
                paintVoiceBtns()
                audio.playPackPreview(AlertAudioManager.AlertKind.BUMP, pk)
            }
        }

        // Switches
        val swSound = v.findViewById<SwitchCompat>(R.id.swSound).apply { isChecked = p.getBoolean(WorkModeService.KEY_SOUND_ENABLED, true) }
        val swVib = v.findViewById<SwitchCompat>(R.id.swVibrate).apply { isChecked = p.getBoolean(WorkModeService.KEY_VIBRATE_ENABLED, true) }
        val swAutoRead = v.findViewById<SwitchCompat>(R.id.swAutoRead).apply { isChecked = p.getBoolean(WorkModeService.KEY_READ_MESSAGES_ENABLED, false) }
        val swAutoDet = v.findViewById<SwitchCompat>(R.id.swAutoDetect).apply { isChecked = p.getBoolean(WorkModeService.KEY_AUTO_DETECT_BUMPS, true) }
        val swCal = v.findViewById<SwitchCompat>(R.id.swCalibration).apply { isChecked = p.getBoolean(WorkModeService.KEY_CALIBRATION_SENSORS, false) }

        swSound.setOnCheckedChangeListener { _, on -> p.edit().putBoolean(WorkModeService.KEY_SOUND_ENABLED, on).apply() }
        swVib.setOnCheckedChangeListener { _, on -> p.edit().putBoolean(WorkModeService.KEY_VIBRATE_ENABLED, on).apply() }
        swAutoRead.setOnCheckedChangeListener { _, on -> p.edit().putBoolean(WorkModeService.KEY_READ_MESSAGES_ENABLED, on).apply() }
        swAutoDet.setOnCheckedChangeListener { _, on -> p.edit().putBoolean(WorkModeService.KEY_AUTO_DETECT_BUMPS, on).apply(); notifyServiceRefreshPrefs() }
        swCal.setOnCheckedChangeListener { _, on -> p.edit().putBoolean(WorkModeService.KEY_CALIBRATION_SENSORS, on).apply(); notifyServiceRefreshPrefs() }

        // Bump Sensitivity SeekBar (progress 0..70 -> scale 0.70..1.40)
        val tvSens = v.findViewById<TextView>(R.id.tvSensLabel)
        val sbSens = v.findViewById<SeekBar>(R.id.sbSensitivity)
        val curSens = p.getFloat(WorkModeService.KEY_BUMP_SENSITIVITY, 1.0f).coerceIn(0.70f, 1.40f)
        sbSens.progress = ((curSens - 0.70f) * 100f).roundToInt().coerceIn(0, 70)
        fun sensText(sc: Float): String = when {
            sc < 0.88f -> String.format(Locale.US, "حساس (%.2fx)", sc)
            sc > 1.15f -> String.format(Locale.US, "قوي (%.2fx)", sc)
            else -> String.format(Locale.US, "متوازن (%.2fx)", sc)
        }
        tvSens.text = sensText(curSens)
        sbSens.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sc = 0.70f + progress / 100f
                tvSens.text = sensText(sc)
                if (fromUser) p.edit().putFloat(WorkModeService.KEY_BUMP_SENSITIVITY, sc).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) = notifyServiceRefreshPrefs()
        })

        // Alert Distance segmented selector
        val bDClose = v.findViewById<Button>(R.id.btnDistClose)
        val bDMed = v.findViewById<Button>(R.id.btnDistMed)
        val bDEarly = v.findViewById<Button>(R.id.btnDistEarly)
        fun paintDistBtns() {
            val sc = p.getFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, 1.0f)
            val activeIdx = when { sc < 0.9f -> 0; sc > 1.15f -> 2; else -> 1 }
            listOf(bDClose, bDMed, bDEarly).forEachIndexed { idx, btn ->
                btn.setBackgroundResource(if (idx == activeIdx) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
                btn.setTextColor(if (idx == activeIdx) Color.WHITE else Color.parseColor("#8F9BA8"))
            }
        }
        paintDistBtns()
        bDClose.setOnClickListener { p.edit().putFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, 0.75f).apply(); paintDistBtns() }
        bDMed.setOnClickListener { p.edit().putFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, 1.0f).apply(); paintDistBtns() }
        bDEarly.setOnClickListener { p.edit().putFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, 1.35f).apply(); paintDistBtns() }

        // Tool rows
        v.findViewById<View>(R.id.btnOpenVoiceLibrary).setOnClickListener { dialog.dismiss(); showVoiceLibrarySheet() }
        v.findViewById<View>(R.id.btnRowStats).setOnClickListener { dialog.dismiss(); showStatsSheet() }
        v.findViewById<View>(R.id.btnRowShortcuts).setOnClickListener { dialog.dismiss(); showShortcutsDialog() }
        v.findViewById<View>(R.id.btnRowPlaces).setOnClickListener { dialog.dismiss(); showManageSavedPlacesDialog() }
        v.findViewById<View>(R.id.btnRowBumps).setOnClickListener { dialog.dismiss(); showManageBumpsDialog() }
        v.findViewById<View>(R.id.btnRowAvoided).setOnClickListener { dialog.dismiss(); showManageAvoidedWaysDialog() }
        v.findViewById<View>(R.id.btnRowGates).setOnClickListener { dialog.dismiss(); showPendingGatesDialog() }
        v.findViewById<View>(R.id.btnRowWorkApps).setOnClickListener { dialog.dismiss(); showWorkAppsIntegrationDialog() }
        v.findViewById<View>(R.id.btnRowBackup).setOnClickListener {
            dialog.dismiss()
            backupCreateLauncher.launch("hurghada_nav_backup_${SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}.json")
        }
        v.findViewById<View>(R.id.btnRowRestore).setOnClickListener {
            dialog.dismiss()
            backupOpenLauncher.launch(arrayOf("application/json", "*/*"))
        }

        val d = mapData
        v.findViewById<TextView>(R.id.tvAboutVersion).text = if (d != null) {
            "HurghadaNav v4.0.0 • ${d.nodeCount} عقدة • ${d.pois.size} معلم"
        } else "HurghadaNav v4.0.0"

        dialog.show()
    }

    // --- Industrial KPI Stats & Shift Sheet ---

    private fun showStatsSheet() {
        val p = prefs()
        val (dialog, v) = createBottomSheet(R.layout.sheet_stats)
        v.findViewById<View>(R.id.btnCloseStats).setOnClickListener { dialog.dismiss() }

        val tvTimer = v.findViewById<TextView>(R.id.tvShiftTimer)
        val tvOrders = v.findViewById<TextView>(R.id.tvShiftOrders)
        val tvDist = v.findViewById<TextView>(R.id.tvKpiDist)
        val tvSaved = v.findViewById<TextView>(R.id.tvKpiSaved)
        val tvFuel = v.findViewById<TextView>(R.id.tvKpiFuel)
        val tvPerOrder = v.findViewById<TextView>(R.id.tvKpiPerOrder)
        val tvBumps = v.findViewById<TextView>(R.id.tvKpiBumps)
        val tvShortcuts = v.findViewById<TextView>(R.id.tvKpiShortcuts)
        val tvAllTime = v.findViewById<TextView>(R.id.tvAllTimeSummary)

        fun render() {
            val kmPerL = p.getFloat(WorkModeService.KEY_KM_PER_LITER, RouteLearningManager.DEFAULT_KM_PER_LITER)
            val fuelPrice = p.getFloat(WorkModeService.KEY_FUEL_PRICE_EGP, RouteLearningManager.DEFAULT_FUEL_PRICE_EGP)
            val s = db.getDailyStatsSummary(kmPerL, fuelPrice)
            val shiftStart = p.getLong(WorkModeService.KEY_SHIFT_STARTED_MS, 0L)
            val orders = p.getInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0)
            val elapsedMin = if (shiftStart > 0L) ((System.currentTimeMillis() - shiftStart) / 60_000L).coerceAtLeast(0L) else 0L
            tvTimer.text = String.format(Locale.US, "%02d:%02d", elapsedMin / 60, elapsedMin % 60)
            tvOrders.text = orders.toString()
            tvDist.text = String.format(Locale.US, "%.1f كم", s.distanceKmToday)
            tvSaved.text = String.format(Locale.US, "%.1f ج", s.savedEgpToday)
            tvFuel.text = String.format(Locale.US, "%.1f ج", s.fuelCostEgpToday)
            tvPerOrder.text = if (orders > 0) String.format(Locale.US, "%.1f ج", s.fuelCostEgpToday / orders) else "--"
            tvBumps.text = "${s.confirmedBumps} مؤكد • ${s.pendingBumps} محتمل"
            tvShortcuts.text = s.confirmedShortcuts.toString()
            tvAllTime.text = String.format(Locale.US, "الإجمالي: %d مشوار • %.1f كم • %.1f ج بنزين", s.totalTrips, s.totalDistanceKm, s.totalFuelCostEgp)
            btnQuickOrder.text = "$orders أوردر +"
        }
        render()

        v.findViewById<View>(R.id.btnShiftOrderPlus).setOnClickListener {
            ensureShiftStarted()
            p.edit().putInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, p.getInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0) + 1).apply()
            render()
        }
        v.findViewById<View>(R.id.btnShiftOrderMinus).setOnClickListener {
            val cur = (p.getInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0) - 1).coerceAtLeast(0)
            p.edit().putInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, cur).apply()
            render()
        }
        v.findViewById<View>(R.id.btnResetShift).setOnClickListener {
            p.edit().putLong(WorkModeService.KEY_SHIFT_STARTED_MS, 0L).putInt(WorkModeService.KEY_SHIFT_ORDERS_COUNT, 0).apply()
            render(); toast("تم تصفير الشيفت")
        }
        v.findViewById<View>(R.id.btnEditFuelStats).setOnClickListener { showFuelSettingsDialog(p) { render() } }
        dialog.show()
    }

    private fun showFuelSettingsDialog(p: android.content.SharedPreferences, onSaved: () -> Unit = {}) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val pad = dp(16f); setPadding(pad, pad, pad, 0) }
        val etKmL = EditText(this).apply {
            hint = "كم لكل لتر (مثال: 32)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(p.getFloat(WorkModeService.KEY_KM_PER_LITER, RouteLearningManager.DEFAULT_KM_PER_LITER).toString())
            setTextColor(palette.textPrimary); setHintTextColor(palette.textSecondary)
        }
        val etPrice = EditText(this).apply {
            hint = "سعر لتر البنزين بالجنيه"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(p.getFloat(WorkModeService.KEY_FUEL_PRICE_EGP, RouteLearningManager.DEFAULT_FUEL_PRICE_EGP).toString())
            setTextColor(palette.textPrimary); setHintTextColor(palette.textSecondary)
        }
        box.addView(etKmL); box.addView(etPrice)
        AlertDialog.Builder(this)
            .setTitle("معايرة البنزين")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                p.edit()
                    .putFloat(WorkModeService.KEY_KM_PER_LITER, etKmL.text.toString().toFloatOrNull()?.coerceIn(5f, 80f) ?: RouteLearningManager.DEFAULT_KM_PER_LITER)
                    .putFloat(WorkModeService.KEY_FUEL_PRICE_EGP, etPrice.text.toString().toFloatOrNull()?.coerceIn(1f, 200f) ?: RouteLearningManager.DEFAULT_FUEL_PRICE_EGP)
                    .apply()
                onSaved(); toast("تم الحفظ")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // --- Voice Library Sheet (Preview & Re-record ANY of the 42 clips!) ---

    private fun showVoiceLibrarySheet() {
        val (dialog, v) = createBottomSheet(R.layout.sheet_voice_library)
        val lv = v.findViewById<ListView>(R.id.lvVoiceClips)
        val kinds = AlertAudioManager.AlertKind.values().toList()
        val recHandler = Handler(Looper.getMainLooper())
        var activeRecorder: MediaRecorder? = null
        var tempFile: File? = null

        fun stopRecorder() {
            recHandler.removeCallbacksAndMessages(null)
            activeRecorder?.let { try { it.stop() } catch (_: Exception) {}; try { it.release() } catch (_: Exception) {} }
            activeRecorder = null; tempFile?.delete(); tempFile = null
        }

        val pack = audio.getVoicePack()
        v.findViewById<TextView>(R.id.tvVoiceLibSub).text = "الباقة الحالية: ${pack.labelAr} • اضغط تشغيل أو مايك لإعادة التسجيل"
        v.findViewById<View>(R.id.btnCloseVoiceLib).setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { stopRecorder() }

        lateinit var adapter: BaseAdapter
        fun recordClip(kind: AlertAudioManager.AlertKind, btn: ImageButton) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 202)
                toast("اسمح بصلاحية الميكروفون")
                return
            }
            voiceManager.stop()
            stopRecorder()
            val finalFile = audio.voiceFileFor(kind)
            val tmp = File(finalFile.parentFile, "${kind.fileKey}.tmp.m4a")
            tempFile = tmp
            btn.isEnabled = false
            btn.setBackgroundResource(R.drawable.bg_work_stop)
            try {
                val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
                activeRecorder = rec
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setOutputFile(tmp.absolutePath)
                rec.prepare(); rec.start()
                toast("اتكلم الآن (2 ثانية): ${AlertAudioManager.labelAr(kind)}")
                recHandler.postDelayed({
                    try {
                        rec.stop(); rec.release(); activeRecorder = null
                        if (tmp.exists() && tmp.length() > 500L) {
                            finalFile.delete(); tmp.renameTo(finalFile); tempFile = null
                            adapter.notifyDataSetChanged()
                            audio.play(kind, vibrate = false, soundEnabled = true)
                        } else {
                            tmp.delete(); tempFile = null; toast("التسجيل قصير جداً")
                        }
                    } catch (_: Exception) { stopRecorder() }
                    btn.isEnabled = true; btn.setBackgroundResource(R.drawable.bg_btn_dark)
                }, 2100L)
            } catch (e: Exception) {
                stopRecorder(); btn.isEnabled = true; btn.setBackgroundResource(R.drawable.bg_btn_dark)
                toast("خطأ: ${e.message}")
            }
        }

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = kinds.size
            override fun getItem(position: Int): AlertAudioManager.AlertKind = kinds[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_voice_clip, parent, false)
                val k = kinds[position]
                val hasCustom = audio.hasCustomVoice(k)
                row.findViewById<View>(R.id.vClipStatus).setBackgroundResource(if (hasCustom) R.drawable.bg_gps_dot_green else R.drawable.bg_gps_dot_amber)
                row.findViewById<TextView>(R.id.tvClipLabel).text = AlertAudioManager.labelAr(k)
                row.findViewById<TextView>(R.id.tvClipSource).text = if (hasCustom) "تسجيل يدوي" else "صوتك المدمج (${pack.labelAr})"
                row.findViewById<View>(R.id.btnClipPlay).setOnClickListener { audio.playPackPreview(k, pack) }
                val recBtn = row.findViewById<ImageButton>(R.id.btnClipRecord)
                recBtn.setOnClickListener { recordClip(k, recBtn) }
                return row
            }
        }
        lv.adapter = adapter
        v.findViewById<View>(R.id.btnResetAllVoices).setOnClickListener {
            audio.deleteAllCustomVoices()
            adapter.notifyDataSetChanged()
            toast("تم الرجوع للصوت المدمج")
        }
        dialog.show()
    }

    // --- Shortcuts, Places, Bumps, Avoided, Work Apps, Pending Gates ---

    private fun startShortcutRecordingUi() {
        routeLearning.startShortcutRecording(WorkModeBus.locationState.value)
        tvShortcutRecInfo.text = "جاري تسجيل اختصار"
        shortcutRecBar.visibility = View.VISIBLE
        audio.play(AlertAudioManager.AlertKind.SHORTCUT_START, isVibrateEnabled(), isSoundEnabled())
    }

    private fun finishShortcutRecordingUi() {
        if (!routeLearning.isRecordingShortcut) { toast("لا يوجد تسجيل نشط"); return }
        val loc = WorkModeBus.locationState.value
        val etName = EditText(this).apply {
            hint = "اسم الاختصار"
            setTextColor(palette.textPrimary); setHintTextColor(palette.textSecondary)
        }
        val tags = arrayOf("شارع ضيق", "مطبات عالية", "اتجاه واحد", "سالك بالليل")
        val checked = BooleanArray(tags.size)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; val pad = dp(16f); setPadding(pad, pad, pad, 0)
            addView(etName)
            tags.forEachIndexed { i, t ->
                addView(CheckBox(this@MainActivity).apply {
                    text = t; setTextColor(palette.textPrimary)
                    setOnCheckedChangeListener { _, isC -> checked[i] = isC }
                })
            }
        }
        AlertDialog.Builder(this)
            .setTitle("حفظ الاختصار")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val tagStr = tags.indices.filter { checked[it] }.joinToString(" • ") { tags[it] }
                val saved = routeLearning.finishShortcutRecording(db, etName.text.toString().ifBlank { "اختصار محفوظ" }, tagStr, loc)
                shortcutRecBar.visibility = View.GONE
                if (saved != null) {
                    audio.play(AlertAudioManager.AlertKind.SHORTCUT_SAVED, isVibrateEnabled(), isSoundEnabled())
                    refreshDbOnMap(); toast("تم حفظ الاختصار (${saved.distanceM.roundToInt()} م)")
                } else toast("المسافة قصيرة جداً")
            }
            .setNegativeButton("إلغاء") { _, _ -> routeLearning.cancelShortcutRecording(); shortcutRecBar.visibility = View.GONE }
            .show()
    }

    private fun showShortcutsDialog() {
        val list = cachedShortcuts
        val recLabel = if (routeLearning.isRecordingShortcut) "إنهاء وحفظ الاختصار الحالي" else "بدء تسجيل اختصار جديد"
        val items = ArrayList<String>().apply {
            add(recLabel)
            list.forEach { sc ->
                val st = if (sc.confirmed) "مؤكد" else "مكتشف ${sc.hitCount}/2"
                add("${sc.name} [$st] • ${sc.distanceM.roundToInt()} م")
            }
        }
        AlertDialog.Builder(this)
            .setTitle("الاختصارات (${list.size})")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    if (routeLearning.isRecordingShortcut) finishShortcutRecordingUi() else startShortcutRecordingUi()
                    return@setItems
                }
                showMapInspector(MapFeatureHit.Shortcut(list[which - 1]))
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun isNotificationListenerEnabled(): Boolean =
        Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true

    private fun isOrderAccessibilityEnabled(): Boolean =
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)?.contains(packageName) == true

    private fun showWorkAppsIntegrationDialog() {
        val notifOk = isNotificationListenerEnabled()
        val accOk = isOrderAccessibilityEnabled()
        val items = arrayOf(
            "إذن الإشعارات: ${if (notifOk) "مفعّل" else "مطلوب تفعيله"}",
            "مساعد قراءة الشاشة (اختياري): ${if (accOk) "مفعّل" else "مقفول"}",
            "اختبار التقاط رسالة عميل (طلبات)",
            "التطبيقات المسموح بها: طلبات • إن درايف • DiDi"
        )
        AlertDialog.Builder(this)
            .setTitle("ربط تطبيقات الشغل")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { toast("افتح إعدادات الهاتف ← الإشعارات") }
                    1 -> try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) { toast("افتح إعدادات الهاتف ← إمكانية الوصول") }
                    2 -> OrderCaptureParser.parseWorkAppText("com.talabat.rider", "أنا قدام بوابة فندق هيلتون بلازا، عمارة 3 جنب الصيدلية")?.let {
                        handleCapturedWorkOrder(it); toast("تمت المحاكاة — اضغط زر الصوت للقراءة")
                    }
                    3 -> toast("يتجاهل واتساب والرسائل والبنوك تماماً")
                }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showPendingGatesDialog() {
        val gates = db.getPendingGates()
        if (gates.isEmpty()) { toast("لا توجد بوابات معلقة"); return }
        val labels = gates.mapIndexed { idx, g -> "${idx + 1}. ${g.sourceApp} • ${g.landmarkName}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("البوابات المعلقة (${gates.size})")
            .setItems(labels) { _, which ->
                val g = gates[which]
                AlertDialog.Builder(this)
                    .setTitle(g.landmarkName).setMessage(g.rawText)
                    .setPositiveButton("حفظ كبوابة") { _, _ ->
                        db.insertSavedPlace(SavedPlace(name = g.landmarkName, lat = g.lat, lon = g.lon, note = "بوابة ${g.sourceApp}"))
                        db.setPendingGateStatus(g.id, 1); refreshDbOnMap(); toast("تم الحفظ")
                    }
                    .setNeutralButton("عرض") { _, _ -> mapView.focusOn(g.lat, g.lon, 2.2f) }
                    .setNegativeButton("تجاهل") { _, _ -> db.setPendingGateStatus(g.id, 2) }
                    .show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showManageSavedPlacesDialog() {
        val places = cachedSavedPlaces
        if (places.isEmpty()) { toast("لا توجد أماكن محفوظة"); return }
        val labels = places.mapIndexed { idx, p -> "${idx + 1}. ${p.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("الأماكن المحفوظة (${places.size})")
            .setItems(labels) { _, which -> showMapInspector(MapFeatureHit.Place(places[which])) }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showManageAvoidedWaysDialog() {
        val avoided = db.getAllAvoidedWays()
        if (avoided.isEmpty()) { toast("لا توجد شوارع متجنّبة"); return }
        val sdf = SimpleDateFormat("MM/dd", Locale.US)
        val labels = avoided.mapIndexed { idx, a ->
            val streetName = mapData?.getWayName(a.wayId).orEmpty().ifBlank { a.reason.ifBlank { "شارع #${a.wayId}" } }
            val expLabel = if (a.expiresAt >= AppDatabase.PERMANENT_EXPIRES_AT - 86_400_000L) "دائم" else "حتى ${sdf.format(Date(a.expiresAt))}"
            "${idx + 1}. $streetName ($expLabel)"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("الشوارع المتجنّبة (${avoided.size})")
            .setItems(labels) { _, which ->
                db.removeAvoidedWay(avoided[which].wayId); refreshDbOnMap(); toast("تم رفع الحظر")
                activeDest?.let { startRouteTo(it, activeDestName, isReroute = true) }
            }
            .setPositiveButton("مسح الكل") { _, _ ->
                db.clearAvoidedWays(); refreshDbOnMap(); toast("تم مسح الكل")
                activeDest?.let { startRouteTo(it, activeDestName, isReroute = true) }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showManageBumpsDialog() {
        val bumps = cachedBumps
        if (bumps.isEmpty()) { toast("لا توجد مطبات أو حفر"); return }
        val labels = bumps.mapIndexed { idx, b ->
            String.format(Locale.US, "%d. %s [%s] (%.4f, %.4f)", idx + 1, b.note, if (b.confirmed) "مؤكد" else "محتمل", b.lat, b.lon)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("المطبات والحفر (${bumps.size})")
            .setItems(labels) { _, which -> showMapInspector(MapFeatureHit.Bump(bumps[which])) }
            .setNeutralButton("مسح الكل") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("تأكيد")
                    .setMessage("مسح كل المطبات والحفر (${bumps.size})؟")
                    .setPositiveButton("مسح") { _, _ -> db.clearAllBumps(); refreshDbOnMap(); notifyServiceRefreshBumps(); toast("تم المسح") }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun setPowerSaveMode(enabled: Boolean) {
        isPowerSaveScreen = enabled
        if (enabled) compassHelper.stop() else compassHelper.start()
        powerSaveOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
        mapView.visibility = if (enabled) View.INVISIBLE else View.VISIBLE
        speedoCircle.visibility = if (enabled || mapInspectorCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        updateNavigationProgress(WorkModeBus.locationState.value)
    }

    private fun flushTripStatsAsync(toastMsg: String?) {
        val p = prefs()
        val kmPerL = p.getFloat(WorkModeService.KEY_KM_PER_LITER, RouteLearningManager.DEFAULT_KM_PER_LITER)
        val fuelPrice = p.getFloat(WorkModeService.KEY_FUEL_PRICE_EGP, RouteLearningManager.DEFAULT_FUEL_PRICE_EGP)
        val mapSnapshot = mapData
        uiScope.launch {
            val saved = withContext(Dispatchers.IO) { routeLearning.flushTripAndLearn(db, mapSnapshot, kmPerL, fuelPrice) }
            if (saved) {
                cachedEdgeSpeedBucket = -1
                refreshDbOnMap()
                if (!toastMsg.isNullOrBlank()) toast(toastMsg)
            }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun ensurePermissionsAndStartWork() {
        val needed = ArrayList<String>()
        if (!hasLocationPermission()) { needed.add(Manifest.permission.ACCESS_FINE_LOCATION); needed.add(Manifest.permission.ACCESS_COARSE_LOCATION) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (needed.isNotEmpty()) { startWorkAfterPermission = true; permLauncher.launch(needed.toTypedArray()) }
        else startWorkService()
    }

    private fun startWorkService() {
        stopForegroundPassiveLocation()
        ContextCompat.startForegroundService(this, Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_START })
    }

    private fun stopWorkService() {
        startService(Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_STOP })
    }

    private fun notifyServiceRefreshBumps() {
        if (WorkModeBus.isWorkModeActive.value) startService(Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_REFRESH_BUMPS })
    }

    private fun notifyServiceRefreshPrefs() {
        if (WorkModeBus.isWorkModeActive.value) startService(Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_REFRESH_PREFS })
    }

    private fun notifyServiceUndoBump(bumpId: Long) {
        if (WorkModeBus.isWorkModeActive.value) startService(Intent(this, WorkModeService::class.java).apply {
            action = WorkModeService.ACTION_UNDO_BUMP; putExtra(WorkModeService.EXTRA_BUMP_ID, bumpId)
        })
    }

    private fun refreshDbOnMap() {
        cachedBumps = db.getAllBumps()
        cachedSavedPlaces = db.getAllSavedPlaces()
        cachedAvoidedIds = db.getActiveAvoidedWayIds()
        cachedShortcuts = db.getAllShortcuts()
        mapView.setBumps(cachedBumps)
        mapView.setSavedPlaces(cachedSavedPlaces)
        mapView.setAvoidedWayIds(cachedAvoidedIds)
        mapView.setCustomShortcuts(cachedShortcuts)
        activeRoute?.let { r ->
            val hits = HurghadaRouter.findBumpsAlongRoute(r, cachedBumps)
            activeRouteBumps = hits
            mapView.setRouteBumpIds(hits.mapTo(HashSet()) { it.bump.id })
        }
        updateStatusText(WorkModeBus.locationState.value)
    }

    private fun updateStatusText(loc: LiveLocationState) {
        if (mapData == null) return
        val isLocked = loc.hasGpsFix && !loc.isCoarseNetworkFix
        viewGpsDot.setBackgroundResource(if (isLocked) R.drawable.bg_gps_dot_green else R.drawable.bg_gps_dot_amber)
        tvMapStatus.text = when {
            !WorkModeBus.isGpsEnabled.value -> "GPS مغلق"
            !loc.hasGpsFix -> "تحديد الموقع..."
            loc.isCoarseNetworkFix -> "دقة منخفضة (±${loc.accuracyM.toInt()}م)"
            else -> "GPS دقيق"
        }
        tvBumpCountChip.text = "${cachedBumps.size} مطب"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        undoHandler.removeCallbacksAndMessages(null)
        speedDecayHandler.removeCallbacksAndMessages(null)
        uiScope.cancel()
        destroyResolverWebView()
        voiceManager.destroy()
        messageReader.shutdown()
        audio.release()
        super.onDestroy()
    }
}
