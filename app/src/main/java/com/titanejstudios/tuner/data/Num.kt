package com.titanejstudios.tuner.data

/**
 * Reads a number like "7.5" or "6,8" without Kotlin's toDoubleOrNull, which runs a regex check
 * first: on Android each one leaves a little native memory behind until the next clean-up, and
 * sorting thousands of films did it thousands of times (Sentry FLICKER-D/E).
 */
object Num {
    fun parse(raw: String?): Double? {
        val s = raw?.trim()?.replace(',', '.') ?: return null
        if (s.isEmpty() || s.length > 24) return null
        for (c in s) if (!(c.isDigit() || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E')) return null
        return try {
            java.lang.Double.parseDouble(s).takeIf { !it.isNaN() && !it.isInfinite() }
        } catch (e: NumberFormatException) {
            null
        }
    }
}
