// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap
import org.junit.Test
import org.junit.Assert.*

class FrequencyTest {
    private val device=fields("""alive=1
state=normal
screen=on
handoff_pending=0
cpukey_0=CPU_PCT_LITTLE
cpukey_6=CPU_PCT_BIG
coretier_CPU_PCT_LITTLE=0,1,2,3,4,5
coretier_CPU_PCT_BIG=6,7
coretier_CPU_PCT_MID=
cpu_0=3628800
cpu_6=4608000
policyfreq_0=384000 537600 691200 787200 883200 998400 1113600 1228800 1324800 1440000 1555200 1670400 1785600 1900800 1996800 2112000 2227200 2361600 2496000 2611200 2745600 2899200 3033600 3187200 3302400 3398400 3513600 3628800
policyfreq_6=768000 883200 1017600 1132800 1267200 1382400 1497600 1632000 1747200 1862400 1977600 2112000 2227200 2438400 2668800 2880000 3129600 3398400 3648000 3763200 3859200 3974400 4070400 4185600 4262400 4339200 4396800
gpu_max=1200000000
gpufreq=1200000000 1100000000 1050000000 1000000000 902000000 826000000 726000000 646000000 578000000 500000000 461000000 422000000 382000000 342000000 282000000 222000000 191000000 160000000
gpu_cap=420000000,382000000,1200000000,2,0""")
    @Test fun usesHardwareNotTemplate(){
        val d=device.frequencyDomains();assertEquals(listOf("0","6","gpu"),d.map{it.id})
        assertEquals((0..5).toList(),d[0].sharedCores);assertEquals(listOf(6,7),d[1].sharedCores)
        assertEquals(18,d[2].points.size);assertEquals(1996800L,d[0].project(55));assertEquals(2112000L,d[1].project(46))
        assertEquals(382000000L,d[2].project(35))
    }
    @Test fun everyOfferedOppRoundTrips(){
        for(d in device.frequencyDomains()){
            val picks=mappableFrequencyChoices(d.maxNative,d.points,d.kind)
            assertTrue(picks.size>12)
            for(p in picks){assertEquals(p.native,d.project(p.percent));if(p.fromTable)assertTrue(p.native in d.points)}
        }
    }
    @Test fun zeroPendingFlagIsValidAndReadbackIsNotATarget(){
        val gpu=device.gpuReadback();assertTrue(gpu.mismatch);assertFalse(gpu.confirmed);assertFalse(gpu.pending)
        assertEquals(1200000000L,gpu.actualHz);assertEquals(382000000L,gpu.targetHz)
        assertEquals("1200",device.domains().last().amount)
        for(code in listOf("locked","unconfirmed","rejected","pending","limited","inactive"))
            assertFalse((device+("gpu_result" to code)).gpuReadback().confirmed)
    }
    @Test fun missingEvidenceAndBadUnitsStayUnknown(){
        for(raw in listOf("382000000","1,2,3,1,2","1,2,0,1,0","1,2,3,1,0,0"))
            assertFalse((device+("gpu_cap" to raw)).gpuReadback().hasEvidence)
        assertTrue(frequencyTable("1200 495 160",1200000000,FrequencyKind.GPU).isEmpty())
    }
    @Test fun validConfirmedReadAndInactiveProtection(){
        val live=device+mapOf("gpu_cap" to "420000000,382000000,382000000,2,0","gpu_result" to "matched")
        assertTrue(live.gpuReadback().confirmed)
        assertFalse((live+("alive" to "0")).gpuReadback().confirmed)
        assertFalse((live+("state" to "game")).gpuReadback().confirmed)
    }
    @Test fun kinLearningUsesPreciselyTheConfiguredValues(){
        val cfg=mapOf(BIAS_KEY to "0",HISTORY_KEY to "-1",LEARN_KEY to "80")
        assertEquals(Triple("0",-1,80),kinLearning(cfg))
        assertTrue(runCatching{kinLearning(cfg-LEARN_KEY)}.isFailure)
        assertTrue(runCatching{kinLearning(cfg+(HISTORY_KEY to "-2"))}.isFailure)
    }
}
