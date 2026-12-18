// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap
import org.junit.Assert.*
import org.junit.Test

class CapMathTest {
    private val base=mapOf("CPU_PCT_BIG" to "56","CPU_PCT_LITTLE" to "70","CPU_PCT_MID" to "71","GPU_PCT" to "61")
    private val p=mapOf("sav_big" to "52","sav_little" to "70","sav_gpu" to "40","bal_big" to "72","bal_little" to "80","bal_gpu" to "60")
    private val hw=mapOf("cpukey_0" to "CPU_PCT_LITTLE","cpukey_6" to "CPU_PCT_BIG")
    @Test fun onlyActiveClusters(){val r=strengthLimits(60,p,base,hw);assertFalse("CPU_PCT_MID" in r);assertEquals(4,r.size);assertEquals("72",r["CPU_PCT_BIG"])}
    @Test fun interpolation(){for((k,v) in mapOf(30 to 52,45 to 62,60 to 72,80 to 86,100 to 100))assertEquals(v.toString(),strengthLimits(k,p,base,hw)["CPU_PCT_BIG"])}
    @Test fun invalidInput(){assertTrue(runCatching{strengthLimits(29,p,base,hw)}.isFailure);assertTrue(runCatching{strengthLimits(60,p+("bal_big" to "122"),base,hw)}.isFailure)}
    @Test fun sameDistanceUsesLowerStep(){assertEquals(400L,tableStep(1000L,"800 600 400 400 300",50,false))}
    @Test fun gpuRoundsDown(){assertEquals(400L,tableStep(1000L,"800 600 400 300",57,true));assertEquals(600L,tableStep(1000L,"800 600 400 300",57,false))}
    @Test fun handleEmptyTable(){assertNull(tableStep(1000L,"",50,false));assertEquals(1000L,tableStep(1000L,null,100,false));assertNull(tableStep(-1L,null,100,true))}
}
