// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test

class PerfTest {
 @Test fun cpuProjectionAndGpuFloorRemainExact() {
  val cpu=listOf(384000L,537600L,691200L,998400L,1228800L,1900800L,1996800L,2112000L,3628800L)
  val gpu=listOf(160000000L,382000000L,422000000L,726000000L,1200000000L)
  for((points,kind) in listOf(cpu to FrequencyKind.CPU,gpu to FrequencyKind.GPU)){
   val max=points.last();val c=mappableFrequencyChoices(max,points,kind)
   assertTrue(c.isNotEmpty());assertTrue(c.zipWithNext().all{it.first.native<it.second.native})
   for(v in c){ val d=if(kind==FrequencyKind.CPU)cpuFrequencyForPercent(max,points,v.percent) else gpuFrequencyForPercent(max,points,v.percent);assertEquals(v.native,d) }
  }
 }
 @Test fun malformedFrequencyStringsFailClosed(){
  val bad=listOf("123x", "123 4x", "0", "999999999999999999999", " 12", "", "-1 2000", "1000 2000x")
  for(s in bad)assertTrue(frequencyTable(s,3000000,FrequencyKind.CPU).isEmpty())
 }
 @Test fun catalogInvalidatesOnSnapshotReplacement(){
  val c=FrequencyCatalog(); val a=fields("cpu_0=3000000\ncpukey_0=CPU_PCT_LITTLE\npolicyfreq_0=1000000 2000000 3000000")
  val x=c.get(a);assertSame(x,c.get(a));val b=a+("cpu_0" to "2000000");assertNotSame(x,c.get(b));c.clear();assertNotSame(x,c.get(a))
 }
 @Test fun liveCoresBypassesSecondProbeOnlyForCompleteStatus(){
  val good=fields("alive=1\nncores=2\ncoredet=0,1\ncorehz_0=576000\ncorehz_1=2112000\ncoreonline_0=1\ncoreonline_1=1")
  var calls=0;assertSame(good,good.liveCores{calls++;emptyMap()});assertEquals(0,calls)
  assertTrue((good-"corehz_0").liveCores{calls++;emptyMap()}.isEmpty());assertEquals(1,calls)
  assertTrue((good+("alive" to "0")).liveCores{calls++;emptyMap()}.isEmpty());assertEquals(1,calls)
 }
 @Test fun dockLensUpdatesOnlyWhenGeometryChanges(){
  val m=LensMap();assertTrue(m.update(200,60,100,40,0.5f));assertFalse(m.update(200,60,100,40,0.5f));assertTrue(m.update(200,60,100,40,0.4f))
  val a=IntArray(4000){it};val b=IntArray(4000);m.copy(a,b);assertTrue(b.all{it in a.indices});assertTrue(runCatching{m.copy(a,a)}.isFailure)
 }
 @Test fun invalidStatusCannotInventCores(){
  val st=fields("alive=1\nncores=1\ncoredet=0\ncorehz_0=0\ncoreonline_0=1")
  assertFalse(st.hasCompleteCoreSample());assertTrue((st+("coreonline_0" to "0")).hasCompleteCoreSample());assertEquals("—",st.peak())
 }
 @Test fun domainLayoutRequiresMatchingPolicyAndMaximum(){
  val a=listOf(Domain("小核",2000000,3200000,"policy0"));val b=listOf(a.single().copy(khz=1000000))
  assertTrue(a.sameShape(b));assertFalse(a.sameShape(listOf(a.single().copy(maxKHz=3300000))))
 }
}
