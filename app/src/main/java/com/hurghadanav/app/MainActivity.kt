package com.hurghadanav.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hurghadanav.app.data.*
import com.hurghadanav.app.map.HurghadaMapData
import com.hurghadanav.app.map.HurghadaMapView
import com.hurghadanav.app.map.HurghadaRouter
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

    private lateinit var viewGpsDot: View
    private lateinit var tvMapStatus: TextView
    private lateinit var speedoCircle: View
    private lateinit var tvSpeedValue: TextView
    private lateinit var tvBumpCountChip: TextView
    private lateinit var navBanner: View
    private lateinit var tvTurnArrow: TextView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var tvNextTurnPreview: TextView
    private lateinit var tvRouteMeta: TextView
    private lateinit var tvBumpAlert: TextView
    private lateinit var tvVoiceBanner: TextView
    private lateinit var undoBumpBar: View
    private lateinit var tvUndoText: TextView
    private lateinit var btnWorkMode: Button
    private lateinit var btnHeadingMode: Button

    private lateinit var powerSaveOverlay: View
    private lateinit var tvPsBumpAlert: TextView
    private lateinit var tvPsArrow: TextView
    private lateinit var tvPsInstruction: TextView
    private lateinit var tvPsMeta: TextView

    private var mapData: HurghadaMapData? = null
    private var activeRoute: NavRoute? = null
    private var activeRouteBumps: List<RouteBumpHit> = emptyList()
    private var routeProgressSegIdx: Int = 0
    private var currentManeuverIdx: Int = 0
    private var activeDest: LatLon? = null
    private var activeDestName: String = ""
    private var lastAnnouncedManeuverIdx = -1
    private var lastRerouteMs = 0L
    private var isPowerSaveScreen = false

    // In-memory DB caches (eliminates SQLite queries on every GPS tick!)
    private var cachedBumps: List<SpeedBump> = emptyList()
    private var cachedSavedPlaces: List<SavedPlace> = emptyList()
    private var cachedAvoidedIds: Set<Long> = emptySet()

    private var lastLoggedBumpId: Long = -1L
    private var lastManualTapMs: Long = 0L
    private val undoHandler = Handler(Looper.getMainLooper())
    private val hideUndoRunnable = Runnable {
        undoBumpBar.visibility = View.GONE
        lastLoggedBumpId = -1L
    }

    private var searchJob: Job? = null
    private lateinit var btnVoiceToggle: ImageButton
    private lateinit var voiceManager: VoiceCommandManager
    private var activeSearchDialog: AlertDialog? = null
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
                    toast("تم حفظ النسخة الاحتياطية بنجاح ✓")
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
                    toast("تم استرجاع ${res.addedBumps} مطب، ${res.addedPlaces} مكان، ${res.addedAvoided} تجنّب ✓")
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
            toast("اسمح بصلاحية الموقع (GPS) عشان الخريطة تجيب مكانك صح")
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
            toast("صلاحية الميكروفون مطلوبة للأوامر والبحث الصوتي")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        db = AppDatabase.getInstance(this)
        audio = AlertAudioManager(this)
        bindViews()
        applyWindowInsets()
        setupListeners()
        observeServiceBus()

        fgLocationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // Decoupled compass: only redraws map orientation/arrow without spamming WorkModeBus or SQLite!
        compassHelper = CompassHelper(this) { headingDeg ->
            if (!isPowerSaveScreen) {
                mapView.updateCompassHeading(headingDeg)
            }
        }

        voiceManager = VoiceCommandManager(
            context = this,
            onListeningStateChanged = { active, bannerText ->
                btnVoiceToggle.setBackgroundResource(
                    if (active) R.drawable.bg_fab_mic_on else R.drawable.bg_fab_mic_off
                )
                if (active && !bannerText.isNullOrBlank()) {
                    tvVoiceBanner.text = bannerText
                    tvVoiceBanner.visibility = View.VISIBLE
                } else {
                    tvVoiceBanner.visibility = View.GONE
                }
            },
            onBumpCommand = { triggerQuickBumpLog() },
            onSearchCommand = { query ->
                if (query.isNullOrBlank()) {
                    showOfflineSearchDialog(autoStartVoice = true)
                } else {
                    showOfflineSearchDialog(initialQuery = query, autoRouteIfStrongMatch = true)
                }
            },
            onCloseSearchCommand = { activeSearchDialog?.dismiss() },
            onCancelRouteCommand = {
                if (activeRoute != null) {
                    clearRoute()
                    toast("تم إلغاء الطريق بالصوت ✓")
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
                    showOfflineSearchDialog(initialQuery = spoken, autoRouteIfStrongMatch = true)
                }
            },
            onStatusMessage = { msg ->
                activeSearchStatusTv?.text = msg
                toast(msg)
            }
        )
        pendingIntentToHandle = intent
        loadOfflineHurghadaMap()
        if (!hasLocationPermission()) {
            startWorkAfterPermission = false
            permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun applyWindowInsets() {
        val density = resources.displayMetrics.density
        val topContainer = findViewById<View>(R.id.topOverlayContainer)
        val bottomDock = findViewById<View>(R.id.bottomDock)
        val speedo = findViewById<View>(R.id.speedoCircle)
        val undoBar = findViewById<View>(R.id.undoBumpBar)
        val root = findViewById<View>(R.id.rootContainer)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val topPad = bars.top + (10 * density).toInt()
            val bottomPad = bars.bottom + (12 * density).toInt()

            topContainer.setPadding(
                (12 * density).toInt(),
                topPad,
                (12 * density).toInt(),
                0
            )
            bottomDock.setPadding(
                (12 * density).toInt(),
                0,
                (12 * density).toInt(),
                bottomPad
            )
            powerSaveOverlay.setPadding(
                (20 * density).toInt(),
                bars.top + (20 * density).toInt(),
                (20 * density).toInt(),
                bars.bottom + (20 * density).toInt()
            )
            (speedo.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom + (144 * density).toInt()
                speedo.layoutParams = lp
            }
            (undoBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom + (150 * density).toInt()
                undoBar.layoutParams = lp
            }
            mapView.setSafeInsets(
                topPx = bars.top + 110 * density,
                bottomPx = bars.bottom + 185 * density
            )
            insets
        }
    }

    override fun onResume() {
        super.onResume()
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

    private fun handleForegroundGpsToggle() {
        val gpsOn = try { fgLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        val netOn = try { fgLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        val anyOn = gpsOn || netOn
        WorkModeBus.isGpsEnabled.value = anyOn
        fgStabilizer.reset()
        WorkModeBus.locationState.value = WorkModeBus.locationState.value.copy(
            hasGpsFix = false,
            speedKmh = 0f
        )
        updateStatusText(WorkModeBus.locationState.value)
        if (anyOn) {
            startForegroundPassiveLocation(acceptCached = false)
            toast("جاري تحديث موقعك الجديد...")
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
                toast("فعّل الـ GPS (الموقع) من شريط التليفون عشان نجيب مكانك")
                return
            }
            fgLocationManager.removeUpdates(fgLocationListener)
            if (gpsOn) fgLocationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 2f, fgLocationListener)
            if (netOn) fgLocationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3500L, 5f, fgLocationListener)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    fgLocationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1500L, 2f, fgLocationListener)
                } catch (_: Exception) { }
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
        if (mapData != null) {
            handleIncomingLocationIntent(intent)
        } else {
            pendingIntentToHandle = intent
        }
    }

    private fun bindViews() {
        mapView = findViewById(R.id.mapView)
        viewGpsDot = findViewById(R.id.viewGpsDot)
        tvMapStatus = findViewById(R.id.tvMapStatus)
        speedoCircle = findViewById(R.id.speedoCircle)
        tvSpeedValue = findViewById(R.id.tvSpeedValue)
        tvBumpCountChip = findViewById(R.id.tvBumpCountChip)
        navBanner = findViewById(R.id.navBanner)
        tvTurnArrow = findViewById(R.id.tvTurnArrow)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        tvNextTurnPreview = findViewById(R.id.tvNextTurnPreview)
        tvRouteMeta = findViewById(R.id.tvRouteMeta)
        tvBumpAlert = findViewById(R.id.tvBumpAlert)
        tvVoiceBanner = findViewById(R.id.tvVoiceBanner)
        undoBumpBar = findViewById(R.id.undoBumpBar)
        tvUndoText = findViewById(R.id.tvUndoText)
        btnWorkMode = findViewById(R.id.btnWorkMode)
        btnHeadingMode = findViewById(R.id.btnHeadingMode)
        btnVoiceToggle = findViewById(R.id.btnVoiceToggle)

        powerSaveOverlay = findViewById(R.id.powerSaveOverlay)
        tvPsBumpAlert = findViewById(R.id.tvPsBumpAlert)
        tvPsArrow = findViewById(R.id.tvPsArrow)
        tvPsInstruction = findViewById(R.id.tvPsInstruction)
        tvPsMeta = findViewById(R.id.tvPsMeta)
    }

    private fun setupListeners() {
        findViewById<View>(R.id.btnZoomIn).setOnClickListener { mapView.zoomIn() }
        findViewById<View>(R.id.btnZoomOut).setOnClickListener { mapView.zoomOut() }
        findViewById<View>(R.id.btnRecenter).setOnClickListener {
            if (!hasLocationPermission()) {
                startWorkAfterPermission = false
                permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                return@setOnClickListener
            }
            mapView.followUser = true
            if (!WorkModeBus.locationState.value.hasGpsFix) {
                startForegroundPassiveLocation()
                toast("جاري تحديد موقعك الحالي...")
            }
        }
        btnHeadingMode.setOnClickListener {
            mapView.headingUp = !mapView.headingUp
            btnHeadingMode.text = if (mapView.headingUp) "▲" else "N"
            btnHeadingMode.setTextColor(
                ContextCompat.getColor(this, if (mapView.headingUp) R.color.accent_cyan else R.color.text_secondary)
            )
            toast(if (mapView.headingUp) "الخريطة بتلف مع اتجاهك" else "الشمال لفوق ثابت")
        }

        btnWorkMode.setOnClickListener {
            if (WorkModeBus.isWorkModeActive.value) stopWorkService() else ensurePermissionsAndStartWork()
        }

        tvBumpCountChip.setOnClickListener { showManageBumpsDialog() }

        navBanner.setOnClickListener {
            activeRoute?.let {
                mapView.fitRouteBounds(it)
                toast("معاينة المسار بالكامل")
            }
        }

        findViewById<View>(R.id.btnAddBump).setOnClickListener { triggerQuickBumpLog() }
        findViewById<View>(R.id.btnPsAddBump).setOnClickListener { triggerQuickBumpLog() }

        findViewById<View>(R.id.btnUndoBump).setOnClickListener {
            val idToUndo = lastLoggedBumpId
            if (idToUndo > 0L) {
                undoHandler.removeCallbacks(hideUndoRunnable)
                undoBumpBar.visibility = View.GONE
                lastLoggedBumpId = -1L
                db.deleteBump(idToUndo)
                refreshDbOnMap()
                notifyServiceUndoBump(idToUndo)
                toast("تم التراجع وحذف المطب")
            }
        }

        findViewById<View>(R.id.btnCancelRoute).setOnClickListener { clearRoute() }
        findViewById<View>(R.id.btnSaveDest).setOnClickListener {
            val dest = activeDest ?: return@setOnClickListener
            promptSavePlace(dest, prefillName = activeDestName)
        }
        btnVoiceToggle.setOnClickListener { toggleHandsFreeVoice() }
        findViewById<View>(R.id.btnSearch).setOnClickListener { showOfflineSearchDialog() }
        findViewById<View>(R.id.btnPowerSave).setOnClickListener { setPowerSaveMode(true) }
        findViewById<View>(R.id.btnExitPowerSave).setOnClickListener { setPowerSaveMode(false) }
        findViewById<View>(R.id.btnAvoidRoad).setOnClickListener { avoidCurrentStreet() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { showSettingsMenu() }

        val btnRecenterView = findViewById<View>(R.id.btnRecenter)
        mapView.onFollowChanged = { following ->
            btnRecenterView.alpha = if (following) 1.0f else 0.65f
        }
        mapView.onMapLongPress = { ll -> showLongPressOptions(ll) }
    }

    private fun loadOfflineHurghadaMap() {
        uiScope.launch {
            tvMapStatus.text = "جاري تحميل خريطة الغردقة الأوفلاين..."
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
                tvMapStatus.text = "خطأ في تحميل ملف الخريطة: ${e.message}"
            }
        }
    }

    private fun observeServiceBus() {
        uiScope.launch {
            WorkModeBus.isWorkModeActive.collectLatest { active ->
                if (active) {
                    btnWorkMode.text = "■  إنهاء الشغل"
                    btnWorkMode.setBackgroundResource(R.drawable.bg_work_stop)
                    btnWorkMode.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_red))
                } else {
                    btnWorkMode.text = "▶  ابدأ الشغل"
                    btnWorkMode.setBackgroundResource(R.drawable.bg_work_start)
                    btnWorkMode.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_green))
                }
            }
        }

        uiScope.launch {
            WorkModeBus.locationState.collectLatest { loc ->
                if (!isPowerSaveScreen) {
                    mapView.updateUserLocation(loc)
                }
                val spd = loc.speedKmh.roundToInt().coerceAtLeast(0)
                tvSpeedValue.text = spd.toString()
                updateSpeedoRing(spd, WorkModeBus.activeBumpWarningMeters.value)
                speedDecayHandler.removeCallbacks(speedZeroRunnable)
                if (spd > 0) {
                    speedDecayHandler.postDelayed(speedZeroRunnable, 6000L)
                }
                updateStatusText(loc)
                updateNavigationProgress(loc)
            }
        }

        uiScope.launch {
            WorkModeBus.activeBumpWarningMeters.collectLatest { meters ->
                val curSpd = WorkModeBus.locationState.value.speedKmh.roundToInt()
                updateSpeedoRing(curSpd, meters)
                if (meters != null) {
                    val msg = "⚠️ مطب قدامك — $meters متر"
                    tvBumpAlert.text = msg
                    tvBumpAlert.visibility = View.VISIBLE
                    tvPsBumpAlert.text = msg
                    tvPsBumpAlert.visibility = View.VISIBLE
                } else {
                    tvBumpAlert.visibility = View.GONE
                    tvPsBumpAlert.visibility = View.INVISIBLE
                }
            }
        }

        uiScope.launch {
            WorkModeBus.bumpLoggedEvent.collectLatest { bump ->
                refreshDbOnMap()
                showUndoBumpBar(bump.id, "تم تسجيل مطب ✓ (${cachedBumps.size})")
            }
        }
    }

    private fun updateSpeedoRing(speedKmh: Int, bumpMeters: Int?) {
        val bg = when {
            bumpMeters != null && (speedKmh >= 50 || bumpMeters <= 30) -> R.drawable.bg_speedo_circle_danger
            bumpMeters != null -> R.drawable.bg_speedo_circle_warn
            else -> R.drawable.bg_speedo_circle
        }
        speedoCircle.setBackgroundResource(bg)
    }

    private fun showUndoBumpBar(bumpId: Long, label: String) {
        lastLoggedBumpId = bumpId
        tvUndoText.text = label
        undoBumpBar.visibility = View.VISIBLE
        undoHandler.removeCallbacks(hideUndoRunnable)
        undoHandler.postDelayed(hideUndoRunnable, 5500L)
    }

    private fun isSoundEnabled(): Boolean =
        getSharedPreferences(WorkModeService.PREFS_NAME, MODE_PRIVATE).getBoolean(WorkModeService.KEY_SOUND_ENABLED, true)

    private fun isVibrateEnabled(): Boolean =
        getSharedPreferences(WorkModeService.PREFS_NAME, MODE_PRIVATE).getBoolean(WorkModeService.KEY_VIBRATE_ENABLED, true)

    private fun triggerQuickBumpLog() {
        val now = System.currentTimeMillis()
        if (now - lastManualTapMs < 1500L) return
        lastManualTapMs = now

        if (WorkModeBus.isWorkModeActive.value) {
            val intent = Intent(this, WorkModeService::class.java).apply {
                action = WorkModeService.ACTION_LOG_BUMP
            }
            startService(intent)
        } else {
            val st = WorkModeBus.locationState.value
            val pos = if (st.hasGpsFix && st.speedKmh >= 6f) {
                val backM = ((st.speedKmh / 3.6) * 1.8).coerceIn(10.0, 24.0)
                GeoMath.offsetPoint(st.lat, st.lon, (st.bearing + 180f) % 360f, backM)
            } else {
                LatLon(mapView.centerLat, mapView.centerLon)
            }
            val bBearing = if (st.hasGpsFix && st.speedKmh >= 5f) st.bearing else -1f
            val id = db.insertBump(SpeedBump(lat = pos.lat, lon = pos.lon, bearing = bBearing, note = "مطب يدوي"))
            audio.play(AlertAudioManager.AlertKind.LOGGED, vibrate = isVibrateEnabled(), soundEnabled = isSoundEnabled())
            refreshDbOnMap()
            showUndoBumpBar(id, "تم تسجيل مطب ✓ (${cachedBumps.size})")
        }
    }

    private fun startRouteTo(dest: LatLon, label: String) {
        val data = mapData ?: run {
            toast("استنى لحظة، الخريطة لسه بتحمل")
            return
        }
        activeDest = dest
        activeDestName = label
        lastAnnouncedManeuverIdx = -1

        val loc = WorkModeBus.locationState.value
        val startLat = if (loc.hasGpsFix) loc.lat else mapView.centerLat
        val startLon = if (loc.hasGpsFix) loc.lon else mapView.centerLon

        uiScope.launch {
            val avoidedSnapshot = cachedAvoidedIds
            val route = withContext(Dispatchers.Default) {
                HurghadaRouter.computeRoute(
                    map = data,
                    startLat = startLat,
                    startLon = startLon,
                    endLat = dest.lat,
                    endLon = dest.lon,
                    destinationName = label,
                    avoidedWayIds = avoidedSnapshot,
                    startBearing = if (loc.hasGpsFix) loc.bearing else -1f,
                    hasReliableHeading = loc.hasGpsFix && loc.speedKmh >= 5f
                )
            }
            if (route == null) {
                toast("ملقتش طريق متوصل للنقطة دي جوه حدود الغردقة")
                return@launch
            }
            val bumpsSnapshot = cachedBumps
            val routeBumps = withContext(Dispatchers.Default) {
                HurghadaRouter.findBumpsAlongRoute(route, bumpsSnapshot)
            }
            activeRoute = route
            activeRouteBumps = routeBumps
            routeProgressSegIdx = 0
            currentManeuverIdx = 0
            mapView.setRouteBumpIds(routeBumps.mapTo(HashSet()) { it.bump.id })
            mapView.setRoute(route, dest)
            navBanner.visibility = View.VISIBLE
            updateNavigationProgress(loc)
            if (!WorkModeBus.isWorkModeActive.value && hasLocationPermission()) {
                startWorkService()
            }
        }
    }

    private fun updateNavigationProgress(loc: LiveLocationState) {
        val route = activeRoute
        val cum = route?.pointCumDist
        if (route == null || route.points.size < 2 || cum == null || cum.size != route.points.size) {
            if (isPowerSaveScreen) {
                tvPsArrow.text = "●"
                tvPsInstruction.text = "وضع توفير البطارية"
                tvPsMeta.text = "${loc.speedKmh.toInt()} كم/س • ${cachedBumps.size} مطب"
            }
            return
        }

        val segCount = route.points.size - 1
        var bestSegIdx = routeProgressSegIdx.coerceIn(0, segCount - 1)
        var bestScore = Float.MAX_VALUE
        var bestRawDist = Float.MAX_VALUE
        var bestProj = GeoMath.projectOntoSegment(
            loc.lat, loc.lon,
            route.points[bestSegIdx].lat, route.points[bestSegIdx].lon,
            route.points[bestSegIdx + 1].lat, route.points[bestSegIdx + 1].lon
        )

        val searchFrom = (routeProgressSegIdx - 2).coerceAtLeast(0)
        val searchTo = (routeProgressSegIdx + 18).coerceAtMost(segCount - 1)

        fun scanRange(from: Int, to: Int) {
            for (i in from..to) {
                val a = route.points[i]
                val b = route.points[i + 1]
                val proj = GeoMath.projectOntoSegment(loc.lat, loc.lon, a.lat, a.lon, b.lat, b.lon)
                var score = proj.distM
                if (i < routeProgressSegIdx) score += 18f
                if (loc.hasGpsFix && loc.speedKmh >= 5f) {
                    val segBearing = GeoMath.bearingDegrees(a.lat, a.lon, b.lat, b.lon)
                    val diff = kotlin.math.abs(GeoMath.angleDelta(loc.bearing, segBearing))
                    if (diff > 105f) score += 28f
                }
                if (score < bestScore) {
                    bestScore = score
                    bestRawDist = proj.distM
                    bestSegIdx = i
                    bestProj = proj
                }
            }
        }

        scanRange(searchFrom, searchTo)
        if (bestRawDist > 30f) {
            scanRange(0, segCount - 1)
        }

        val now = System.currentTimeMillis()
        if (loc.hasGpsFix && bestRawDist > 38f && (now - lastRerouteMs) > 3500L) {
            lastRerouteMs = now
            activeDest?.let { startRouteTo(it, activeDestName) }
            return
        }

        if (bestSegIdx >= routeProgressSegIdx || bestRawDist < 16f) {
            routeProgressSegIdx = bestSegIdx
        }
        mapView.updateRouteProgressTrim(bestSegIdx, LatLon(bestProj.projLat, bestProj.projLon))

        val segLen = cum[bestSegIdx + 1] - cum[bestSegIdx]
        val totalPolyDistM = cum.last().coerceAtLeast(1f)
        val traveledM = (cum[bestSegIdx] + (bestProj.t * segLen).toFloat()).coerceIn(0f, totalPolyDistM)
        val remainingM = (totalPolyDistM - traveledM).coerceAtLeast(0f)

        while (currentManeuverIdx < route.maneuvers.lastIndex) {
            val m = route.maneuvers[currentManeuverIdx]
            val distToM = m.distanceFromStartM - traveledM
            val directDistToTurnPt = GeoMath.fastDistanceMeters(loc.lat, loc.lon, m.lat, m.lon)
            val passedByProgress = distToM <= 4f
            val passedByProximity = distToM <= 14f && directDistToTurnPt > 16f && loc.speedKmh >= 6f
            if (passedByProgress || passedByProximity) {
                currentManeuverIdx++
            } else {
                break
            }
        }

        val nextIdx = currentManeuverIdx.coerceIn(0, route.maneuvers.lastIndex)
        val nextM = route.maneuvers[nextIdx]
        val distToTurn = (nextM.distanceFromStartM - traveledM).coerceAtLeast(0f).roundToInt()

        val distLabel = formatDistAr(distToTurn)
        val remLabel = formatDistAr(remainingM.roundToInt())
        val (arrow, text) = formatManeuver(nextM, distToTurn, distLabel, remLabel, remainingM, route.destinationName)

        val streetSuffix = if (nextM.streetName.isNotBlank() && nextM.turnType != TurnType.ARRIVED) " • ${nextM.streetName}" else ""
        val etaMin = (remainingM / 533f).roundToInt().coerceAtLeast(1)
        val remainingBumpsOnRoute = activeRouteBumps.count { it.distanceFromStartM >= traveledM - 5f }
        val bumpsChip = if (remainingBumpsOnRoute > 0) " • $remainingBumpsOnRoute مطب" else ""

        tvTurnArrow.text = arrow
        tvTurnInstruction.text = "$text$streetSuffix"
        tvRouteMeta.text = "باقي $remLabel • حوالي $etaMin د$bumpsChip • ${route.destinationName}"

        // Preview the maneuver right after this one when close to the current turn
        val afterIdx = nextIdx + 1
        if (afterIdx < route.maneuvers.size && distToTurn <= 220 && route.maneuvers[afterIdx].turnType != TurnType.ARRIVED) {
            val afterM = route.maneuvers[afterIdx]
            val gapM = (afterM.distanceFromStartM - nextM.distanceFromStartM).coerceAtLeast(0f).roundToInt()
            val (afterArrow, afterShort) = formatShortManeuver(afterM)
            tvNextTurnPreview.text = "وبعدها: $afterArrow $afterShort (بعد ${formatDistAr(gapM)})"
            tvNextTurnPreview.visibility = View.VISIBLE
        } else {
            tvNextTurnPreview.visibility = View.GONE
        }

        WorkModeBus.activeRouteSummary.value = "$arrow $text • باقي $remLabel ($etaMin د)"

        if (isPowerSaveScreen) {
            tvPsArrow.text = arrow
            tvPsInstruction.text = "$text$streetSuffix"
            tvPsMeta.text = "باقي $remLabel ($etaMin د)$bumpsChip • ${loc.speedKmh.toInt()} كم/س"
        }

        if (loc.hasGpsFix && nextIdx != lastAnnouncedManeuverIdx) {
            if (nextM.turnType == TurnType.ARRIVED && remainingM < 28f) {
                lastAnnouncedManeuverIdx = nextIdx
                audio.play(AlertAudioManager.AlertKind.ARRIVED, vibrate = isVibrateEnabled(), soundEnabled = isSoundEnabled())
            } else if (distToTurn in 12..55) {
                when (nextM.turnType) {
                    TurnType.RIGHT, TurnType.SLIGHT_RIGHT, TurnType.ROUNDABOUT_RIGHT -> {
                        lastAnnouncedManeuverIdx = nextIdx
                        audio.play(AlertAudioManager.AlertKind.RIGHT, vibrate = isVibrateEnabled(), soundEnabled = isSoundEnabled())
                    }
                    TurnType.LEFT, TurnType.SLIGHT_LEFT, TurnType.UTURN,
                    TurnType.ROUNDABOUT_LEFT, TurnType.ROUNDABOUT_UTURN -> {
                        lastAnnouncedManeuverIdx = nextIdx
                        audio.play(AlertAudioManager.AlertKind.LEFT, vibrate = isVibrateEnabled(), soundEnabled = isSoundEnabled())
                    }
                    else -> {}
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

    private fun formatManeuver(
        m: RouteManeuver,
        distToTurn: Int,
        distLabel: String,
        remLabel: String,
        remainingM: Float,
        destName: String
    ): Pair<String, String> {
        val exitLabel = if (m.exitNumber > 0) " (المخرج ${m.exitNumber})" else ""
        return when (m.turnType) {
            TurnType.RIGHT -> "↱" to if (distToTurn <= 18) "لف يمين دلوقتي" else "لف يمين بعد $distLabel"
            TurnType.SLIGHT_RIGHT -> "↗" to if (distToTurn <= 18) "اميل يمين دلوقتي" else "اميل يمين بعد $distLabel"
            TurnType.LEFT -> "↰" to if (distToTurn <= 18) "لف شمال دلوقتي" else "لف شمال بعد $distLabel"
            TurnType.SLIGHT_LEFT -> "↖" to if (distToTurn <= 18) "اميل شمال دلوقتي" else "اميل شمال بعد $distLabel"
            TurnType.UTURN -> "↺" to if (distToTurn <= 20) "اعمل يوتيرن دلوقتي" else "يوتيرن وارجع بعد $distLabel"
            TurnType.ROUNDABOUT_UTURN -> "↺" to "لف الصينية وارجع بعد $distLabel"
            TurnType.ROUNDABOUT_RIGHT -> "↱" to "الصينية ← يمين$exitLabel بعد $distLabel"
            TurnType.ROUNDABOUT_LEFT -> "↰" to "الصينية ← شمال$exitLabel بعد $distLabel"
            TurnType.ROUNDABOUT_STRAIGHT -> "↑" to "عدّي الصينية طوالي$exitLabel بعد $distLabel"
            TurnType.STRAIGHT -> "↑" to "كمل طوالي $distLabel"
            TurnType.ARRIVED -> "★" to if (remainingM < 30f) "وصلت: $destName" else "كمل طوالي • الوصول بعد $remLabel"
        }
    }

    private fun formatShortManeuver(m: RouteManeuver): Pair<String, String> = when (m.turnType) {
        TurnType.RIGHT -> "↱" to "يمين"
        TurnType.SLIGHT_RIGHT -> "↗" to "اميل يمين"
        TurnType.LEFT -> "↰" to "شمال"
        TurnType.SLIGHT_LEFT -> "↖" to "اميل شمال"
        TurnType.UTURN -> "↺" to "يوتيرن"
        TurnType.ROUNDABOUT_UTURN -> "↺" to "لف الصينية"
        TurnType.ROUNDABOUT_RIGHT -> "↱" to "الصينية يمين"
        TurnType.ROUNDABOUT_LEFT -> "↰" to "الصينية شمال"
        TurnType.ROUNDABOUT_STRAIGHT -> "↑" to "الصينية طوالي"
        TurnType.STRAIGHT -> "↑" to "طوالي"
        TurnType.ARRIVED -> "★" to "الوصول"
    }

    private fun clearRoute() {
        activeRoute = null
        activeRouteBumps = emptyList()
        activeDest = null
        WorkModeBus.activeRouteSummary.value = null
        navBanner.visibility = View.GONE
        tvNextTurnPreview.visibility = View.GONE
        mapView.setRouteBumpIds(emptySet())
        mapView.setRoute(null, null)
    }

    private fun handleIncomingLocationIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_MAIN) return
        val hasSharedPayload = intent.action == Intent.ACTION_SEND || intent.data != null
        if (!hasSharedPayload) return

        toast("جاري استخراج الموقع الدقيق من الرابط...")
        uiScope.launch {
            val parsed = withContext(Dispatchers.IO) { LocationIntentParser.parseIntent(intent) }
            when (parsed) {
                is ParsedLocationIntent.Coordinates -> {
                    toast("تم تحديد اللوكيشن بدقة: ${parsed.label} ✓")
                    startRouteTo(parsed.latLon, parsed.label)
                }
                is ParsedLocationIntent.NeedsWebView -> {
                    resolveGoogleLinkViaWebView(parsed.url, parsed.hintLabel, parsed.fallbackCameraCoords)
                }
                is ParsedLocationIntent.NeedsManualPick -> {
                    toast(parsed.message)
                    showOfflineSearchDialog(initialQuery = parsed.query, autoRouteIfStrongMatch = false)
                }
                is ParsedLocationIntent.SearchText -> {
                    parsed.networkHint?.let { toast(it) }
                    if (parsed.query.isNotBlank()) {
                        showOfflineSearchDialog(initialQuery = parsed.query, autoRouteIfStrongMatch = false)
                    }
                }
                null -> toast("ملقتش إحداثيات في الرابط ده — اتأكد إن النت مفتوح أو انسخ الإحداثيات")
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveGoogleLinkViaWebView(url: String, hintLabel: String?, initialCameraFallback: LatLon? = null) {
        destroyResolverWebView()
        var finished = false
        var bestCameraFallback: LatLon? = initialCameraFallback
        var latestUrl: String = url
        val queriedFtids = HashSet<String>()

        try {
            val cm = android.webkit.CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setCookie(
                "https://www.google.com",
                "CONSENT=YES+cb.20240101-00-p0.en+FX+999; Domain=.google.com; Path=/"
            )
            cm.setCookie(
                "https://www.google.com",
                "SOCS=CAESHAgBEhJnd3NfMjAyNDAxMDEtMF9SQzIaAmVuIAEaBgiA_LyaBg; Domain=.google.com; Path=/"
            )
        } catch (_: Exception) { }

        val wv = WebView(this)
        activeResolverWebView = wv

        fun complete(coords: LatLon?, label: String?, isExact: Boolean = true) {
            if (finished) return
            finished = true
            destroyResolverWebView()
            if (coords != null) {
                val finalLabel = LocationIntentParser.shortenAddressLabel(label) ?: hintLabel ?: "الموقع المستلم"
                toast(if (isExact) "تم تحديد اللوكيشن بدقة: $finalLabel ✓" else "تم تحديد أقرب نقطة للمكان: $finalLabel")
                startRouteTo(coords, finalLabel)
            } else if (!hintLabel.isNullOrBlank()) {
                // NEVER silently geocode a chain name (like "Vodafone") to a random wrong branch!
                toast("تعذر استخراج الإحداثيات الدقيقة من الرابط — اختار الفرع الصح يدوياً")
                showOfflineSearchDialog(initialQuery = hintLabel, autoRouteIfStrongMatch = false)
            } else {
                toast("تعذر فك رابط جوجل بدقة — اتأكد من النت أو انسخ الإحداثيات")
            }
        }

        fun tryResolvePlaceId(text: String?) {
            if (finished || text.isNullOrBlank()) return
            val ftid = LocationIntentParser.extractFtid(text)
            val cid = LocationIntentParser.extractCidDecimal(text)
            val key = "${ftid.orEmpty()}|${cid.orEmpty()}"
            if ((ftid == null && cid == null) || !queriedFtids.add(key)) return
            uiScope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    LocationIntentParser.resolvePlaceIdOnline(ftid, cid)
                }
                if (!finished && resolved != null) {
                    complete(resolved, hintLabel, isExact = true)
                }
            }
        }

        fun inspectUrl(u: String?) {
            if (finished || u.isNullOrBlank()) return
            latestUrl = u
            if (bestCameraFallback == null) {
                bestCameraFallback = LocationIntentParser.extractTightPlaceCameraCoords(u)
            }
            // ONLY complete early on an authoritative EXACT pin (!8m2!3d!4d, !3d!4d, q=/query=/ll=/geo: coords)
            // NEVER lock onto @camera viewport coordinates!
            LocationIntentParser.extractExactPinFromUrl(u)?.let {
                complete(it, hintLabel, isExact = true)
                return
            }
            tryResolvePlaceId(u)
        }

        val domProbeJs = """
            (function() {
                var out = {
                    href: window.location.href || "",
                    ogImage: "",
                    canonical: "",
                    pin: "",
                    ftid: ""
                };
                try {
                    var og = document.querySelector('meta[property="og:image"]');
                    if (og) out.ogImage = og.content || "";
                    var can = document.querySelector('link[rel="canonical"]');
                    if (can) out.canonical = can.href || "";
                    var html = document.documentElement ? document.documentElement.innerHTML : "";
                    var m8 = html.match(/(?:!|%21|\\u0021)8m2(?:!|%21|\\u0021)3d(2\d\.\d{4,})(?:!|%21|\\u0021)4d(3\d\.\d{4,})/i);
                    if (m8) {
                        out.pin = "!8m2!3d" + m8[1] + "!4d" + m8[2];
                    } else {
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
                    val href = obj.optString("href")
                    val ogImage = obj.optString("ogImage")
                    val canonical = obj.optString("canonical")
                    val pin = obj.optString("pin")
                    val ftid = obj.optString("ftid")

                    if (pin.isNotEmpty()) {
                        LocationIntentParser.extractExactPinFromUrl(pin)?.let {
                            complete(it, hintLabel, isExact = true)
                            return@evaluateJavascript
                        }
                    }
                    if (href.isNotEmpty()) inspectUrl(href)
                    if (!finished && canonical.isNotEmpty()) inspectUrl(canonical)
                    if (!finished && ogImage.isNotEmpty()) {
                        LocationIntentParser.extractExactPinFromAnyUrlOrHtml(ogImage, latestUrl)?.let {
                            complete(it, hintLabel, isExact = true)
                            return@evaluateJavascript
                        }
                    }
                    if (!finished && ftid.isNotEmpty()) {
                        tryResolvePlaceId("ftid=$ftid")
                    }
                } catch (_: Exception) { }
            }
        }

        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.loadsImagesAutomatically = false
        wv.settings.userAgentString =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                inspectUrl(target)
                return target.startsWith("intent:") || target.startsWith("geo:") || target.startsWith("market:")
            }

            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                inspectUrl(pageUrl)
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                inspectUrl(pageUrl)
                inspectDom(view)
            }
        }

        val pollRunnable = object : Runnable {
            override fun run() {
                if (finished) return
                inspectUrl(wv.url)
                inspectDom(wv)
                if (!finished) resolverHandler.postDelayed(this, 450L)
            }
        }
        resolverHandler.postDelayed(pollRunnable, 450L)
        resolverHandler.postDelayed({
            // Last resort ONLY if it was a /maps/place/ URL tightly zoomed at building level (>= 17.5z)
            val fallback = bestCameraFallback ?: LocationIntentParser.extractTightPlaceCameraCoords(latestUrl)
            if (fallback != null) {
                complete(fallback, hintLabel, isExact = false)
            } else {
                complete(null, hintLabel, isExact = false)
            }
        }, 11_000L)
        wv.loadUrl(url)
    }

    private fun destroyResolverWebView() {
        resolverHandler.removeCallbacksAndMessages(null)
        try {
            activeResolverWebView?.stopLoading()
            activeResolverWebView?.destroy()
        } catch (_: Exception) { }
        activeResolverWebView = null
    }

    private fun showLongPressOptions(ll: LatLon) {
        val options = arrayOf(
            "🧭 أقصر طريق لهنا (توجيه)",
            "⚠️ إضافة مطب هنا",
            "⭐ حفظ المكان ده بالاسم",
            "🚫 تجنّب الشارع ده (7 أيام)"
        )
        mapView.setAutoFollowPaused(true)
        AlertDialog.Builder(this)
            .setTitle("نقطة على الخريطة")
            .setOnDismissListener { mapView.setAutoFollowPaused(false) }
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startRouteTo(ll, "نقطة مختارة")
                    1 -> {
                        val id = db.insertBump(SpeedBump(lat = ll.lat, lon = ll.lon, note = "مطب على الخريطة"))
                        refreshDbOnMap()
                        notifyServiceRefreshBumps()
                        showUndoBumpBar(id, "تم إضافة المطب ✓")
                    }
                    2 -> promptSavePlace(ll)
                    3 -> {
                        val hit = mapData?.findNearestWayInfo(ll.lat, ll.lon)
                        if (hit != null && hit.wayId > 0) {
                            val label = hit.name.ifBlank { "الشارع ده" }
                            db.addAvoidedWay(hit.wayId, "تجنب: $label", 7)
                            refreshDbOnMap()
                            toast("تم تجنّب «$label» لمدة 7 أيام ✓")
                            activeDest?.let { startRouteTo(it, activeDestName) }
                        } else {
                            toast("مفيش شارع قريب للتجنّب")
                        }
                    }
                }
            }
            .show()
    }

    private fun promptSavePlace(ll: LatLon, prefillName: String = "", existingId: Long = -1L) {
        val input = EditText(this).apply {
            hint = "مثال: بوابة فندق هيلتون"
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            if (prefillName.isNotBlank() && prefillName != "الموقع المستلم" && prefillName != "نقطة مختارة") {
                setText(prefillName)
                setSelection(prefillName.length)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(if (existingId > 0) "تعديل اسم المكان" else "حفظ المكان")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    if (existingId > 0) {
                        db.updateSavedPlace(existingId, name)
                    } else {
                        db.insertSavedPlace(SavedPlace(name = name, lat = ll.lat, lon = ll.lon))
                    }
                    refreshDbOnMap()
                    toast("تم حفظ $name ✓")
                }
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
            targetLat = route.points[aheadIdx].lat
            targetLon = route.points[aheadIdx].lon
        }

        val hit = data.findNearestWayInfo(targetLat, targetLon)
        if (hit != null && hit.wayId > 0) {
            val label = hit.name.ifBlank { "زقاق/شارع مقفول" }
            db.addAvoidedWay(hit.wayId, label, 14)
            refreshDbOnMap()
            toast("تم حظر «$label» لمدة 14 يوم ✓")
            activeDest?.let { startRouteTo(it, activeDestName) }
        } else {
            toast("مفيش شارع قريب للتجنّب")
        }
    }

    private fun toggleHandsFreeVoice() {
        if (voiceManager.isListening) {
            voiceManager.stop()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            startMapVoiceAfterMicPerm = true
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceManager.startMapVoiceCommand()
    }

    private fun showOfflineSearchDialog(
        initialQuery: String = "",
        autoStartVoice: Boolean = false,
        autoRouteIfStrongMatch: Boolean = false
    ) {
        val data = mapData ?: return
        mapView.setAutoFollowPaused(true)
        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        val et = view.findViewById<EditText>(R.id.etSearchQuery)
        val btnVoice = view.findViewById<ImageButton>(R.id.btnVoiceSearchDialog)
        val tvHint = view.findViewById<TextView>(R.id.tvSearchHintStatus)
        val lv = view.findViewById<ListView>(R.id.lvSearchResults)
        val chipContainer = view.findViewById<LinearLayout>(R.id.llCategoryChips)

        activeSearchEditText = et
        activeSearchStatusTv = tvHint

        val customPois = cachedSavedPlaces.map {
            PoiItem(it.lat, it.lon, it.name, "", "⭐ محفوظ", priority = 0, isCustomSaved = true)
        }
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
                val tvCat = row.findViewById<TextView>(R.id.tvPoiCat)
                val tvPrimary = row.findViewById<TextView>(R.id.tvPoiPrimary)
                val tvSec = row.findViewById<TextView>(R.id.tvPoiSecondary)
                val tvDist = row.findViewById<TextView>(R.id.tvPoiDist)

                tvCat.text = p.category
                tvPrimary.text = p.nameAr
                if (p.nameEn.isNotBlank() && !p.nameEn.equals(p.nameAr, ignoreCase = true)) {
                    tvSec.text = p.nameEn
                    tvSec.visibility = View.VISIBLE
                } else {
                    tvSec.visibility = View.GONE
                }
                val curLoc = WorkModeBus.locationState.value
                if (curLoc.hasGpsFix) {
                    val dM = GeoMath.fastDistanceMeters(curLoc.lat, curLoc.lon, p.lat, p.lon).roundToInt()
                    tvDist.text = formatDistAr(dM)
                    tvDist.visibility = View.VISIBLE
                } else {
                    tvDist.visibility = View.GONE
                }
                return row
            }
        }
        lv.adapter = adapter

        val dialog = AlertDialog.Builder(this)
            .setTitle("بحث ذكي في الغردقة (${allItems.size} مكان)")
            .setView(view)
            .setNegativeButton("إغلاق", null)
            .setOnDismissListener {
                searchJob?.cancel()
                activeSearchDialog = null
                activeSearchEditText = null
                activeSearchStatusTv = null
                voiceManager.stop()
                mapView.setAutoFollowPaused(false)
            }
            .create()
        activeSearchDialog = dialog

        fun runFilter(q: String, tryAutoRoute: Boolean = false) {
            searchJob?.cancel()
            searchJob = uiScope.launch {
                if (q.isNotEmpty() && !tryAutoRoute) delay(75L)
                val curLoc = WorkModeBus.locationState.value
                val cat = selectedCategory
                val results = withContext(Dispatchers.Default) {
                    SearchEngine.search(allItems, q, curLoc.lat, curLoc.lon, curLoc.hasGpsFix, categoryFilter = cat)
                }
                filtered = results
                adapter.notifyDataSetChanged()
                tvHint.text = if (q.isBlank()) {
                    "اضغط المايك 🎙 وقول اسم المكان • أو اختار تصنيف"
                } else if (results.isEmpty()) {
                    "مفيش نتيجة أوفلاين لـ «$q» — ممكن تشاركه من جوجل مابس"
                } else {
                    "لقيت ${results.size} نتيجة — اضغط على المكان للتوجيه"
                }
                if (tryAutoRoute && results.size == 1) {
                    val only = results.first()
                    dialog.dismiss()
                    startRouteTo(LatLon(only.lat, only.lon), only.nameAr)
                }
            }
        }

        val chips = listOf(
            "all" to "الكل",
            "saved" to "⭐ محفوظة",
            "hotel" to "فنادق",
            "hospital" to "صحة",
            "fuel" to "بنزين",
            "mall" to "مولات",
            "mosque" to "مساجد",
            "food" to "أكل",
            "street" to "شوارع"
        )
        val chipViews = ArrayList<Pair<String, TextView>>()
        val density = resources.displayMetrics.density
        for ((key, label) in chips) {
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * density).toInt() }
                layoutParams = lp
                setOnClickListener {
                    selectedCategory = key
                    for ((k, v) in chipViews) {
                        val active = k == selectedCategory
                        v.setBackgroundResource(if (active) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
                        v.setTextColor(ContextCompat.getColor(this@MainActivity, if (active) R.color.accent_cyan else R.color.text_secondary))
                    }
                    runFilter(et.text?.toString() ?: "")
                }
            }
            val active = key == selectedCategory
            tv.setBackgroundResource(if (active) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
            tv.setTextColor(ContextCompat.getColor(this, if (active) R.color.accent_cyan else R.color.text_secondary))
            chipViews.add(key to tv)
            chipContainer.addView(tv)
        }

        btnVoice.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                startSingleVoiceAfterMicPerm = true
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                tvHint.text = "🔴 استنى لحظة واتكلم..."
                voiceManager.startSearchDictation()
            }
        }

        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                runFilter(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        lv.setOnItemClickListener { _, _, position, _ ->
            val item = filtered.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            startRouteTo(LatLon(item.lat, item.lon), item.nameAr)
        }

        dialog.show()
        if (initialQuery.isNotEmpty()) {
            et.setText(initialQuery)
            et.setSelection(initialQuery.length)
            runFilter(initialQuery, tryAutoRoute = autoRouteIfStrongMatch)
        } else if (autoStartVoice) {
            btnVoice.performClick()
        }
    }

    private fun showSettingsMenu() {
        val prefs = getSharedPreferences(WorkModeService.PREFS_NAME, MODE_PRIVATE)
        val calEnabled = prefs.getBoolean(WorkModeService.KEY_CALIBRATION_SENSORS, false)
        val soundOn = prefs.getBoolean(WorkModeService.KEY_SOUND_ENABLED, true)
        val vibOn = prefs.getBoolean(WorkModeService.KEY_VIBRATE_ENABLED, true)
        val alertScale = prefs.getFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, 1.0f)
        val scaleLabel = when {
            alertScale < 0.9f -> "قريب (45–90 م)"
            alertScale > 1.15f -> "مبكر جداً (90–160 م)"
            else -> "متوسط (65–125 م)"
        }
        val d = mapData
        val mapInfo = if (d != null) "${d.nodeCount} عقدة • ${d.pois.size} مكان" else "غير محملة"

        val items = arrayOf(
            "⭐ الأماكن المحفوظة (${cachedSavedPlaces.size})",
            "🗑 إدارة المطبات المسجلة (${cachedBumps.size})",
            "🚫 الشوارع المتجنّبة (${cachedAvoidedIds.size})",
            "🎙 تسجيل صوتك للتنبيهات (بدل النغمات)",
            "🔔 الصوت: ${if (soundOn) "شغال ✓" else "صامت"}",
            "📳 الاهتزاز: ${if (vibOn) "شغال ✓" else "مقفول"}",
            "📏 مسافة تنبيه المطب: $scaleLabel",
            "💾 تصدير نسخة احتياطية (Backup JSON)",
            "📂 استرجاع نسخة احتياطية (Restore JSON)",
            "📊 عينات الحساس للمرحلة ٢: ${if (calEnabled) "شغال ✓" else "مقفول"}",
            "ℹ️ حول التطبيق (v2.0.1 • $mapInfo)"
        )

        AlertDialog.Builder(this)
            .setTitle("الإعدادات والأدوات")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showManageSavedPlacesDialog()
                    1 -> showManageBumpsDialog()
                    2 -> showManageAvoidedWaysDialog()
                    3 -> showVoiceRecorderDialog()
                    4 -> {
                        prefs.edit().putBoolean(WorkModeService.KEY_SOUND_ENABLED, !soundOn).apply()
                        toast(if (!soundOn) "تم تشغيل صوت التنبيهات ✓" else "تم كتم الصوت")
                    }
                    5 -> {
                        prefs.edit().putBoolean(WorkModeService.KEY_VIBRATE_ENABLED, !vibOn).apply()
                        toast(if (!vibOn) "تم تشغيل الاهتزاز ✓" else "تم إيقاف الاهتزاز")
                    }
                    6 -> showAlertDistancePicker(prefs)
                    7 -> {
                        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                        backupCreateLauncher.launch("hurghada_nav_backup_$stamp.json")
                    }
                    8 -> backupOpenLauncher.launch(arrayOf("application/json", "*/*"))
                    9 -> {
                        val next = !calEnabled
                        prefs.edit().putBoolean(WorkModeService.KEY_CALIBRATION_SENSORS, next).apply()
                        toast(if (next) "شغّال: هيسجل قراءة الحساس مع كل مطب" else "تم إيقاف تسجيل عينات الحساس")
                    }
                    10 -> toast("خريطة الغردقة v2.0.1 • أوفلاين بالكامل • $mapInfo")
                }
            }
            .show()
    }

    private fun showAlertDistancePicker(prefs: android.content.SharedPreferences) {
        val labels = arrayOf(
            "قريب (45–90 م) — داخل الزحمة",
            "متوسط (65–125 م) — الافتراضي الموصى به",
            "مبكر جداً (90–160 م) — للطرق السريعة"
        )
        val scales = floatArrayOf(0.75f, 1.0f, 1.35f)
        AlertDialog.Builder(this)
            .setTitle("مسافة تنبيه المطب قبل الوصول")
            .setItems(labels) { _, i ->
                prefs.edit().putFloat(WorkModeService.KEY_ALERT_DISTANCE_SCALE, scales[i]).apply()
                toast("تم التعديل: ${labels[i]} ✓")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showManageSavedPlacesDialog() {
        val places = cachedSavedPlaces
        if (places.isEmpty()) {
            toast("لسه محفظتش أي مكان — اضغط مطولاً على الخريطة أو ⭐ وقت التوجيه")
            return
        }
        val labels = places.mapIndexed { idx, p -> "${idx + 1}. ⭐ ${p.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("الأماكن المحفوظة (${places.size})")
            .setItems(labels) { _, which ->
                val p = places[which]
                AlertDialog.Builder(this)
                    .setTitle(p.name)
                    .setItems(arrayOf("🧭 توجيه لهنا", "📍 عرض على الخريطة", "✏️ تغيير الاسم", "🗑 حذف المكان")) { _, act ->
                        when (act) {
                            0 -> startRouteTo(LatLon(p.lat, p.lon), p.name)
                            1 -> mapView.focusOn(p.lat, p.lon, 2.2f)
                            2 -> promptSavePlace(LatLon(p.lat, p.lon), prefillName = p.name, existingId = p.id)
                            3 -> {
                                db.deleteSavedPlace(p.id)
                                refreshDbOnMap()
                                toast("تم حذف ${p.name}")
                            }
                        }
                    }
                    .show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showManageAvoidedWaysDialog() {
        val avoided = db.getAllAvoidedWays()
        if (avoided.isEmpty()) {
            toast("مفيش شوارع متجنّبة حالياً")
            return
        }
        val sdf = SimpleDateFormat("MM/dd", Locale.US)
        val labels = avoided.mapIndexed { idx, a ->
            val streetName = mapData?.getWayName(a.wayId).orEmpty().ifBlank { a.reason.ifBlank { "شارع #${a.wayId}" } }
            "${idx + 1}. $streetName (حتى ${sdf.format(Date(a.expiresAt))})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("الشوارع المتجنّبة (${avoided.size})")
            .setItems(labels) { _, which ->
                val a = avoided[which]
                db.removeAvoidedWay(a.wayId)
                refreshDbOnMap()
                toast("تم رفع الحظر عن الشارع ✓")
                activeDest?.let { startRouteTo(it, activeDestName) }
            }
            .setPositiveButton("مسح الكل") { _, _ ->
                db.clearAvoidedWays()
                refreshDbOnMap()
                toast("تم مسح كل الشوارع المتجنّبة ✓")
                activeDest?.let { startRouteTo(it, activeDestName) }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showManageBumpsDialog() {
        val bumps = cachedBumps
        if (bumps.isEmpty()) {
            toast("مفيش مطبات متسجلة لسه")
            return
        }
        val labels = bumps.mapIndexed { idx, b ->
            String.format(Locale.US, "%d. %s (%.4f, %.4f)", idx + 1, b.note, b.lat, b.lon)
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("المطبات المسجلة (${bumps.size})")
            .setItems(labels) { _, which ->
                val b = bumps[which]
                AlertDialog.Builder(this)
                    .setTitle(b.note)
                    .setPositiveButton("عرض على الخريطة") { _, _ -> mapView.focusOn(b.lat, b.lon, 2.0f) }
                    .setNegativeButton("حذف المطب") { _, _ ->
                        db.deleteBump(b.id)
                        refreshDbOnMap()
                        notifyServiceRefreshBumps()
                        toast("تم حذف المطب")
                    }
                    .setNeutralButton("إلغاء", null)
                    .show()
            }
            .setNeutralButton("مسح الكل") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("تأكيد")
                    .setMessage("متأكد إنك عايز تمسح كل المطبات (${bumps.size})؟")
                    .setPositiveButton("مسح") { _, _ ->
                        db.clearAllBumps()
                        refreshDbOnMap()
                        notifyServiceRefreshBumps()
                        toast("تم مسح كل المطبات")
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showVoiceRecorderDialog() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 202)
            toast("اسمح بصلاحية الميكروفون وبعدين افتح القائمة تاني")
            return
        }

        voiceManager.stop()
        val v = layoutInflater.inflate(R.layout.dialog_voice_recorder, null)
        val recHandler = Handler(Looper.getMainLooper())
        var activeRecorder: MediaRecorder? = null
        var tempFile: File? = null

        fun stopAndCleanupRecorder() {
            recHandler.removeCallbacksAndMessages(null)
            activeRecorder?.let {
                try { it.stop() } catch (_: Exception) {}
                try { it.release() } catch (_: Exception) {}
            }
            activeRecorder = null
            tempFile?.delete()
            tempFile = null
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("تسجيل تنبيهات بصوتك (2 ثانية)")
            .setView(v)
            .setNegativeButton("إغلاق", null)
            .setOnDismissListener { stopAndCleanupRecorder() }
            .create()

        fun labelWithCheck(kind: AlertAudioManager.AlertKind, base: String): String {
            return if (audio.hasCustomVoice(kind)) "✅ مسجّل: $base (اضغط لإعادة التسجيل)" else "🎙 سجّل: $base"
        }

        val bBump = v.findViewById<Button>(R.id.btnRecBump)
        val bRight = v.findViewById<Button>(R.id.btnRecRight)
        val bLeft = v.findViewById<Button>(R.id.btnRecLeft)
        val bArrived = v.findViewById<Button>(R.id.btnRecArrived)

        fun refreshLabels() {
            bBump.text = labelWithCheck(AlertAudioManager.AlertKind.BUMP, "مطب قدامك")
            bRight.text = labelWithCheck(AlertAudioManager.AlertKind.RIGHT, "لف يمين")
            bLeft.text = labelWithCheck(AlertAudioManager.AlertKind.LEFT, "لف شمال")
            bArrived.text = labelWithCheck(AlertAudioManager.AlertKind.ARRIVED, "وصلت")
        }
        refreshLabels()

        fun recordTwoSeconds(kind: AlertAudioManager.AlertKind, btn: Button) {
            stopAndCleanupRecorder()
            val finalFile: File = audio.voiceFileFor(kind)
            val tmp = File(finalFile.parentFile, "${kind.fileKey}.tmp.m4a")
            tempFile = tmp
            btn.isEnabled = false
            btn.text = "🔴 اتكلم دلوقتي (2 ثانية)..."
            try {
                val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                activeRecorder = recorder
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setOutputFile(tmp.absolutePath)
                recorder.prepare()
                recorder.start()

                recHandler.postDelayed({ btn.text = "🔴 باقي ثانية..." }, 1000L)
                recHandler.postDelayed({
                    try {
                        recorder.stop()
                        recorder.release()
                        activeRecorder = null
                        if (tmp.exists() && tmp.length() > 500L) {
                            finalFile.delete()
                            tmp.renameTo(finalFile)
                            tempFile = null
                            refreshLabels()
                            btn.isEnabled = true
                            audio.play(kind, vibrate = false, soundEnabled = true)
                        } else {
                            tmp.delete()
                            tempFile = null
                            btn.isEnabled = true
                            refreshLabels()
                            toast("التسجيل قصير جداً — جرّب تاني")
                        }
                    } catch (_: Exception) {
                        stopAndCleanupRecorder()
                        btn.isEnabled = true
                        refreshLabels()
                    }
                }, 2100L)
            } catch (e: Exception) {
                stopAndCleanupRecorder()
                btn.isEnabled = true
                refreshLabels()
                toast("خطأ في التسجيل: ${e.message}")
            }
        }

        bBump.setOnClickListener { recordTwoSeconds(AlertAudioManager.AlertKind.BUMP, bBump) }
        bRight.setOnClickListener { recordTwoSeconds(AlertAudioManager.AlertKind.RIGHT, bRight) }
        bLeft.setOnClickListener { recordTwoSeconds(AlertAudioManager.AlertKind.LEFT, bLeft) }
        bArrived.setOnClickListener { recordTwoSeconds(AlertAudioManager.AlertKind.ARRIVED, bArrived) }
        v.findViewById<Button>(R.id.btnResetVoices).setOnClickListener {
            audio.deleteAllCustomVoices()
            toast("تم الرجوع للنغمات الافتراضية ✓")
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun setPowerSaveMode(enabled: Boolean) {
        isPowerSaveScreen = enabled
        if (enabled) compassHelper.stop() else compassHelper.start()
        powerSaveOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
        mapView.visibility = if (enabled) View.INVISIBLE else View.VISIBLE
        updateNavigationProgress(WorkModeBus.locationState.value)
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun ensurePermissionsAndStartWork() {
        val needed = ArrayList<String>()
        if (!hasLocationPermission()) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            startWorkAfterPermission = true
            permLauncher.launch(needed.toTypedArray())
        } else {
            startWorkService()
        }
    }

    private fun startWorkService() {
        stopForegroundPassiveLocation()
        val intent = Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_START }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopWorkService() {
        val intent = Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_STOP }
        startService(intent)
    }

    private fun notifyServiceRefreshBumps() {
        if (WorkModeBus.isWorkModeActive.value) {
            val intent = Intent(this, WorkModeService::class.java).apply { action = WorkModeService.ACTION_REFRESH_BUMPS }
            startService(intent)
        }
    }

    private fun notifyServiceUndoBump(bumpId: Long) {
        if (WorkModeBus.isWorkModeActive.value) {
            val intent = Intent(this, WorkModeService::class.java).apply {
                action = WorkModeService.ACTION_UNDO_BUMP
                putExtra(WorkModeService.EXTRA_BUMP_ID, bumpId)
            }
            startService(intent)
        }
    }

    private fun refreshDbOnMap() {
        cachedBumps = db.getAllBumps()
        cachedSavedPlaces = db.getAllSavedPlaces()
        cachedAvoidedIds = db.getActiveAvoidedWayIds()
        mapView.setBumps(cachedBumps)
        mapView.setSavedPlaces(cachedSavedPlaces)
        mapView.setAvoidedWayIds(cachedAvoidedIds)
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
        viewGpsDot.setBackgroundResource(
            if (isLocked) R.drawable.bg_gps_dot_green else R.drawable.bg_gps_dot_amber
        )
        tvMapStatus.text = when {
            !WorkModeBus.isGpsEnabled.value -> "الـ GPS مقفول — فعّل الموقع"
            !loc.hasGpsFix -> "جاري تحديد موقعك..."
            loc.isCoarseNetworkFix -> "موقع تقريبي (±${loc.accuracyM.toInt()}م)"
            else -> "الموقع دقيق"
        }
        tvBumpCountChip.text = "${cachedBumps.size} مطب"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        undoHandler.removeCallbacksAndMessages(null)
        speedDecayHandler.removeCallbacksAndMessages(null)
        uiScope.cancel()
        destroyResolverWebView()
        voiceManager.destroy()
        audio.release()
        super.onDestroy()
    }
}
