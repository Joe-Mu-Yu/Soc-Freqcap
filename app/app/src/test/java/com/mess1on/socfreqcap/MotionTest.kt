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
            assertEquals(p && s,CalmMotion.allowed(p,s))
        }
    }
    @Test fun rootsAndRefreshHaveNoFlash(){
        for(enabled in listOf(true,false)){
            assertEquals(1f,CalmMotion.startAlpha(enabled,true,true),0f)
            assertEquals(1f,CalmMotion.startAlpha(enabled,false,false),0f)
        }
        assertEquals(1f,CalmMotion.startAlpha(false,true,false),0f)
        assertTrue(CalmMotion.startAlpha(true,true,false) in .92f..1f)
        assertTrue(CalmMotion.PAGE_MS<=140 && CalmMotion.DOCK_MS<=170)
    }
    @Test fun nonAdjacentTapsDoNotSweepIntermediateTabs(){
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
        assertFalse(CalmMotion.dragStarts(8f,1f,8));assertFalse(CalmMotion.dragStarts(18f,17f,8))
        assertTrue(CalmMotion.dragStarts(-19f,6f,8));assertTrue(CalmMotion.dragStarts(20f,-5f,8))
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
