package com.pocketmod.app.editor

import androidx.compose.runtime.Immutable
import java.util.Locale

enum class UsageBucket(val label: String) {
    DAILY("Today"),
    WEEKLY("Week"),
    MONTHLY("Month"),
    YEARLY("Year")
}

@Immutable
data class SystemUsageEntry(
    val packageName: String,
    val totalTimeMs: Long,
    val lastTimeUsed: String
)

@Immutable
data class SystemUsageSnapshot(
    val buckets: Map<UsageBucket, List<SystemUsageEntry>>,
    val timeRanges: Map<UsageBucket, String>
)

object UsageStatsParser {

    private val pkgRegex = Regex("package=([^\\s]+)")
    private val totalTimeQuotedRegex = Regex("(?:totalTimeUsed|totalTimeInForeground|totalTime)=\"([^\"]+)\"")
    private val totalTimeRawRegex = Regex("(?:totalTimeUsed|totalTimeInForeground|totalTime)=([^\\s\"]+)")
    private val lastTimeQuotedRegex = Regex("lastTime(?:Used)?=\"([^\"]+)\"")
    private val timeRangeRegex = Regex("timeRange=\"([^\"]+)\"")

    fun parse(rawDump: String): SystemUsageSnapshot {
        val bucketMaps = UsageBucket.entries.associateWith { LinkedHashMap<String, SystemUsageEntry>() }
        val ranges = HashMap<UsageBucket, String>()

        var currentBucket: UsageBucket? = null

        for (rawLine in rawDump.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("In-memory daily", ignoreCase = true) -> {
                    currentBucket = UsageBucket.DAILY
                    continue
                }
                line.startsWith("In-memory weekly", ignoreCase = true) -> {
                    currentBucket = UsageBucket.WEEKLY
                    continue
                }
                line.startsWith("In-memory monthly", ignoreCase = true) -> {
                    currentBucket = UsageBucket.MONTHLY
                    continue
                }
                line.startsWith("In-memory yearly", ignoreCase = true) -> {
                    currentBucket = UsageBucket.YEARLY
                    continue
                }
            }

            val bucket = currentBucket ?: continue

            if (line.startsWith("timeRange=", ignoreCase = true)) {
                timeRangeRegex.find(line)?.groupValues?.getOrNull(1)?.let { tr ->
                    if (!ranges.containsKey(bucket)) ranges[bucket] = tr
                }
                continue
            }

            if (!line.startsWith("package=")) continue

            val pkg = pkgRegex.find(line)?.groupValues?.getOrNull(1) ?: continue
            val totalStr = totalTimeQuotedRegex.find(line)?.groupValues?.getOrNull(1)
                ?: totalTimeRawRegex.find(line)?.groupValues?.getOrNull(1)
                ?: "0"
            val totalMs = parseDurationMs(totalStr)
            val lastTime = lastTimeQuotedRegex.find(line)?.groupValues?.getOrNull(1) ?: ""

            val map = bucketMaps[bucket] ?: continue
            val existing = map[pkg]
            if (existing == null || totalMs > existing.totalTimeMs) {
                map[pkg] = SystemUsageEntry(
                    packageName = pkg,
                    totalTimeMs = totalMs,
                    lastTimeUsed = lastTime.ifBlank { existing?.lastTimeUsed.orEmpty() }
                )
            }
        }

        val sortedBuckets = bucketMaps.mapValues { (_, map) ->
            map.values.sortedByDescending { it.totalTimeMs }
        }
        return SystemUsageSnapshot(buckets = sortedBuckets, timeRanges = ranges)
    }

    fun parseDurationMs(raw: String): Long {
        val s = raw.trim()
        if (s.isEmpty() || s == "0") return 0L

        // Plain integer milliseconds (some builds print raw ms)
        s.toLongOrNull()?.let { return it.coerceAtLeast(0L) }

        // Colon-separated formats like "12:34", "1:02:03", "2d 04:10:05" or "2d 04:10"
        if (s.contains(':')) {
            var days = 0L
            var rest = s
            val dayMatch = Regex("""^(\d+)\s*d(?:ays?)?\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(rest)
            if (dayMatch != null) {
                days = dayMatch.groupValues[1].toLongOrNull() ?: 0L
                rest = dayMatch.groupValues[2].trim()
            }
            val parts = rest.split(':')
            val secPart = parts.lastOrNull()?.substringBefore('.')?.toLongOrNull() ?: 0L
            val msPart = parts.lastOrNull()?.substringAfter('.', "")?.padEnd(3, '0')?.take(3)?.toLongOrNull() ?: 0L
            return when (parts.size) {
                2 -> {
                    val m = parts[0].toLongOrNull() ?: 0L
                    (((days * 24L * 60L) + m) * 60L + secPart) * 1000L + msPart
                }
                3 -> {
                    val h = parts[0].toLongOrNull() ?: 0L
                    val m = parts[1].toLongOrNull() ?: 0L
                    ((((days * 24L) + h) * 60L + m) * 60L + secPart) * 1000L + msPart
                }
                4 -> {
                    val d = parts[0].toLongOrNull() ?: 0L
                    val h = parts[1].toLongOrNull() ?: 0L
                    val m = parts[2].toLongOrNull() ?: 0L
                    ((((d * 24L) + h) * 60L + m) * 60L + secPart) * 1000L + msPart
                }
                else -> 0L
            }
        }

        // Tokenized Android durations like "+2m36s772ms" or "1h 12m 5s"
        var totalMs = 0L
        val tokenRegex = Regex("""(\d+)\s*(ms|d|h|m|s)""", RegexOption.IGNORE_CASE)
        for (m in tokenRegex.findAll(s)) {
            val amount = m.groupValues[1].toLongOrNull() ?: continue
            when (m.groupValues[2].lowercase(Locale.US)) {
                "d" -> totalMs += amount * 86_400_000L
                "h" -> totalMs += amount * 3_600_000L
                "m" -> totalMs += amount * 60_000L
                "s" -> totalMs += amount * 1_000L
                "ms" -> totalMs += amount
            }
        }
        return totalMs
    }

    fun formatMsReadable(totalMs: Long): String {
        val clamped = totalMs.coerceAtLeast(0L)
        val totalSec = clamped / 1000L
        if (totalSec == 0L) {
            return if (clamped > 0L) "<1s" else "0s"
        }
        val days = totalSec / 86_400L
        val hours = (totalSec % 86_400L) / 3_600L
        val minutes = (totalSec % 3_600L) / 60L
        val seconds = totalSec % 60L
        val parts = mutableListOf<String>()
        if (days > 0L) parts += "${days}d"
        if (hours > 0L) parts += "${hours}h"
        if (minutes > 0L) parts += "${minutes}m"
        if (seconds > 0L || parts.isEmpty()) parts += "${seconds}s"
        return parts.joinToString(" ")
    }
}
