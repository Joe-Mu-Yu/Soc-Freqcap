// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale

internal fun strengthLimits(intensity:Int,preset:Fields,base:Fields,s:Fields):Fields {
    require(intensity in 30..100)
    val out=linkedMapOf("PERF_STRENGTH" to intensity.toString())
    val present=s.filterKeys{it.matches(Regex("cpukey_[0-9]+"))}.values.toSet()
    for (slot in listOf("big","mid2","mid","little","gpu")) {
        val k=if(slot=="gpu") "GPU_PCT" else "CPU_PCT_${slot.uppercase()}"
        if(k !in base || slot!="gpu" && present.isNotEmpty() && k !in present)continue
        val bal=preset["bal_$slot"]?.toIntOrNull() ?: base[k]?.toIntOrNull() ?: continue
        val sav=preset["sav_$slot"]?.toIntOrNull() ?: (bal*.78).roundToInt().coerceAtLeast(1)
        check(bal in 1..100 && sav in 1..100){"预设超出范围，请刷新后重试"}
        val n=if(intensity<=60) sav+(bal-sav)*(intensity-30)/30.0 else bal+(100-bal)*(intensity-60)/40.0
        out[k]=n.roundToInt().coerceIn(1,100).toString()
    }
    check(out.size>1){"没有可编辑的频率域"}
    return out
}
internal fun tableStep(max:Long,table:String?,percent:Int,down:Boolean):Long? {
    if(percent !in 1..100 || max !in 1..100000000000L)return null
    if(percent==100)return max
    val request=max*percent/100
    val points=table?.trim()?.split(Regex("\\s+"))?.mapNotNull{it.toLongOrNull()?.takeIf{n->n in 1..max}}?.sorted().orEmpty()
    if(points.isEmpty())return null
    return if(down)points.lastOrNull { it<=request }?:points.first() else points.minByOrNull{abs(it-request)}
}
internal fun Fields.capHint(key:String,percent:Int):String {
    val gpu=key=="GPU_PCT"
    val index=entries.firstOrNull{it.key.startsWith("cpukey_")&&it.value==key}?.key?.substringAfter('_')
    val max=number(if(gpu)"gpu_max" else "cpu_$index")
    val step=tableStep(max,get(if(gpu)"gpufreq" else "policyfreq_$index"),percent,gpu)
    if(max<=0 || percent !in 1..100)return "未读到可用频点"
    val div=if(gpu)1e6 else 1000.0
    val value=step?:max*percent/100
    return String.format(Locale.ROOT,"峰值 %.0f → %s%.0f MHz",max/div,if(step==null)"约 " else "",value/div)
}
