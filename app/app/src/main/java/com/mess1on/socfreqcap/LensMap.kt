// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One geometry per Dock. The backing pixels are still sampled live, not cached. */
internal class LensMap {
    private var width = 0
    private var height = 0
    private var nx = 0
    private var ny = 0
    private var ratio = 0f
    private var offsets = IntArray(0)

    fun update(w:Int, h:Int, x:Int, y:Int, scale:Float):Boolean {
        require(w>0 && h>0 && x>0 && y>0 && x<=Int.MAX_VALUE/y && scale>0 && scale.isFinite())
        if (width==w && height==h && nx==x && ny==y && ratio==scale) return false
        val map=IntArray(x*y)
        val radius=h*.5f*scale
        val cy=y*.5f
        val mid=x*.5f
        val half=(w-h).coerceAtLeast(0)*.5f*scale
        for(j in 0 until y) for(i in 0 until x){
            val dx=i-i.toFloat().coerceIn(mid-half,mid+half)
            val dy=j-cy
            val d=sqrt(dx*dx+dy*dy)
            val t=((d-radius+7f)/7f).coerceIn(0f,1f)
            val k=t*t*4f/max(1f,d)
            val u=(i-k*dx).roundToInt().coerceIn(0,x-1)
            val v=(j-k*dy).roundToInt().coerceIn(0,y-1)
            map[j*x+i]=v*x+u
        }
        width=w;height=h;nx=x;ny=y;ratio=scale;offsets=map
        return true
    }

    fun copy(input:IntArray, output:IntArray) {
        val table=offsets
        require(input!==output && table.isNotEmpty() && input.size==table.size && output.size==table.size)
        for (i in table.indices) output[i]=input[table[i]]
    }
}
