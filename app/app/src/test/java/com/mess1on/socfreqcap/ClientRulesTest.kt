// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class ClientRulesTest {
    @Test fun measuredSlotsStayCenteredAtOddWidthsAndReversedOrder(){
        for(width in 234..1601){
            val centers=FloatArray(4){((width*it/4)+(width*(it+1)/4))*.5f}
            for(c in listOf(centers,centers.reversedArray()))for(i in 0..3){
                assertEquals(i.toFloat(),dockPosition(c[i],c),0f)
                assertEquals(i,dockPosition(c[i]+width*.08f,c).roundToInt())
                assertEquals(i,dockPosition(c[i]-width*.08f,c).roundToInt())
            }
        }
    }
    @Test fun dragUsesActualCentresAndClampsOvershoot(){
        val x=floatArrayOf(41f,124.5f,208f,292f)
        assertEquals(0f,dockPosition(-15f,x),0f)
        assertEquals(1.5f,dockPosition(166.25f,x),.0001f)
        assertEquals(3f,dockPosition(390f,x),0f)
        assertEquals(0f,dockPosition(390f,x.reversedArray()),0f)
    }
    @Test fun previewMustNeverJumpStraightToRoot(){
        for(r in listOf("home","logs","apps","policy","monitor","readback","energy"))
            assertEquals(RefreshAction.CONFIRM,refreshAction(r,true,false,false))
    }
    @Test fun refreshDoesNotReconnectActivePage(){
        for(r in listOf("home","policy","monitor","readback","energy"))
            assertEquals(RefreshAction.RELOAD,refreshAction(r,false,true,false))
        assertEquals(RefreshAction.LOGS,refreshAction("logs",false,true,false))
        assertEquals(RefreshAction.BOOK,refreshAction("sleep",false,true,false))
        assertEquals(RefreshAction.RETRY,refreshAction("home",false,false,false))
        assertEquals(RefreshAction.WAIT,refreshAction("home",false,true,true))
    }
    @Test fun onlyGuestRoutesExist(){
        assertEquals(setOf("/ai/guest/quota","/ai/guest/tune","/ai/kin-tune"),GuestOp.values().map{it.path}.toSet())
    }
    @Test fun midnightBeijingExpiresTheOldBalance(){
        val g=GuestUsage();val midnight=16*3600000L
        g.update(g.start(),"1970-01-01",0,3)
        assertEquals(0,g.current(midnight-1));assertFalse(g.canSend(false,midnight-1))
        assertTrue(g.canSend(true,midnight-1));assertNull(g.current(midnight));assertTrue(g.canSend(false,midnight))
    }
    @Test fun oldQuotaReplyCannotUndoANewerResult(){
        val g=GuestUsage(); val pending=g.start();assertTrue(g.loading)
        g.consume();g.update(null,"1970-01-01",1,3);g.update(pending,"1970-01-01",3,3)
        assertFalse(g.loading);assertEquals(1,g.current(0L))
    }
    @Test fun invalidQuotaNeverInventsCredit(){
        val g=GuestUsage();g.update(g.start(),"1970-01-01",4,3);assertNull(g.current(0L))
        g.update(g.start(),"1970-01-01",2,30);assertNull(g.current(0L))
        g.update(g.start(),"1970-01-01",2,3);assertEquals(2,g.current(0L))
    }
    @Test fun retriesNeverFallbackToAccountRequests(){
        for(s in listOf("QUOTA_EXHAUSTED","UNAUTHORIZED","GUEST_UNAVAILABLE","REQUEST_ID_CONFLICT","BAD_RESPONSE"))assertFalse(canRetryGuest(s))
        for(s in listOf("REQUEST_IN_PROGRESS","NETWORK_ERROR","AI_PENDING"))assertTrue(canRetryGuest(s))
    }
}
