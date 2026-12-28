package com.hurghadanav.app.util

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.hurghadanav.app.data.HazardType
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Battery-friendly 20 Hz sensor fusion detector for speed bumps and deep potholes.
 * - Uses gravity vector to project acceleration onto the TRUE vertical world axis,
 *   so detection works regardless of how the phone is mounted on the motorcycle/car.
 * - Distinguishes BUMP (upward jolt -> downward settle) vs POTHOLE (sharp drop -> upward rebound).
 * - Gates out hand shakes, idle vibrations, and walking (< 10 km/h) plus pure braking.
 */
class BumpAutoDetector(
    context: Context,
    private val speedAndAccuracyProvider: () -> Triple<Float, Float, Boolean>, // (speedKmh, accuracyM, hasFix)
    private val onHazardDetected: (type: HazardType, peakVertMs2: Float, speedKmh: Float) -> Unit
) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gravitySensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val linearAccSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val accelSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private var running = false
    private val hasLinearAcc = linearAccSensor != null
    private val hasGyro = gyroSensor != null

    // Gravity estimate (either hardware virtual gravity or low-pass filtered accel)
    private var gx = 0f
    private var gy = 0f
    private var gz = 9.81f
    private var gravityReady = false

    private var lastGyroMag = 0f
    private var lastGyroMs = 0L
    private var lastSampleMs = 0L
    private var lastDetectMs = 0L

    // Rolling vertical acceleration noise floor (captures rough asphalt vs smooth road)
    private var noiseRmsSq = 0.35f
    @Volatile
    private var sensitivityScale = 1.0f // <1.0 more sensitive, >1.0 firmer (rough roads)

    // Pending wave state for bump vs pothole confirmation
    private var pendingKind: HazardType? = null
    private var pendingPeak = 0f
    private var pendingPeakMs = 0L
    private var pendingGyroSeen = 0f

    fun setSensitivity(scale: Float) {
        sensitivityScale = scale.coerceIn(0.65f, 1.50f)
    }

    fun start() {
        if (running) return
        running = true
        lastSampleMs = 0L
        pendingKind = null
        gravityReady = false
        // 50,000 us = 20 Hz target rate (lightweight on CPU & battery)
        val periodUs = 50_000
        gravitySensor?.let { sm.registerListener(this, it, periodUs) }
        if (linearAccSensor != null) {
            sm.registerListener(this, linearAccSensor, periodUs)
        } else {
            accelSensor?.let { sm.registerListener(this, it, periodUs) }
        }
        gyroSensor?.let { sm.registerListener(this, it, periodUs) }
    }

    fun stop() {
        if (!running) return
        running = false
        sm.unregisterListener(this)
        pendingKind = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nowMs = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                gx = event.values[0]
                gy = event.values[1]
                gz = event.values[2]
                gravityReady = true
            }
            Sensor.TYPE_GYROSCOPE -> {
                val wx = event.values[0]
                val wy = event.values[1]
                val wz = event.values[2]
                lastGyroMag = sqrt(wx * wx + wy * wy + wz * wz)
                lastGyroMs = nowMs
                if (pendingKind != null && lastGyroMag > pendingGyroSeen) {
                    pendingGyroSeen = lastGyroMag
                }
            }
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ACCELEROMETER -> {
                // Throttle strictly to ~20 Hz (42ms floor)
                if (nowMs - lastSampleMs < 42L) return
                lastSampleMs = nowMs

                val lx: Float
                val ly: Float
                val lz: Float
                if (event.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
                    lx = event.values[0]
                    ly = event.values[1]
                    lz = event.values[2]
                } else {
                    val alpha = 0.85f
                    if (!gravityReady) {
                        gx = event.values[0]
                        gy = event.values[1]
                        gz = event.values[2]
                        gravityReady = true
                        return
                    }
                    gx = alpha * gx + (1f - alpha) * event.values[0]
                    gy = alpha * gy + (1f - alpha) * event.values[1]
                    gz = alpha * gz + (1f - alpha) * event.values[2]
                    lx = event.values[0] - gx
                    ly = event.values[1] - gy
                    lz = event.values[2] - gz
                }

                if (!gravityReady && !hasLinearAcc) return
                val gNorm = sqrt(gx * gx + gy * gy + gz * gz)
                if (gNorm < 6.0f || gNorm > 13.5f) return

                // Project linear acceleration onto true vertical world axis
                val aVert = (lx * gx + ly * gy + lz * gz) / gNorm
                // Horizontal acceleration helps reject hard braking / fast acceleration false positives
                val linNormSq = lx * lx + ly * ly + lz * lz
                val horizSq = (linNormSq - aVert * aVert).coerceAtLeast(0f)
                val aHoriz = sqrt(horizSq)

                processVerticalSample(nowMs, aVert, aHoriz)
            }
        }
    }

    private fun processVerticalSample(nowMs: Long, aVert: Float, aHoriz: Float) {
        val (speedKmh, accuracyM, hasFix) = speedAndAccuracyProvider()
        // Never detect when stopped, walking, holding phone in hand, or without decent GPS fix
        if (!hasFix || speedKmh < 10f || speedKmh > 125f || accuracyM > 40f) {
            pendingKind = null
            return
        }

        // Update noise floor only on mild samples so real bumps don't inflate it
        val absV = abs(aVert)
        if (absV < 3.2f) {
            noiseRmsSq = 0.94f * noiseRmsSq + 0.06f * (aVert * aVert)
        }
        val noiseRms = sqrt(noiseRmsSq).coerceIn(0.45f, 2.2f)

        // Cooldown prevents double-logging a single wide speed hump
        if (nowMs - lastDetectMs < 3500L) {
            pendingKind = null
            return
        }

        // Reject pure horizontal events (hard braking, cornering, mount knock sideways)
        val isMostlyHorizontal = aHoriz > 5.5f && aHoriz > absV * 1.4f

        val pKind = pendingKind
        if (pKind != null) {
            val dt = nowMs - pendingPeakMs
            if (dt > 450L) {
                pendingKind = null
            } else {
                val gyroOk = !hasGyro || (nowMs - lastGyroMs > 400L) || pendingGyroSeen >= 0.45f || abs(pendingPeak) >= 6.8f
                when (pKind) {
                    HazardType.BUMP -> {
                        // Speed bump wave: upward impulse followed by downward drop/settle
                        if (aVert < -1.8f && gyroOk) {
                            lastDetectMs = nowMs
                            pendingKind = null
                            onHazardDetected(HazardType.BUMP, abs(pendingPeak), speedKmh)
                            return
                        }
                        if (aVert > pendingPeak) pendingPeak = aVert
                    }
                    HazardType.POTHOLE -> {
                        // Deep pothole wave (inverted): sharp drop followed by strong upward rebound
                        if (aVert > 2.4f && gyroOk) {
                            lastDetectMs = nowMs
                            pendingKind = null
                            onHazardDetected(HazardType.POTHOLE, abs(pendingPeak), speedKmh)
                            return
                        }
                        if (aVert < pendingPeak) pendingPeak = aVert
                    }
                }
                return
            }
        }

        if (isMostlyHorizontal) return

        // Slightly tighter thresholds at lower city speed (10-25 km/h), scaled by rider's sensitivity slider
        val speedFactor = if (speedKmh < 22f) 0.92f else 1.04f
        val sens = sensitivityScale
        val bumpThresh = (4.2f.coerceAtLeast(noiseRms * 2.8f)) * speedFactor * sens
        val potholeThresh = (4.8f.coerceAtLeast(noiseRms * 3.1f)) * speedFactor * sens

        val gyroNow = if (nowMs - lastGyroMs <= 250L) lastGyroMag else 0f
        if (aVert >= bumpThresh) {
            pendingKind = HazardType.BUMP
            pendingPeak = aVert
            pendingPeakMs = nowMs
            pendingGyroSeen = gyroNow
        } else if (aVert <= -potholeThresh) {
            pendingKind = HazardType.POTHOLE
            pendingPeak = aVert
            pendingPeakMs = nowMs
            pendingGyroSeen = gyroNow
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
