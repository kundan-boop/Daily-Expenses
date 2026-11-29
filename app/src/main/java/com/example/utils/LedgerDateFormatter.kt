package com.example.utils

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared thread-safe date/time and currency formatters so customer lists,
 * transaction rows, and search helpers never allocate SimpleDateFormat or
 * NumberFormat objects per item during scroll or recomposition.
 */
object LedgerDateFormatter {

    private val formatterCache = ConcurrentHashMap<String, ThreadLocal<SimpleDateFormat>>()

    private fun threadLocalFormatter(
        pattern: String,
        locale: Locale,
        utc: Boolean = false
    ): SimpleDateFormat {
        val cacheKey = "${pattern}|${locale.toLanguageTag()}|$utc"
        val tl = formatterCache.getOrPut(cacheKey) {
            ThreadLocal.withInitial {
                SimpleDateFormat(pattern, locale).apply {
                    isLenient = false
                    if (utc) timeZone = TimeZone.getTimeZone("UTC")
                }
            }
        }
        return tl.get()!!
    }

    fun formatDateWithYear(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("dd MMM yyyy", locale).format(Date(timestamp))
    }

    fun formatDateUtc(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("dd MMM yyyy", locale, utc = true).format(Date(timestamp))
    }

    fun formatDateTimeWithYear(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("dd MMM yyyy, hh:mm a", locale).format(Date(timestamp))
    }

    /**
     * Customer list & activity summary format: e.g. "16 Nov 2026, 2:10 PM"
     */
    fun formatLastEntryDateTime(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("d MMM yyyy, h:mm a", locale).format(Date(timestamp))
    }

    fun formatTime12h(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("hh:mm a", locale).format(Date(timestamp))
    }

    fun formatIsoDate(timestamp: Long, locale: Locale = Locale.US): String {
        if (timestamp <= 0L) return ""
        return threadLocalFormatter("yyyy-MM-dd", locale).format(Date(timestamp))
    }

    fun formatCurrentMonthYearKey(nowMillis: Long = System.currentTimeMillis()): String {
        return threadLocalFormatter("yyyy-MM", Locale.US).format(Date(nowMillis))
    }

    fun formatReadableMonthYear(monthYearKey: String, locale: Locale = Locale.getDefault()): String {
        return try {
            val parsed = threadLocalFormatter("yyyy-MM", Locale.US).parse(monthYearKey)
            if (parsed != null) threadLocalFormatter("MMMM yyyy", locale).format(parsed) else monthYearKey
        } catch (_: Exception) {
            monthYearKey
        }
    }

    fun stepMonthYear(monthYearKey: String, deltaMonths: Int): String {
        return try {
            val parts = monthYearKey.split("-")
            if (parts.size != 2) return monthYearKey
            var year = parts[0].toInt()
            var monthZero = (parts[1].toInt() - 1) + deltaMonths
            while (monthZero < 0) {
                monthZero += 12
                year -= 1
            }
            while (monthZero >= 12) {
                monthZero -= 12
                year += 1
            }
            String.format(Locale.US, "%04d-%02d", year, monthZero + 1)
        } catch (_: Exception) {
            monthYearKey
        }
    }

    fun parseSearchDateToDayRange(rawQuery: String, locale: Locale = Locale.getDefault()): Pair<Long, Long>? {
        val clean = rawQuery.trim()
        if (clean.length < 6) return null
        val patterns = listOf("dd MMM yyyy", "d MMM yyyy", "dd/MM/yyyy", "dd-MM-yyyy", "yyyy-MM-dd")
        for (pattern in patterns) {
            val parsed = try {
                threadLocalFormatter(pattern, locale).parse(clean)
                    ?: threadLocalFormatter(pattern, Locale.US).parse(clean)
            } catch (_: Exception) {
                try {
                    threadLocalFormatter(pattern, Locale.US).parse(clean)
                } catch (_: Exception) {
                    null
                }
            }
            if (parsed != null) {
                val cal = Calendar.getInstance().apply {
                    time = parsed
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val start = cal.timeInMillis
                cal.add(Calendar.DAY_OF_YEAR, 1)
                val end = cal.timeInMillis
                return start to end
            }
        }
        return null
    }

    fun formatCompactRupee(amount: Double, includeSign: Boolean = false): String {
        val sign = if (includeSign) {
            when {
                amount > 0.005 -> "+"
                amount < -0.005 -> "-"
                else -> ""
            }
        } else if (amount < -0.005) "-" else ""
        val abs = kotlin.math.abs(amount)
        val body = when {
            abs >= 10_000_000.0 -> String.format(Locale.US, "%.1fCr", abs / 10_000_000.0).replace(".0Cr", "Cr")
            abs >= 100_000.0 -> String.format(Locale.US, "%.1fL", abs / 100_000.0).replace(".0L", "L")
            abs >= 1_000.0 -> String.format(Locale.US, "%.1fK", abs / 1_000.0).replace(".0K", "K")
            abs % 1.0 == 0.0 -> String.format(Locale.US, "%.0f", abs)
            else -> String.format(Locale.US, "%.1f", abs)
        }
        return "${sign}₹$body"
    }

    fun formatRelativeTimestamp(timestamp: Long, locale: Locale = Locale.getDefault()): String {
        if (timestamp <= 0L) return ""
        val now = Calendar.getInstance()
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        return if (now.get(Calendar.YEAR) == cal.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)
        ) {
            "Today at ${formatTime12h(timestamp, locale)}"
        } else {
            formatDateTimeWithYear(timestamp, locale)
        }
    }
}
