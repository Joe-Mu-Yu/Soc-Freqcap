// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

internal fun alphaOf(c:Int,opacity:Float)=(c and 0xffffff) or ((opacity.coerceIn(0f,1f)*255).roundToInt() shl 24)
internal fun mix(a:Int,b:Int,t:Float):Int = Color.rgb(
    (Color.red(a)*(1-t)+Color.red(b)*t).roundToInt(),(Color.green(a)*(1-t)+Color.green(b)*t).roundToInt(),
    (Color.blue(a)*(1-t)+Color.blue(b)*t).roundToInt())

/** The last tangent and the arrow bisector point down-right, with the tip on the same contour. */
internal object RefreshMark {
    fun trace(p:Path) = with(p) {
        moveTo(20.35f,13.65f)
        cubicTo(19.58f,17.56f,16.13f,20.5f,12f,20.5f)
        cubicTo(7.31f,20.5f,3.5f,16.69f,3.5f,12f)
        cubicTo(3.5f,7.31f,7.31f,3.5f,12f,3.5f)
        cubicTo(14.35f,3.5f,16.47f,4.45f,18.01f,5.99f)
        lineTo(20.5f,8.48f)
        lineTo(20.5f,2.8f)
        moveTo(20.5f,8.48f)
        lineTo(14.82f,8.48f)
    }
}

/** A single 24-unit grid for outline glyphs. No system emoji or downloaded fonts. */
internal class SymbolView(context:Context,val glyph:String,color:Int,private val edge:Int=22):View(context){
    var tone=color
        set(v){field=v;invalidate()}
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE;strokeJoin=Paint.Join.ROUND;strokeCap=Paint.Cap.ROUND;strokeWidth=1.85f }
    private val path=Path().apply {
        fun line(vararg xy:Int){moveTo(xy[0].toFloat(),xy[1].toFloat());for(i in 2 until xy.size step 2)lineTo(xy[i].toFloat(),xy[i+1].toFloat())}
        fun ring(x:Float=12f,y:Float=12f,r:Float=9f)=addCircle(x,y,r,Path.Direction.CW)
        fun box(x:Int,y:Int,w:Int,h:Int,r:Float=2f)=addRoundRect(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat(),r,r,Path.Direction.CW)
        when(glyph){
            "home" -> { moveTo(3f,10f);quadTo(3f,9f,4f,8f);lineTo(10f,3f);quadTo(12f,1.5f,14f,3f);lineTo(20f,8f);quadTo(21f,9f,21f,10f);lineTo(21f,18f);quadTo(21f,21f,18f,21f);lineTo(6f,21f);quadTo(3f,21f,3f,18f);close();line(9,16,15,16) }
            "layers" -> {line(2,8,12,3,22,8,12,13);close();line(3,13,12,17,21,13);line(3,17,12,21,21,17)}
            "app" -> {for(x in listOf(3,14))for(y in listOf(3,14))box(x,y,7,7,2.35f)}
            "gear" -> {for(i in 0..47){val a=(i+0.5)*PI/24;val r=if(i%6 in 1..3)9.7 else 8.0; val x=(12+r*cos(a)).toFloat();val y=(12+r*sin(a)).toFloat();if(i==0)moveTo(x,y) else lineTo(x,y)};close();ring(r=3.4f)}
            "right"->line(9,6,15,12,9,18)
            "back"->line(15,5,8,12,15,19)
            "close"->{line(6,6,18,18);line(6,18,18,6)}
            "check"->line(4,12,10,18,20,6)
            "search"->{ring(10f,10f,7f);line(15,15,21,21)}
            "photo" -> {box(3,3,18,18,4f);ring(8.5f,8.5f,1.5f);line(4,18,9,13,12,16,17,10,21,14)}
            "refresh" -> RefreshMark.trace(this)
            "bolt"->{line(14,2,4,14,11,14,10,22,20,10,13,10);close()}
            "cpu"->{box(5,5,14,14,3.5f);box(9,9,6,6);for(i in 9..15 step 6){line(i,2,i,5);line(i,19,i,22);line(2,i,5,i);line(19,i,22,i)}}
            "gpu"->{box(2,4,20,14,3f);line(8,21,16,21);line(6,14,10,9,13,13,17,9)}
            "moon"->{moveTo(20.8f,14f);cubicTo(18f,24f,3f,23f,3f,12f);quadTo(3f,5f,10f,3f);cubicTo(7f,11f,13f,17f,20.8f,14f);close()}
            "shield"->{line(12,2,20,5,20,11);quadTo(20f,18f,12f,22f);quadTo(4f,18f,4f,11f);lineTo(4f,5f);close();line(9,12,11,14,15,10)}
            "pulse"->line(2,12,6,12,10,4,14,20,18,12,22,12)
            "person"->{ring(12f,7f,4f);moveTo(4f,21f);cubicTo(4f,12f,20f,12f,20f,21f)}
            "game"->{moveTo(7f,6f);lineTo(17f,6f);quadTo(21f,6f,22f,17f);cubicTo(22f,21f,19f,21f,16f,16f);lineTo(8f,16f);cubicTo(5f,21f,2f,21f,2f,17f);quadTo(3f,6f,7f,6f);line(6,11,10,11);line(8,9,8,13);ring(15f,12f,.35f);ring(18f,10f,.35f)}
            "sliders"->{line(3,7,6,7);ring(9f,7f,3f);line(12,7,21,7);line(3,17,12,17);ring(15f,17f,3f);line(18,17,21,17)}
            "gauge"->{arcTo(RectF(2.5f,4.5f,21.5f,23.5f),150f,240f,true);line(12,14,17,9);ring(12f,14f,1f);line(6,19,18,19)}
            "clock"->{ring();line(12,7,12,12,16,14)}
            "star","spark"->{moveTo(10f,4f);quadTo(11f,12f,18f,13f);quadTo(11f,14f,10f,22f);quadTo(9f,14f,2f,13f);quadTo(9f,12f,10f,4f);close();line(19,2,19,8);line(16,5,22,5)}
            "leaf"->{moveTo(21f,3f);cubicTo(22f,19f,13f,24f,6f,18f);cubicTo(1f,12f,5f,6f,13f,6f);quadTo(19f,5f,21f,3f);close();line(3,21,14,11)}
            "chart"->{box(3,3,18,18,5f);line(8,16,8,12);line(12,16,12,8);line(16,16,16,10)}
            "log"->{box(4,2,16,20,3f);line(8,8,16,8);line(8,12,16,12);line(8,16,12,16)}
            "sun"->{ring(r=5f);for(i in 0..7){val a=i*PI/4;moveTo(12+8*cos(a).toFloat(),12+8*sin(a).toFloat());lineTo(12+10*cos(a).toFloat(),12+10*sin(a).toFloat())}}
            "lock"->{box(4,10,16,11);arcTo(RectF(7f,2f,17f,12f),180f,180f,true);line(7,7,7,10);line(17,7,17,10);line(12,14,12,17)}
            "link"->{line(14,3,21,3,21,10);line(21,3,10,14);moveTo(10f,5f);lineTo(6f,5f);quadTo(3f,5f,3f,8f);lineTo(3f,18f);quadTo(3f,21f,6f,21f);lineTo(16f,21f);quadTo(19f,21f,19f,18f);lineTo(19f,14f)}
            "wifi"->{for(i in listOf(7f,13f))arcTo(RectF(12f-i,18f-i,12f+i,18f+i),225f,90f,true);ring(12f,18f,1f)}
            "power"->{arcTo(RectF(3f,3f,21f,21f),-55f,290f,true);line(12,2,12,11)}
            "pause"->{line(9,6,9,18);line(15,6,15,18)}
            "play"->{line(7,4,19,12,7,20);close()}
            "temp"->{moveTo(9f,12f);lineTo(9f,5f);cubicTo(9f,1f,15f,1f,15f,5f);lineTo(15f,12f);arcTo(RectF(7f,11f,17f,21f),-53f,286f,false);line(12,9,12,16);ring(12f,16f,1f)}
            "battery"->{box(2,6,18,12,3f);line(22,10,22,14);line(6,10,6,14);line(9,10,9,14)}
            else->{ring();line(12,11,12,16);ring(12f,7.5f,.32f)}
        }
    }
    override fun onDraw(c:Canvas){
        val s=min(min(width,height).toFloat(),resources.displayMetrics.density*edge)/24f
        c.translate(width*.5f-12*s,height*.5f-12*s);c.scale(s,s);paint.color=tone;c.drawPath(path,paint)
    }
}
