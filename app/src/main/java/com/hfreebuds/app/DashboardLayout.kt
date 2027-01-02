package com.hfreebuds.app

/** Keep label and value readable without another measurement or layout animation. */
internal fun useSingleDashboardColumn(widthDp: Float, fontScale: Float): Boolean =
    widthDp < 360f || fontScale >= 1.3f

internal const val LOW_BATTERY_PERCENT = 20

/** Low and not on charge: the only state worth a warning color. */
internal fun batteryIsLow(level: Int?, charging: Boolean) = level != null && level <= LOW_BATTERY_PERCENT && !charging

/** Show unknown, charging and low battery independently; never present unknown as zero. */
internal fun dashboardBatteryText(level: Int?, charging: Boolean): String =
    (level?.let { "$it%" } ?: "—") + when {
        charging -> " · Charging"
        batteryIsLow(level, charging) -> " · Low"
        else -> ""
    }

/** Bound the new accessibility set-progress action to the existing -6..6 dB gain. */
internal fun accessibleEqGain(value: Float): Int? =
    if (value.isFinite()) Math.round(value).coerceIn(-6, 6) else null
