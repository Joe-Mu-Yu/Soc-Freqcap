// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import java.util.Locale
import kotlin.math.abs

/** The daemon uses kHz for CPU policies and Hz for the legacy GPU export. */
internal enum class FrequencyKind { CPU, GPU }

internal data class FrequencyChoice(
    val native: Long,
    val percent: Int,
    val fromTable: Boolean = true
)

internal data class FrequencyDomain(
    val kind: FrequencyKind,
    val id: String,
    val configKey: String,
    val title: String,
    val maxNative: Long,
    val points: List<Long>,
    val sharedCores: List<Int> = emptyList()
) {
    val unit: String get() = if (kind == FrequencyKind.CPU) "kHz" else "Hz"
    val maxMHz: String get() = formatFrequencyMHz(maxNative, kind)
}

internal data class GpuReadback(
    val requestedHz: Long?,
    val targetHz: Long?,
    val actualHz: Long?,
    val backend: Int?,
    val pending: Boolean,
    val result: String,
    val competitor: Boolean
) {
    val hasEvidence: Boolean get() = actualHz != null
    /** Legacy gpu_cap has no ownership/result proof and is intentionally not confirmed. */
    val confirmed: Boolean
        get() = !pending && actualHz != null && targetHz == actualHz && result == "matched"
    val mismatch: Boolean
        get() = targetHz != null && actualHz != null && targetHz != actualHz
}

private val gpuResults = setOf(
    "matched", "limited", "locked", "pending", "unconfirmed", "rejected", "inactive"
)

internal fun gpuResultLabel(result: String): String = when (result) {
    "matched" -> "已匹配"
    "limited" -> "受限"
    "locked" -> "已锁定"
    "pending" -> "等待读回"
    "rejected" -> "已拒绝"
    "inactive" -> "未运行"
    else -> "未确认"
}

private fun positiveLong(text: String?): Long? = text?.trim()?.takeIf {
    it.matches(Regex("[1-9][0-9]{0,18}"))
}?.toLongOrNull()?.takeIf { it > 0L }

private fun parseGpuCap(raw: String?, maxHz: Long?): List<Long>? {
    val p = raw?.split(',') ?: return null
    if (p.size != 5) return null
    if (p[3] !in listOf("0", "1", "2", "3") || p[4] !in listOf("0", "1")) return null
    val n = p.take(3).map { positiveLong(it) ?: return null } + listOf(p[3].toLong(),p[4].toLong())
    if (maxHz != null && maxHz > 0L && n.take(3).any { it > maxHz }) return null
    return n
}

/**
 * Parse exactly the frequency values exported by the daemon. Invalid tokens are
 * rejected as a table rather than silently dropped: a partial table is not safe
 * evidence for a precise point selection.
 */
internal fun frequencyTable(raw: String?, maxNative: Long, kind: FrequencyKind): List<Long> {
    if (raw.isNullOrBlank() || maxNative <= 0L) return emptyList()
    val tokens = raw.trim().split(Regex("\\s+"))
    if (tokens.isEmpty() || tokens.size > 512) return emptyList()
    val values = tokens.map {
        positiveLong(it) ?: return emptyList()
    }
    if (values.any { it > maxNative }) return emptyList()
    // A GPU table is normalized to Hz by the daemon; CPU is already kHz.
    // Keeping the branch explicit prevents a future MHz export from being
    // accidentally accepted as a CPU point.
    val minimum=if (kind == FrequencyKind.CPU) 1_000L else 1_000_000L
    if (values.any { it < minimum }) return emptyList()
    return values.distinct().sorted()
}

private fun nearestPoint(points: List<Long>, want: Long): Long? = points.minWithOrNull(
    compareBy<Long>({ abs(it - want) }, { it })
)

/** Mirrors fixed_snap(..., kind=0): nearest available CPU point, lower on ties. */
internal fun cpuFrequencyForPercent(maxKHz: Long, points: List<Long>, percent: Int): Long? {
    if (maxKHz <= 0L || percent !in 1..100 || points.isEmpty()) return null
    if (percent == 100) return maxKHz
    val want = maxKHz * percent / 100L
    val candidates = points.filter { it > 0L }
    if (candidates.isEmpty()) return null
    val nearest = candidates.minWithOrNull(compareBy<Long>({ abs(it - want) }, { it }))
    return nearest
}

/** Mirrors gpu_snap(): highest real GPU point not above the percentage request. */
internal fun gpuFrequencyForPercent(maxHz: Long, points: List<Long>, percent: Int): Long? {
    if (maxHz <= 0L || percent !in 1..100 || points.isEmpty()) return null
    val want = maxHz * percent / 100L
    return points.filter { it <= want }.maxOrNull() ?: points.minOrNull()
}

private fun representativePercent(
    maxNative: Long,
    point: Long,
    kind: FrequencyKind,
    points: List<Long>
): Int? {
    val matches = (1..100).filter { p ->
        val got = if (kind == FrequencyKind.CPU) {
            cpuFrequencyForPercent(maxNative, points, p)
        } else {
            gpuFrequencyForPercent(maxNative, points, p)
        }
        got == point
    }
    if (matches.isEmpty()) return null
    // Prefer the percentage nearest to the point's normalized position. This
    // keeps a selected OPP intuitive while remaining an exact daemon mapping.
    val ideal = point.toDouble() * 100.0 / maxNative.toDouble()
    return matches.minWithOrNull(compareBy<Int>({ abs(it - ideal) }, { it }))
}

/**
 * Only returns points that an integer 1..100 percentage can really reach.
 * An unrepresentable OPP is deliberately omitted instead of being presented as
 * an exact promise. CPU 100% is a daemon special case and may be a hardware
 * maximum outside the exported table, so it is marked separately.
 */
internal fun mappableFrequencyChoices(
    maxNative: Long,
    points: List<Long>,
    kind: FrequencyKind
): List<FrequencyChoice> {
    if (maxNative <= 0L) return emptyList()
    val clean = points.filter { it in 1..maxNative }.distinct().sorted()
    if (clean.isEmpty()) return emptyList()
    val choices = clean.mapNotNull { point ->
        representativePercent(maxNative, point, kind, clean)?.let {
            FrequencyChoice(point, it, fromTable = true)
        }
    }.toMutableList()
    if (kind == FrequencyKind.CPU && maxNative !in clean && cpuFrequencyForPercent(maxNative, clean, 100) == maxNative) {
        choices += FrequencyChoice(maxNative, 100, fromTable = false)
    }
    return choices.distinctBy { it.native }.sortedBy { it.native }
}

internal fun adjacentChoices(
    choices: List<FrequencyChoice>,
    current: Long?,
    direction: Int
): FrequencyChoice? {
    if (direction !in -1..1 || direction == 0 || choices.isEmpty()) return null
    val sorted = choices.sortedBy { it.native }
    val index = current?.let { c ->
        sorted.indexOfFirst { it.native == c }.takeIf { it >= 0 }
            ?: sorted.indexOfFirst { it.native >= c }.takeIf { it >= 0 }
            ?: sorted.lastIndex
    } ?: if (direction < 0) sorted.lastIndex + 1 else -1
    val next = index + direction
    return sorted.getOrNull(next)
}

internal fun formatFrequencyMHz(native: Long, kind: FrequencyKind): String {
    if (native <= 0L) return "—"
    val mhz = if (kind == FrequencyKind.CPU) native / 1000.0 else native / 1_000_000.0
    return if (mhz == mhz.toLong().toDouble()) {
        String.format(Locale.ROOT, "%.0f", mhz)
    } else {
        String.format(Locale.ROOT, "%.1f", mhz)
    }
}

internal fun parseSharedCores(raw: String?): List<Int> {
    if (raw.isNullOrBlank()) return emptyList()
    val out = linkedSetOf<Int>()
    for (part in raw.split(',')) {
        val token = part.trim()
        if (token.isEmpty()) return emptyList()
        val range = token.split('-')
        when (range.size) {
            1 -> range[0].toIntOrNull()?.takeIf { it in 0..63 }?.let(out::add)
                ?: return emptyList()
            2 -> {
                val first = range[0].toIntOrNull()
                val last = range[1].toIntOrNull()
                if (first == null || last == null || first !in 0..63 || last !in first..63) return emptyList()
                for (core in first..last) out += core
            }
            else -> return emptyList()
        }
    }
    return out.toList()
}

private fun cpuTitle(key: String): String = when (key) {
    "CPU_PCT_BIG" -> "超大核"
    "CPU_PCT_MID2" -> "次大核"
    "CPU_PCT_MID" -> "中核"
    "CPU_PCT_LITTLE" -> "小核"
    else -> "CPU"
}

/** Build only from cpukey_<number>; no synthetic MID or guessed cluster. */
internal fun Fields.frequencyDomains(): List<FrequencyDomain> {
    val cpu = keys.filter { it.matches(Regex("cpukey_[0-9]+")) }
        .mapNotNull { key ->
            val id = key.substringAfter('_')
            val configKey = get(key)?.takeIf { it.matches(Regex("CPU_PCT_(BIG|MID2|MID|LITTLE)")) }
                ?: return@mapNotNull null
            val max = number("cpu_$id")
            if (max <= 0L) return@mapNotNull null
            FrequencyDomain(
                kind = FrequencyKind.CPU,
                id = id,
                configKey = configKey,
                title = cpuTitle(configKey),
                maxNative = max,
                points = frequencyTable(get("policyfreq_$id"), max, FrequencyKind.CPU),
                sharedCores = parseSharedCores(get("coretier_$configKey"))
            )
        }.sortedBy { it.id.toIntOrNull() ?: Int.MAX_VALUE }
    val gpuMax = number("gpu_max")
    val gpu = if (gpuMax > 0L) listOf(
        FrequencyDomain(
            kind = FrequencyKind.GPU,
            id = "gpu",
            configKey = "GPU_PCT",
            title = "GPU",
            maxNative = gpuMax,
            points = frequencyTable(get("gpufreq"), gpuMax, FrequencyKind.GPU)
        )
    ) else emptyList()
    return cpu + gpu
}

internal fun Fields.gpuReadback(): GpuReadback {
    val max = number("gpu_max").takeIf { it > 0L }
    val row = parseGpuCap(get("gpu_cap"), max)
    val explicit = get("gpu_result")?.takeIf { it in gpuResults }
    val pending = row?.getOrNull(4) == 1L || get("gpu_result") == "pending"
    val competitor = get("gpu_competitor") == "1"
    val inactive = !running() || get("state")!="normal" || get("screen") in setOf("off","deep") || get("handoff_pending")=="1"
    val result = when {
        inactive -> "inactive"
        pending -> "pending"
        explicit=="locked" || explicit=="rejected" -> explicit
        row == null -> "unconfirmed"
        explicit=="matched" && row[1]!=row[2] -> "unconfirmed"
        explicit != null -> explicit
        // Legacy status has no ownership/verification proof. Do not infer a
        // match from a target row and never substitute gpu_max for actual.
        else -> "unconfirmed"
    }
    return GpuReadback(
        requestedHz = row?.getOrNull(0),
        targetHz = row?.getOrNull(1),
        actualHz = row?.getOrNull(2),
        backend = row?.getOrNull(3)?.toInt(),
        pending = pending,
        result = result,
        competitor = competitor
    )
}

internal fun GpuReadback.displaySummary(): String {
    fun mhz(v: Long?) = v?.let { formatFrequencyMHz(it, FrequencyKind.GPU) } ?: "未知"
    val core = when {
        requestedHz != null && targetHz != null && actualHz != null ->
            "请求 ${mhz(requestedHz)} · 目标 ${mhz(targetHz)} · 实际 ${mhz(actualHz)} MHz"
        actualHz != null -> "实际 ${mhz(actualHz)} MHz"
        else -> "实际未知"
    }
    return "$core · ${gpuResultLabel(result)}"
}
