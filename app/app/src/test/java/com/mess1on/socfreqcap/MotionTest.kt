// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    private fun weights(b:DockBlend)=FloatArray(b.count){b[it]}
    private fun stable(b:DockBlend){
        val v=weights(b)
        assertTrue(v.all{it in 0f..1f});assertEquals(1f,v.sum(),.00002f)
    }
    @Test fun vetoFromEitherSwitch(){
        for(p in listOf(true,false))for(s in listOf(true,false)){
            assertEquals(p && s,FlowMotion.allowed(p,s))
        }
    }
    @Test fun navigationIsVisibleButDataRefreshNeverFlashes(){
        for(level in MotionLevel.entries){
            assertEquals(1f,FlowMotion.startAlpha(level,false,true),0f)
            assertEquals(1f,FlowMotion.startAlpha(level,true,false),0f)
            assertTrue(FlowMotion.startAlpha(level,true,true) in .65f.. .9f)
            assertTrue(level.bodyMs in 160L..270L)
        }
    }
    @Test fun installedUsersDefaultToBalancedAndLevelsArePersistent(){
        for(k in listOf(null,"","old"))assertEquals(MotionLevel.BALANCED,MotionLevel.saved(k))
        for(level in MotionLevel.entries)assertEquals(level,MotionLevel.saved(level.key))
        val level=MotionLevel.saved(null)
        assertEquals(6f,level.tabDp,0f);assertEquals(11f,level.detailDp,0f)
        assertEquals(18f,level.sheetDp,0f);assertEquals(215L,level.bodyMs)
    }
    @Test fun levelsIncreaseBothTravelAndTimeWithoutLargePanelThrows(){
        for((a,b) in MotionLevel.entries.zipWithNext()){
            assertTrue(a.tabDp < b.tabDp && a.detailDp < b.detailDp)
            assertTrue(a.sheetDp < b.sheetDp && a.stretchDp < b.stretchDp)
            assertTrue(a.bodyMs < b.bodyMs && a.dockMs < b.dockMs)
        }
        for(l in MotionLevel.entries){
            assertTrue(l.tabDp in 3f..9f && l.sheetDp in 8f..26f)
            assertTrue(l.travelMs(1f)<l.travelMs(3f))
            assertEquals(l.travelMs(-3f),l.travelMs(3f));assertTrue(l.travelMs(99f)<350L)
        }
    }
    @Test fun directionIsMirroredAndLongJumpsDoNotPushPageFarther(){
        for(delta in -3..3){
            val sign=FlowMotion.sign(delta,false)
            assertEquals(-sign,FlowMotion.sign(delta,true))
            for(level in MotionLevel.entries){
                assertEquals(sign*level.tabDp,level.entrance(true,delta),0f)
                assertEquals(sign*level.detailDp,level.entrance(false,delta),0f)
            }
        }
    }
    @Test fun lensTravelsThroughIntermediateCentresButOnlyEndpointsLightUp(){
        val b=DockBlend(4);val physical=floatArrayOf(42f,126.5f,211f,295f)
        b.begin(3,true);b.frame(1f/3f);assertEquals(126.5f,b.center(physical),.001f)
        assertEquals(0f,b[1],0f);assertTrue(b.stretch>.5f)
        b.frame(.5f);assertEquals(168.75f,b.center(physical),.001f)
        b.frame(1f);assertEquals(295f,b.center(physical),0f);assertEquals(0f,b.stretch,0f)
    }
    @Test fun redirectPreservesPositionAndStretchAndNeverOvershoots(){
        val b=DockBlend(4);val x=floatArrayOf(305f,210f,120f,31f)
        b.begin(3,true);b.frame(.46f);val pos=b.center(x);val stretch=b.stretch
        b.begin(0,true);b.frame(0f);assertEquals(pos,b.center(x),.0001f);assertEquals(stretch,b.stretch,.0001f)
        var last=pos
        for(i in 0..100){b.frame(i/100f);val c=b.center(x);assertTrue(c>=last-.001f && c<=305f);assertTrue(b.stretch in 0f..1f); last=c}
        assertEquals(305f,last,0f);assertEquals(0f,b.stretch,0f)
    }
    @Test fun draggingMapsToExactMeasuredFingerPosition(){
        val b=DockBlend(4);val coords=floatArrayOf(33f,101.5f,178.5f,248f)
        for(x in listOf(coords,coords.reversedArray()))for(i in 33..248){
            b.track(dockPosition(i.toFloat(),x));assertEquals(i.toFloat(),b.center(x),.001f)
        }
    }
    @Test fun nonAdjacentTapsOnlyChangeEndpointColours(){
        for(start in 0..3)for(end in 0..3){
            val b=DockBlend(4,start);assertEquals(start!=end,b.begin(end,true))
            var prior=b[end]
            for(n in 0..100){
                b.frame(n/100f);stable(b);assertTrue(b[end]>=prior);prior=b[end]
                for(k in 0..3)if(k!=start && k!=end)assertEquals(0f,b[k],0f)
            }
            assertEquals(1f,b[end],0f)
        }
    }
    @Test fun rapidTapsResumeFromRenderedFrame(){
        val b=DockBlend(4)
        repeat(600){n->
            val before=weights(b);val index=(n*3+1)%4
            b.begin(index,true);b.frame(0f);assertArrayEquals(before,weights(b),.00011f)
            b.frame((n%19)/19f);stable(b)
        }
        b.frame(1f);assertEquals(1f,b[b.target],0f)
    }
    @Test fun staleStepsNeverReverseProgress(){
        val b=DockBlend(4);b.begin(2,true);b.frame(.7f);b.frame(.2f);b.frame(Float.NaN)
        assertEquals(.7f,b[2],.00001f);b.frame(1.4f);b.frame(-1f);assertEquals(1f,b[2],0f)
    }
    @Test fun interruptedDragCannotBeMovedByOldFrames(){
        val b=DockBlend(4);b.begin(1,true);b.frame(.21f);b.track(2.75f);b.frame(1f)
        assertArrayEquals(floatArrayOf(0f,0f,.25f,.75f),weights(b),0f)
        b.begin(1,true);b.frame(1f);stable(b);assertEquals(1f,b[1],0f)
    }
    @Test fun snapCancelsAnyAnimation(){
        val b=DockBlend(4);b.begin(3,true);b.frame(.42f);b.snap(1);b.frame(.79f)
        assertArrayEquals(floatArrayOf(0f,1f,0f,0f),weights(b),0f)
        assertFalse(b.begin(3,false));assertEquals(1f,b[3],0f)
    }
    @Test fun dragsStayInPhysicalRange(){
        val b=DockBlend(4)
        for(n in -25..133){b.track(n/32f);stable(b);assertTrue(weights(b).count{it>0}<=2)}
    }
    @Test fun jitterAndDiagonalGesturesStayOutOfDock(){
        assertFalse(FlowMotion.dragStarts(8f,1f,8));assertFalse(FlowMotion.dragStarts(18f,17f,8))
        assertTrue(FlowMotion.dragStarts(-19f,6f,8));assertTrue(FlowMotion.dragStarts(20f,-5f,8))
    }
    @Test fun sameFrameRefreshKeepsRequestedOffset(){
        val a=ScrollAnchor();a.request(310);a.request(a.position(872));assertEquals(310,a.consume(1200))
        assertNull(a.consume(1200));assertEquals(701,a.position(701))
    }
    @Test fun newNavigationSupersedesAnUnlaidPage(){
        val a=ScrollAnchor();a.request(811);a.request(46);assertEquals(46,a.consume(1175));assertNull(a.consume(0))
        a.request(978);assertEquals(130,a.consume(130));a.request(-1);assertEquals(0,a.consume(130))
    }
}
