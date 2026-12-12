package com.vaulthome.app.caps

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Relative and absolute time text for caps values. Pure, so the clock and zone are parameters. */
object CapsTime {
    private val isoLike = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}")

    fun looksLikeDateTime(s: String) = isoLike.containsMatchIn(s)

    /** Epoch millis of an xsd:dateTime lexical value (offset or Z; no offset means UTC), or null. */
    fun parse(s: String): Long? {
        val t = s.trim()
        if (!looksLikeDateTime(t)) return null
        return runCatching { Instant.parse(t).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    /** "just now", "42 s ago", "3 min ago", "2 h ago", "5 d ago", "in 3 min"; a date beyond 60 days. */
    fun relative(thenMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val delta = nowMs - thenMs
        val abs = Math.abs(delta)
        val future = delta < 0
        val body = when {
            abs < 5_000L -> return "just now"
            abs < 60_000L -> "${abs / 1_000} s"
            abs < 3_600_000L -> "${abs / 60_000} min"
            abs < 86_400_000L -> "${abs / 3_600_000} h"
            abs < 60L * 86_400_000L -> "${abs / 86_400_000} d"
            else -> return absolute(thenMs, zone, withSeconds = false)
        }
        return if (future) "in $body" else "$body ago"
    }

    fun absolute(ms: Long, zone: ZoneId = ZoneId.systemDefault(), withSeconds: Boolean = true): String {
        val pattern = if (withSeconds) "yyyy-MM-dd HH:mm:ss z" else "yyyy-MM-dd HH:mm z"
        return DateTimeFormatter.ofPattern(pattern, Locale.ROOT).format(Instant.ofEpochMilli(ms).atZone(zone))
    }
}

object CapsNumbers {
    /** 1536 -> "1.5 KB"; for fields whose wire name ends in Bytes. */
    fun bytes(n: Long): String {
        if (n < 1024) return "$n B"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = n.toDouble()
        var i = -1
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(Locale.ROOT, "%.1f %s", v, units[i])
    }

    fun plain(d: Double): String = if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()
}
