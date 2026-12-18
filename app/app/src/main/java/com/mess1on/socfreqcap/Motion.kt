// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import kotlin.math.abs

/** Distances are in dp, never a percentage of a long page or of a tall sheet. */
internal enum class MotionLevel(
    val key:String,val title:String,val tabDp:Float,val detailDp:Float,val sheetDp:Float,
    val bodyMs:Long,val dockMs:Long,val stretchDp:Float,val initialAlpha:Float
){
    SOFT("soft","轻柔", 3f, 6f, 9f, 175L, 205L, 2f, .88f),
    BALANCED("balanced","均衡", 6f, 11f, 18f, 215L, 255L, 5f, .76f),
    LIVELY("lively","灵动", 9f, 16f, 26f, 250L, 300L, 8f, .69f);

    fun travelMs(slots:Float):Long = dockMs + ((abs(slots).coerceIn(1f,3f)-1f)*22).toLong()
    fun entrance(primary:Boolean,sign:Int):Float = sign.coerceIn(-1,1)*(if(primary)tabDp else detailDp)
    companion object {
        fun saved(key:String?)=entries.firstOrNull{it.key==key} ?: BALANCED
    }
}

/** Explicit app and system preferences both take priority over the chosen level. */
internal object FlowMotion {
    fun allowed(preference: Boolean, systemEnabled: Boolean) = preference && systemEnabled
    fun sign(delta:Int,rtl:Boolean) = delta.compareTo(0) * if(rtl) -1 else 1
    fun startAlpha(level:MotionLevel,enabled:Boolean,navigating:Boolean) =
        if(enabled && navigating)level.initialAlpha else 1f

    fun dragStarts(dx: Float, dy: Float, slop: Int) =
        abs(dx) > slop && abs(dx) > abs(dy) * 1.2f
}

/** Text colour mixes only at the endpoints. The weighted position below drives one
 * moving lens, not separate highlights. A redirect starts from the last rendered frame. */
internal class DockBlend(val count: Int, initial: Int = 0) {
    val position:Float get(){
        var x=0f
        for(i in current.indices)x+=current[i]*i
        return x.coerceIn(0f,current.lastIndex.toFloat())
    }
    private var previousStretch=0f
    private var distance=0f
    var stretch=0f
        private set
    fun center(centres:FloatArray):Float {
        require(centres.size==count)
        val u=position
        val a=u.toInt();val b=(a+1).coerceAtMost(count-1)
        return centres[a]+(centres[b]-centres[a])*(u-a)
    }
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
        previousStretch=stretch
        distance=abs(position-index).coerceAtMost(1f)
        current.copyInto(origin)
        lastFraction = 0f
        return true
    }
    fun snap(index: Int) {
        require(index in current.indices)
        target = index
        tracking = false
        lastFraction = 1f
        stretch=0f
        current.fill(0f);current[index] = 1f
    }
    fun frame(progress: Float) {
        if (tracking || lastFraction >= 1f || !progress.isFinite()) return
        val f = progress.coerceIn(lastFraction, 1f)
        lastFraction = f
        val pulse=4f*f*(1f-f)*distance
        val carry=previousStretch*(1f-f)
        stretch=carry+(1f-carry)*pulse
        for (i in current.indices) current[i] = origin[i] * (1f - f) + if (i == target) f else 0f
    }
    fun track(slot: Float) {
        if (!slot.isFinite()) return
        tracking = true
        stretch=0f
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
