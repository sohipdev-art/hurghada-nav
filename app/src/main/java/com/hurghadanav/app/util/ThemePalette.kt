package com.hurghadanav.app.util

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import java.util.Calendar

enum class ThemeMode(val prefValue: String, val labelAr: String) {
    AUTO("auto", "تلقائي"),
    DAY("day", "نهار"),
    NIGHT("night", "ليل");

    companion object {
        fun fromPref(raw: String?): ThemeMode = when (raw) {
            "day" -> DAY
            "night" -> NIGHT
            else -> AUTO
        }
    }
}

data class IndustrialPalette(
    val isDay: Boolean,
    val bg: Int,
    val surface: Int,
    val surfaceElev: Int,
    val border: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val go: Int,
    val goBg: Int,
    val warn: Int,
    val warnBg: Int,
    val danger: Int,
    val dangerBg: Int,
    // Map-specific high-contrast tokens
    val mapLand: Int,
    val mapSea: Int,
    val mapShore: Int,
    val roadCasing: Int,
    val roadPrimary: Int,
    val roadPrimaryEdge: Int,
    val roadSecondary: Int,
    val roadTertiary: Int,
    val roadResidential: Int,
    val roadService: Int,
    val routeCasing: Int,
    val routeFill: Int,
    val routeCore: Int,
    val streetText: Int,
    val streetHalo: Int,
    val districtText: Int,
    val poiLabel: Int,
    val poiMinorLabel: Int
) {
    fun panelBg(radiusPx: Float, strokePx: Int = 2, bgColor: Int = surface, borderColor: Int = border): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(bgColor)
            if (strokePx > 0) setStroke(strokePx, borderColor)
        }

    companion object {
        fun isDayNow(mode: ThemeMode): Boolean = when (mode) {
            ThemeMode.DAY -> true
            ThemeMode.NIGHT -> false
            ThemeMode.AUTO -> {
                val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                h in 6..17
            }
        }

        val NIGHT = IndustrialPalette(
            isDay = false,
            bg = Color.parseColor("#0A0D10"),
            surface = Color.parseColor("#13171C"),
            surfaceElev = Color.parseColor("#1C222A"),
            border = Color.parseColor("#2E3742"),
            textPrimary = Color.parseColor("#F4F6F8"),
            textSecondary = Color.parseColor("#8F9BA8"),
            accent = Color.parseColor("#2B8CFF"),
            onAccent = Color.parseColor("#FFFFFF"),
            go = Color.parseColor("#22C55E"),
            goBg = Color.parseColor("#102418"),
            warn = Color.parseColor("#F59E0B"),
            warnBg = Color.parseColor("#2B1F09"),
            danger = Color.parseColor("#EF4444"),
            dangerBg = Color.parseColor("#2B1214"),
            mapLand = Color.parseColor("#0B0E12"),
            mapSea = Color.parseColor("#0B1F30"),
            mapShore = Color.parseColor("#225178"),
            roadCasing = Color.parseColor("#050709"),
            roadPrimary = Color.parseColor("#6B7C8F"),
            roadPrimaryEdge = Color.parseColor("#3B4754"),
            roadSecondary = Color.parseColor("#4B5968"),
            roadTertiary = Color.parseColor("#36414E"),
            roadResidential = Color.parseColor("#232B34"),
            roadService = Color.parseColor("#1A2027"),
            routeCasing = Color.parseColor("#0A2C5C"),
            routeFill = Color.parseColor("#2B8CFF"),
            routeCore = Color.parseColor("#D8EBFF"),
            streetText = Color.parseColor("#E2E8F0"),
            streetHalo = Color.parseColor("#EE0A0D10"),
            districtText = Color.parseColor("#94A3B8"),
            poiLabel = Color.parseColor("#CBD5E1"),
            poiMinorLabel = Color.parseColor("#7D8A97")
        )

        val DAY = IndustrialPalette(
            isDay = true,
            bg = Color.parseColor("#E4E8ED"),
            surface = Color.parseColor("#FFFFFF"),
            surfaceElev = Color.parseColor("#F1F4F8"),
            border = Color.parseColor("#AEBAC7"),
            textPrimary = Color.parseColor("#0B1015"),
            textSecondary = Color.parseColor("#475569"),
            accent = Color.parseColor("#1D4ED8"),
            onAccent = Color.parseColor("#FFFFFF"),
            go = Color.parseColor("#15803D"),
            goBg = Color.parseColor("#DCFCE7"),
            warn = Color.parseColor("#B45309"),
            warnBg = Color.parseColor("#FEF3C7"),
            danger = Color.parseColor("#DC2626"),
            dangerBg = Color.parseColor("#FEE2E2"),
            mapLand = Color.parseColor("#ECE8E1"),
            mapSea = Color.parseColor("#A7CBE6"),
            mapShore = Color.parseColor("#5C94C0"),
            roadCasing = Color.parseColor("#9AA6B4"),
            roadPrimary = Color.parseColor("#F6C468"),
            roadPrimaryEdge = Color.parseColor("#8A621C"),
            roadSecondary = Color.parseColor("#FFFFFF"),
            roadTertiary = Color.parseColor("#FFFFFF"),
            roadResidential = Color.parseColor("#F8FAFC"),
            roadService = Color.parseColor("#E2E7EE"),
            routeCasing = Color.parseColor("#0F2A75"),
            routeFill = Color.parseColor("#1D4ED8"),
            routeCore = Color.parseColor("#E0ECFF"),
            streetText = Color.parseColor("#0F172A"),
            streetHalo = Color.parseColor("#F2FFFFFF"),
            districtText = Color.parseColor("#334155"),
            poiLabel = Color.parseColor("#1E293B"),
            poiMinorLabel = Color.parseColor("#475569")
        )

        fun forMode(mode: ThemeMode): IndustrialPalette = if (isDayNow(mode)) DAY else NIGHT
    }
}
