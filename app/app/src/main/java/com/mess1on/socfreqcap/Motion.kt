// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import kotlin.math.abs

/** The user's switch and the system animation scale are independent vetoes. */
internal object CalmMotion {
    const val PAGE_MS = 110L
    const val DOCK_MS = 145L
    const val REFRESH_MS = 115L
    const val DETAIL_ALPHA = .94f
    const val TAP_ALPHA = .74f

    fun allowed(preference: Boolean, systemEnabled: Boolean) = preference && systemEnabled
    fun startAlpha(enabled: Boolean, navigating: Boolean, primary: Boolean): Float =
        if (enabled && navigating && !primary) DETAIL_ALPHA else 1f

    fun dragStarts(dx: Float, dy: Float, slop: Int) =
        abs(dx) > slop && abs(dx) > abs(dy) * 1.2f
}

/** Fixed-position highlights: tapping 0 -> 3 must never briefly light 1 or 2.
 * At most four weights are blended; retargeting samples the last rendered weights.
 * Tracking a finger is direct manipulation, never an inertial animation. */
internal class DockBlend(val count: Int, initial: Int = 0) {
    init { require(count >= 2 && initial in 0 until count) }
    private val current = FloatArray(count).apply { this[initial] = 1f }
    private val origin = FloatArray(count)
    var target = initial
        private set
    var tracking = false
        private set
    private var lastFraction = 1f
    operator fun get(index: Int): Float = current[index]

    fun begin(index: Int, smooth: Boolean): Boolean {
        require(index in current.indices)
        target = index
        tracking = false
        if (!smooth || current[index] >= .9999f) {
            snap(index)
            return false
        }
        current.copyInto(origin)
        lastFraction = 0f
        return true
    }
    fun snap(index: Int) {
        require(index in current.indices)
        target = index
        tracking = false
        lastFraction = 1f
        current.fill(0f);current[index] = 1f
    }
    fun frame(progress: Float) {
        if (tracking || lastFraction >= 1f || !progress.isFinite()) return
        val f = progress.coerceIn(lastFraction, 1f)
        lastFraction = f
        for (i in current.indices) current[i] = origin[i] * (1f - f) + if (i == target) f else 0f
    }
    fun track(slot: Float) {
        if (!slot.isFinite()) return
        tracking = true
        val position = slot.coerceIn(0f, current.lastIndex.toFloat())
        for (i in current.indices) current[i] = (1f - abs(position - i)).coerceAtLeast(0f)
    }
}

/** Carry a requested position across a second render before the first layout pass.
 * It is consumed once by ScrollView.onLayout, not posted after a frame has been drawn. */
internal class ScrollAnchor {
    private var pending: Int? = null
    fun position(actual: Int) = pending ?: actual.coerceAtLeast(0)
    fun request(y: Int) { pending = y.coerceAtLeast(0) }
    fun consume(maxY: Int): Int? {
        val y = pending ?: return null
        pending = null
        return y.coerceAtMost(maxY.coerceAtLeast(0))
    }
}
