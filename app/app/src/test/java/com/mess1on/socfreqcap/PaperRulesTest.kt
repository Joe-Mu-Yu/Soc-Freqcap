// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class PaperRulesTest {
    @Test fun coverPreservesAspectAndFollowsFocus(){
        val r=paperRect(2000,1000,1000,1000,PaperStyle(focusX=0,focusY=50))
        assertEquals(2000f,r.w,.01f);assertEquals(1000f,r.h,.01f);assertEquals(0f,r.x,.01f)
        assertEquals(-1000f,paperRect(2000,1000,1000,1000,PaperStyle(focusX=100,focusY=50)).x,.01f)
    }
    @Test fun imageSizeDownsampleIsBounded(){
        val a=paperSize(6000,4000,false);assertTrue(a.first<=2304&&a.second<=2304);assertTrue(a.first.toLong()*a.second<=2800000)
        val b=paperSize(1000,700,true);assertEquals(1000,b.first);assertEquals(700,b.second)
        assertTrue(runCatching{paperSize(40000,100,false)}.isFailure)
    }
    @Test fun styleLimitsAndSerialization(){
        val a=PaperStyle(PaperTarget.BOTH,61,12,90,33,74);val bytes=ByteArrayOutputStream();val o=java.io.DataOutputStream(bytes);a.write(o)
        assertEquals(a,PaperStyle.read(java.io.DataInputStream(bytes.toByteArray().inputStream())))
        assertTrue(runCatching{PaperStyle(visible=9)}.isFailure);assertTrue(runCatching{PaperStyle(cards=77)}.isFailure)
    }
    @Test fun shortInputIsRejected(){
        val p=ByteArrayOutputStream();java.io.DataOutputStream(p).writeInt(0x534F4301)
        assertTrue(runCatching{PaperStyle.read(java.io.DataInputStream(p.toByteArray().inputStream()))}.isFailure)
    }
    @Test fun blurLeavesSolidPixelsWithinValidRange(){
        val p=IntArray(25){if(it==12)0xffff0000.toInt() else 0xff0000ff.toInt()};softenPixels(p,5,5,1)
        assertTrue(p.all{(it ushr 24) in 0..255});assertTrue(p[12] ushr 24==255)
    }
    @Test fun blurRejectsInvalidBufferAndRadius(){
        assertTrue(runCatching{softenPixels(IntArray(4),2,3,1)}.isFailure)
        assertTrue(runCatching{softenPixels(IntArray(4),2,2,65)}.isFailure)
    }
    @Test fun exactlyAtTheLimitIsAccepted(){
        val data=ByteArray(65537){it.toByte()};val copy=ByteArrayOutputStream()
        copyPicture(data.inputStream(),copy,data.size);assertArrayEquals(data,copy.toByteArray())
        assertTrue(runCatching{copyPicture(data.inputStream(),copy,65536)}.isFailure)
        assertTrue(runCatching{copyPicture(byteArrayOf().inputStream(),copy)}.isFailure)
    }
    @Test fun extremeCropsRemainInsideThePhoto(){
        for((w,h) in listOf(36 to 2048, 2048 to 36,1080 to 2400,1000 to 1000))
            for((dw,dh) in listOf(1272 to 2772, 1080 to 590,1024 to 1024))
                for(focus in listOf(0,23,50,76,100)){
                    val r=paperRect(w,h,dw,dh,PaperStyle(focusX=focus,focusY=100-focus))
                    assertTrue(r.x<=0f && r.y<=0f && r.x+r.w>=dw-.05f && r.y+r.h>=dh-.05f)
                    assertEquals(w.toFloat()/h,r.w/r.h,.001f)
                }
    }
    @Test fun parametersSurviveSavingForEveryTarget(){
        for(t in PaperTarget.entries){
            val s=PaperStyle(t,100,24,78,0,100);val data=ByteArrayOutputStream()
            s.write(java.io.DataOutputStream(data));val raw=data.toByteArray()
            assertEquals(s,PaperStyle.read(java.io.DataInputStream(raw.inputStream())))
            for(i in raw.indices){val bad=raw.clone();bad[i]=(-1).toByte();assertTrue(runCatching{PaperStyle.read(java.io.DataInputStream(bad.inputStream()))}.isFailure)}
        }
    }
    @Test fun blurUsesReplicatedEdgesAndPreservesConstants(){
        for(radius in listOf(0,1,12,24,64))for((w,h) in listOf(1 to 1,1 to 9,12 to 1,37 to 41)){
            val raw=IntArray(w*h){0x70483122};val copy=raw.clone();softenPixels(copy,w,h,radius)
            assertArrayEquals(raw,copy)
        }
    }
    @Test fun blurSpreadsLightSymmetrically(){
        val px=IntArray(49){if(it==24)0xffffffff.toInt() else 0xff000000.toInt()}
        softenPixels(px,7,7,1);assertEquals(px[17],px[31]);assertEquals(px[23],px[25])
        assertTrue((px[24] and 255) in 1..254);assertTrue((px[17] and 255)>0);assertEquals(0,px.first() and 255)
    }
    @Test fun lowMemoryAndDimensionsAreBounded(){
        for((w,h) in listOf(12000 to 12000,4000 to 3000,32768 to 1,1 to 32768)){
            val (x,y)=paperSize(w,h,true);assertTrue(x in 1..1440 && y in 1..1440 && x*y<=1130000)
        }
        assertTrue(runCatching{paperSize(30000,30000,false)}.isFailure)
        assertTrue(runCatching{paperSize(0,1,false)}.isFailure)
    }
}
