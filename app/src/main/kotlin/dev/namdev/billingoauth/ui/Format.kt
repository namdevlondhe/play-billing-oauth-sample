package dev.namdev.billingoauth.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** "12 Dec 2026". Dates far in the future mean "unknown" (no backend to ask). */
fun formatDate(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String? =
    if (ms >= UNKNOWN_DATE) null else DateFormat.format(Instant.ofEpochMilli(ms).atZone(zone))

/** "0:42", "12:05", or "expired". */
fun formatCountdown(remainingMs: Long): String {
    if (remainingMs <= 0) return "expired"
    val seconds = remainingMs / MS_PER_S
    return "%d:%02d".format(Locale.ROOT, seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
}

private const val UNKNOWN_DATE = 4_102_444_800_000L // 2100-01-01
private const val MS_PER_S = 1_000L
private const val SECONDS_PER_MINUTE = 60L
