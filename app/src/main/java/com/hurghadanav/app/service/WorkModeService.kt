package com.hurghadanav.app.service

import android.Manifest
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hurghadanav.app.MainActivity
import com.hurghadanav.app.R
import com.hurghadanav.app.data.AppDatabase
import com.hurghadanav.app.data.HazardType
import com.hurghadanav.app.data.LatLon
import com.hurghadanav.app.data.LiveLocationState
import com.hurghadanav.app.data.SpeedBump
import com.hurghadanav.app.util.AlertAudioManager
import com.hurghadanav.app.util.BumpAutoDetector
import com.hurghadanav.app.util.GeoMath
import com.hurghadanav.app.util.LocationStabilizer
import com.hurghadanav.app.util.RouteLearningManager
import com.hurghadanav.app.util.SensorSampleRecorder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.sin

object WorkModeBus {
    val isWorkModeActive = MutableStateFlow(false)
    val isGpsEnabled = MutableStateFlow(true)
    val locationState = MutableStateFlow(LiveLocationState())
    val activeBumpWarningMeters = MutableStateFlow<Int?>(null)
    val activeBumpWarningId = MutableStateFlow<Long?>(null)
    val activeHazardType = MutableStateFlow<HazardType?>(null)
    val activeRouteSummary = MutableStateFlow<String?>(null)
    val bumpLoggedEvent = MutableSharedFlow<SpeedBump>(extraBufferCapacity = 6)
    val bumpPromotedEvent = MutableSharedFlow<SpeedBump>(extraBufferCapacity = 4)
}

class WorkModeService : Service(), LocationListener {

    companion object {
        const val CHANNEL_ID = "hurghada_nav_work_channel"
        const val NOTIF_ID = 701
        const val ACTION_START = "com.hurghadanav.START_WORK"
        const val ACTION_STOP = "com.hurghadanav.STOP_WORK"
        const val ACTION_LOG_BUMP = "com.hurghadanav.LOG_BUMP"
        const val ACTION_LOG_POTHOLE = "com.hurghadanav.LOG_POTHOLE"
        const val ACTION_UNDO_BUMP = "com.hurghadanav.UNDO_BUMP"
        const val ACTION_REFRESH_BUMPS = "com.hurghadanav.REFRESH_BUMPS"
        const val ACTION_REFRESH_PREFS = "com.hurghadanav.REFRESH_PREFS"
        const val EXTRA_BUMP_ID = "extra_bump_id"

        const val PREFS_NAME = "hurghada_nav_prefs"
        const val KEY_CALIBRATION_SENSORS = "calibration_sensors"
        const val KEY_AUTO_DETECT_BUMPS = "auto_detect_bumps"
        const val KEY_BUMP_SENSITIVITY = "bump_sensitivity_scale" // 0.70 sensitive .. 1.40 firm
        const val KEY_SOUND_ENABLED = "sound_enabled"
        const val KEY_VIBRATE_ENABLED = "vibrate_enabled"
        const val KEY_ALERT_DISTANCE_SCALE = "bump_alert_scale"
        const val KEY_VOICE_PACK = "voice_pack"
        const val KEY_READ_MESSAGES_ENABLED = "read_messages_enabled"
        const val KEY_KM_PER_LITER = "km_per_liter"
        const val KEY_FUEL_PRICE_EGP = "fuel_price_egp"
        const val KEY_THEME_MODE = "theme_mode" // auto | day | night
        const val KEY_SHIFT_STARTED_MS = "shift_started_ms"
        const val KEY_SHIFT_ORDERS_COUNT = "shift_orders_count"
        const val KEY_SHIFT_DIST_M = "shift_dist_m"
    }

    private lateinit var locationManager: LocationManager
    private lateinit var db: AppDatabase
    private lateinit var audio: AlertAudioManager
    private lateinit var sensorRecorder: SensorSampleRecorder
    private lateinit var bumpAutoDetector: BumpAutoDetector

    private var cachedBumps: List<SpeedBump> = emptyList()
    private val lastAlertedBumpMs = HashMap<Long, Long>()
    private val prevDistToBump = HashMap<Long, Float>()
    private var lastManualLogMs = 0L

    private var isLowPowerGps = false
    private var stationarySinceMs = 0L
    private val stabilizer = LocationStabilizer()
    private var providerReceiverRegistered = false

    private val gpsProviderReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != LocationManager.PROVIDERS_CHANGED_ACTION) return
            handleGpsProviderStateChange()
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        db = AppDatabase.getInstance(this)
        audio = AlertAudioManager(this)
        sensorRecorder = SensorSampleRecorder(this)
        bumpAutoDetector = BumpAutoDetector(
            context = this,
            speedAndAccuracyProvider = {
                val st = WorkModeBus.locationState.value
                Triple(st.speedKmh, st.accuracyM, st.hasGpsFix && !st.isCoarseNetworkFix)
            },
            onHazardDetected = { type, peakVert, speedKmh ->
                handleAutoDetectedHazard(type, peakVert, speedKmh)
            }
        )
        cachedBumps = db.getAllBumps()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopWorkMode()
                return START_NOT_STICKY
            }
            ACTION_LOG_BUMP -> {
                logManualHazardBehindRider(HazardType.BUMP)
                return START_STICKY
            }
            ACTION_LOG_POTHOLE -> {
                logManualHazardBehindRider(HazardType.POTHOLE)
                return START_STICKY
            }
            ACTION_UNDO_BUMP -> {
                val bumpId = intent.getLongExtra(EXTRA_BUMP_ID, -1L)
                if (bumpId > 0L) {
                    db.deleteBump(bumpId)
                    refreshBumpsCacheAndPrune()
                }
                return START_STICKY
            }
            ACTION_REFRESH_BUMPS -> {
                refreshBumpsCacheAndPrune()
                return START_STICKY
            }
            ACTION_REFRESH_PREFS -> {
                applySensorPreferences()
                return START_STICKY
            }
            else -> {
                if (!startWorkMode()) return START_NOT_STICKY
                return START_STICKY
            }
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun applySensorPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_CALIBRATION_SENSORS, false)) {
            sensorRecorder.start()
        } else {
            sensorRecorder.stop()
        }
        val sens = prefs.getFloat(KEY_BUMP_SENSITIVITY, 1.0f).coerceIn(0.65f, 1.50f)
        bumpAutoDetector.setSensitivity(sens)
        if (prefs.getBoolean(KEY_AUTO_DETECT_BUMPS, true)) {
            bumpAutoDetector.start()
        } else {
            bumpAutoDetector.stop()
        }
    }

    private fun startWorkMode(): Boolean {
        if (!hasLocationPermission()) {
            WorkModeBus.isWorkModeActive.value = false
            stopSelf()
            return false
        }
        val notif = buildNotification("وضع الشغل شغال • جاري تحديد الموقع...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: SecurityException) {
            WorkModeBus.isWorkModeActive.value = false
            stopSelf()
            return false
        }

        val wasActive = WorkModeBus.isWorkModeActive.value
        WorkModeBus.isWorkModeActive.value = true
        refreshBumpsCacheAndPrune()
        prevDistToBump.clear()

        if (!providerReceiverRegistered) {
            val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(gpsProviderReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(gpsProviderReceiver, filter)
            }
            providerReceiverRegistered = true
        }

        applySensorPreferences()
        stabilizer.reset()
        requestGpsUpdates(lowPower = false, acceptCachedLastKnown = true)

        if (!wasActive) {
            val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            audio.play(
                AlertAudioManager.AlertKind.WORK_START,
                vibrate = prefs.getBoolean(KEY_VIBRATE_ENABLED, true),
                soundEnabled = prefs.getBoolean(KEY_SOUND_ENABLED, true)
            )
        }
        return true
    }

    private fun stopWorkMode() {
        try { locationManager.removeUpdates(this) } catch (_: Exception) { }
        if (providerReceiverRegistered) {
            try { unregisterReceiver(gpsProviderReceiver) } catch (_: Exception) { }
            providerReceiverRegistered = false
        }
        sensorRecorder.stop()
        bumpAutoDetector.stop()
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (WorkModeBus.isWorkModeActive.value) {
            audio.play(
                AlertAudioManager.AlertKind.WORK_STOP,
                vibrate = prefs.getBoolean(KEY_VIBRATE_ENABLED, true),
                soundEnabled = prefs.getBoolean(KEY_SOUND_ENABLED, true)
            )
        }
        WorkModeBus.isWorkModeActive.value = false
        WorkModeBus.activeBumpWarningMeters.value = null
        WorkModeBus.activeBumpWarningId.value = null
        WorkModeBus.activeHazardType.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refreshBumpsCacheAndPrune() {
        cachedBumps = db.getAllBumps()
        val liveIds = cachedBumps.mapTo(HashSet(cachedBumps.size * 2)) { it.id }
        lastAlertedBumpMs.keys.retainAll(liveIds)
        prevDistToBump.keys.retainAll(liveIds)
        val curWarnId = WorkModeBus.activeBumpWarningId.value
        if (curWarnId != null && curWarnId !in liveIds) {
            WorkModeBus.activeBumpWarningId.value = null
            WorkModeBus.activeBumpWarningMeters.value = null
            WorkModeBus.activeHazardType.value = null
        }
    }

    private fun handleGpsProviderStateChange() {
        val gpsOn = try { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        val netOn = try { locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        val anyOn = gpsOn || netOn
        WorkModeBus.isGpsEnabled.value = anyOn

        if (!anyOn) {
            stabilizer.reset()
            stationarySinceMs = 0L
            prevDistToBump.clear()
            WorkModeBus.activeBumpWarningMeters.value = null
            WorkModeBus.activeBumpWarningId.value = null
            WorkModeBus.activeHazardType.value = null
            WorkModeBus.locationState.value = WorkModeBus.locationState.value.copy(
                hasGpsFix = false,
                speedKmh = 0f,
                timestampMs = System.currentTimeMillis()
            )
            updateNotificationMessage("الـ GPS مقفول — فعّل الموقع عشان التوجيه يشتغل")
        } else {
            stabilizer.reset()
            stationarySinceMs = 0L
            prevDistToBump.clear()
            WorkModeBus.locationState.value = WorkModeBus.locationState.value.copy(
                hasGpsFix = false,
                speedKmh = 0f
            )
            requestGpsUpdates(lowPower = false, acceptCachedLastKnown = false)
            updateNotificationMessage("تم تفعيل الموقع • جاري تحديث مكانك...")
        }
    }

    private fun requestGpsUpdates(lowPower: Boolean, acceptCachedLastKnown: Boolean) {
        if (!hasLocationPermission()) return
        try {
            locationManager.removeUpdates(this)
            isLowPowerGps = lowPower
            val minTimeMs = if (lowPower) 3000L else 600L
            val minDistM = if (lowPower) 5f else 1f

            val gpsOn = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            val netOn = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            WorkModeBus.isGpsEnabled.value = gpsOn || netOn

            if (gpsOn) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, minTimeMs, minDistM, this)
            }
            if (netOn) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 8f, this)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (gpsOn || netOn)) {
                try {
                    locationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, minTimeMs, minDistM, this)
                } catch (_: Exception) { }
            }

            if (acceptCachedLastKnown && !WorkModeBus.locationState.value.hasGpsFix) {
                val bestLast = pickFreshLastKnown(locationManager)
                if (bestLast != null) onLocationChanged(bestLast)
            }
        } catch (_: Exception) { }
    }

    private fun pickFreshLastKnown(lm: LocationManager): Location? {
        val now = System.currentTimeMillis()
        val providers = mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            providers.add(0, LocationManager.FUSED_PROVIDER)
        }
        var best: Location? = null
        for (p in providers) {
            try {
                val l = lm.getLastKnownLocation(p) ?: continue
                if (now - l.time > 2 * 60 * 1000L) continue
                if (best == null || l.time > best.time) best = l
            } catch (_: Exception) { }
        }
        return best
    }

    override fun onLocationChanged(loc: Location) {
        val now = System.currentTimeMillis()
        val prev = WorkModeBus.locationState.value
        val filtered = stabilizer.filter(loc, prev) ?: return

        val isHighAccFix = loc.provider == LocationManager.GPS_PROVIDER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && loc.provider == LocationManager.FUSED_PROVIDER && loc.accuracy <= 25f)
        if (isHighAccFix) {
            if (filtered.speedKmh < 4f) {
                if (stationarySinceMs == 0L) stationarySinceMs = now
                if (!isLowPowerGps && (now - stationarySinceMs) > 20_000L) {
                    requestGpsUpdates(lowPower = true, acceptCachedLastKnown = false)
                }
            } else {
                stationarySinceMs = 0L
                if (isLowPowerGps) {
                    requestGpsUpdates(lowPower = false, acceptCachedLastKnown = false)
                }
            }
        }

        WorkModeBus.isGpsEnabled.value = true
        val state = filtered.copy(isAdaptiveLowPower = isLowPowerGps)
        WorkModeBus.locationState.value = state

        checkUpcomingBumps(state)
        updateNotification(state)
    }

    override fun onProviderEnabled(provider: String) = handleGpsProviderStateChange()
    override fun onProviderDisabled(provider: String) = handleGpsProviderStateChange()

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private fun checkUpcomingBumps(state: LiveLocationState) {
        if (cachedBumps.isEmpty() || !state.hasGpsFix) {
            WorkModeBus.activeBumpWarningMeters.value = null
            WorkModeBus.activeBumpWarningId.value = null
            WorkModeBus.activeHazardType.value = null
            return
        }
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val scale = prefs.getFloat(KEY_ALERT_DISTANCE_SCALE, 1.0f).coerceIn(0.65f, 1.5f)
        val soundOn = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        val vibrateOn = prefs.getBoolean(KEY_VIBRATE_ENABLED, true)

        val now = System.currentTimeMillis()
        var closestAheadM: Int? = null
        var triggerBump: SpeedBump? = null

        val alertRadiusM = (state.speedKmh * 1.9f * scale).coerceIn(65f * scale, 125f * scale)
        val trackRadiusM = alertRadiusM + 45f
        val maxLatDelta = (trackRadiusM / 110_000.0) + 0.0002
        val maxLonDelta = (trackRadiusM / 98_000.0) + 0.0002

        for (b in cachedBumps) {
            if (abs(b.lat - state.lat) > maxLatDelta || abs(b.lon - state.lon) > maxLonDelta) {
                prevDistToBump.remove(b.id)
                continue
            }
            val d = GeoMath.fastDistanceMeters(state.lat, state.lon, b.lat, b.lon)
            if (d > trackRadiusM) {
                prevDistToBump.remove(b.id)
                continue
            }

            val prevD = prevDistToBump[b.id]
            prevDistToBump[b.id] = d

            if (state.speedKmh < 5f || d > alertRadiusM || d < 10f) continue
            if (prevD != null && d > prevD + 1.5f) continue

            val bearingToBump = GeoMath.bearingDegrees(state.lat, state.lon, b.lat, b.lon)
            val delta = abs(GeoMath.angleDelta(state.bearing, bearingToBump))
            if (delta > 45f) continue

            val lateralM = d * sin(Math.toRadians(delta.toDouble())).toFloat()
            if (lateralM > 15f) continue

            if (b.bearing >= 0f) {
                val dirDiff = abs(GeoMath.angleDelta(state.bearing, b.bearing))
                if (dirDiff > 75f) continue
            }

            val dm = d.toInt()
            if (closestAheadM == null || dm < closestAheadM) {
                closestAheadM = dm
                triggerBump = b
            }
        }

        WorkModeBus.activeBumpWarningMeters.value = closestAheadM
        WorkModeBus.activeBumpWarningId.value = triggerBump?.id
        WorkModeBus.activeHazardType.value = triggerBump?.hazardType

        if (triggerBump != null) {
            val lastMs = lastAlertedBumpMs[triggerBump.id] ?: 0L
            if (now - lastMs > 45_000L) {
                lastAlertedBumpMs[triggerBump.id] = now
                val kind = if (triggerBump.hazardType == HazardType.POTHOLE) {
                    AlertAudioManager.AlertKind.POTHOLE
                } else {
                    AlertAudioManager.AlertKind.BUMP
                }
                audio.play(kind, vibrate = vibrateOn, soundEnabled = soundOn)
            }
        }
    }

    private fun handleAutoDetectedHazard(type: HazardType, peakVertMs2: Float, speedKmh: Float) {
        val now = System.currentTimeMillis()
        val st = WorkModeBus.locationState.value
        if (!st.hasGpsFix || st.isCoarseNetworkFix) return
        val backOffsetM = ((speedKmh / 3.6) * 0.6).coerceIn(3.0, 12.0)
        val pos = GeoMath.offsetPoint(st.lat, st.lon, (st.bearing + 180f) % 360f, backOffsetM)

        // Repeat rule: confirm existing hazard on 2nd pass within 15m (if >= 45s after first hit)
        val nearby = db.findNearbyBump(pos.lat, pos.lon, 15f)
        if (nearby != null) {
            if (now - nearby.createdAt >= 45_000L && !nearby.confirmed) {
                val label = if (nearby.hazardType == HazardType.POTHOLE) "حفرة مؤكدة" else "مطب مؤكد"
                db.promoteBumpHit(nearby.id, label)
                refreshBumpsCacheAndPrune()
                lastAlertedBumpMs[nearby.id] = now
                WorkModeBus.bumpPromotedEvent.tryEmit(nearby.copy(confirmed = true, hitCount = nearby.hitCount + 1, note = label))
            }
            return
        }

        val label = if (type == HazardType.POTHOLE) "حفرة تلقائية (محتمل)" else "مطب تلقائي (محتمل)"
        val savedBearing = if (st.speedKmh >= 5f) st.bearing else -1f
        val bump = SpeedBump(
            lat = pos.lat,
            lon = pos.lon,
            bearing = savedBearing,
            note = label,
            confirmed = false,
            hazardType = type,
            hitCount = 1
        )
        val id = db.insertBump(bump)
        val saved = bump.copy(id = id)
        refreshBumpsCacheAndPrune()
        lastAlertedBumpMs[id] = now
        sensorRecorder.saveSnapshotForBump(pos.lat, pos.lon, speedKmh)
        WorkModeBus.bumpLoggedEvent.tryEmit(saved)
    }

    private fun logManualHazardBehindRider(type: HazardType) {
        val now = System.currentTimeMillis()
        if (now - lastManualLogMs < 1500L) return
        lastManualLogMs = now

        val st = WorkModeBus.locationState.value
        val targetPos = if (st.hasGpsFix && st.speedKmh >= 6f) {
            val speedMs = st.speedKmh / 3.6
            val backOffsetM = (speedMs * 1.8).coerceIn(10.0, 24.0)
            GeoMath.offsetPoint(st.lat, st.lon, (st.bearing + 180f) % 360f, backOffsetM)
        } else {
            LatLon(st.lat, st.lon)
        }

        val savedBearing = if (st.hasGpsFix && st.speedKmh >= 5f) st.bearing else -1f
        val note = if (type == HazardType.POTHOLE) "حفرة يدوية" else "مطب يدوي"
        val bump = SpeedBump(
            lat = targetPos.lat,
            lon = targetPos.lon,
            bearing = savedBearing,
            note = note,
            confirmed = true,
            hazardType = type
        )
        val id = db.insertBump(bump)
        val saved = bump.copy(id = id)
        refreshBumpsCacheAndPrune()
        lastAlertedBumpMs[id] = now
        sensorRecorder.saveSnapshotForBump(targetPos.lat, targetPos.lon, st.speedKmh)

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val kind = if (type == HazardType.POTHOLE) AlertAudioManager.AlertKind.POTHOLE_LOGGED else AlertAudioManager.AlertKind.LOGGED
        audio.play(
            kind,
            vibrate = prefs.getBoolean(KEY_VIBRATE_ENABLED, true),
            soundEnabled = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        )
        WorkModeBus.bumpLoggedEvent.tryEmit(saved)
    }

    private fun updateNotification(state: LiveLocationState) {
        val warn = WorkModeBus.activeBumpWarningMeters.value
        val hType = WorkModeBus.activeHazardType.value
        val routeSum = WorkModeBus.activeRouteSummary.value
        val text = when {
            warn != null -> if (hType == HazardType.POTHOLE) "حفرة قدامك بعد $warn م" else "مطب قدامك بعد $warn م"
            !routeSum.isNullOrBlank() -> "$routeSum • ${state.speedKmh.toInt()} كم/س"
            else -> {
                val modeTag = when {
                    !state.hasGpsFix -> "بانتظار GPS..."
                    state.isCoarseNetworkFix -> "تقريبي (بانتظار GPS)"
                    state.isAdaptiveLowPower -> "توفير GPS"
                    else -> "GPS دقيق"
                }
                "السرعة ${state.speedKmh.toInt()} كم/س • $modeTag • ${cachedBumps.size} مطب/حفرة"
            }
        }
        updateNotificationMessage(text)
    }

    private fun updateNotificationMessage(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val bumpIntent = Intent(this, WorkModeService::class.java).apply { action = ACTION_LOG_BUMP }
        val bumpPi = PendingIntent.getService(this, 1, bumpIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val stopIntent = Intent(this, WorkModeService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_nav)
            .setContentTitle("خريطة الغردقة — وضع الشغل")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "+ مطب", bumpPi)
            .addAction(0, "إنهاء الشغل", stopPi)
            .build()
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "وضع الشغل (خريطة الغردقة)", NotificationManager.IMPORTANCE_LOW)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(ch)
    }

    override fun onDestroy() {
        try { locationManager.removeUpdates(this) } catch (_: Exception) { }
        if (providerReceiverRegistered) {
            try { unregisterReceiver(gpsProviderReceiver) } catch (_: Exception) { }
            providerReceiverRegistered = false
        }
        sensorRecorder.stop()
        bumpAutoDetector.stop()
        audio.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
