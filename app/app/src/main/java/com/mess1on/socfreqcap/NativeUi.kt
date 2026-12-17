// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.os.Build
import android.text.TextUtils
import android.view.*
import android.widget.*
import kotlin.math.roundToInt

internal fun MainActivity.dp(v:Float)=(v*resources.displayMetrics.density).roundToInt()
internal fun MainActivity.dp(v:Int)=dp(v.toFloat())
internal fun MainActivity.column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
internal fun MainActivity.horizontal()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
internal fun MainActivity.lp(w:Int=-1,h:Int=-2,weight:Float=0f)=LinearLayout.LayoutParams(w,h,weight)
internal fun MainActivity.label(text:String,size:Number=15,color:Int=ink,bold:Boolean=false)=TextView(this).apply {
    this.text=text;setTextColor(color);textSize=size.toFloat();includeFontPadding=false
    typeface=if(bold)Typeface.create("sans-serif-medium",Typeface.NORMAL) else Typeface.DEFAULT
    setLineSpacing(0f,1.08f);fontFeatureSettings="tnum"
}
internal fun MainActivity.round(fill:Int,radius:Int=20)=GradientDrawable().apply{setColor(fill);cornerRadius=dp(radius).toFloat()}
internal fun MainActivity.pressed(base:Int=Color.TRANSPARENT,radius:Int=16)=RippleDrawable(
    ColorStateList.valueOf(alphaOf(accent,.16f)),round(base,radius),round(Color.WHITE,radius))
internal fun MainActivity.iconButton(name:String,description:String,action:()->Unit)=FrameLayout(this).apply {
    isFocusable=true;contentDescription=description
    val ic=SymbolView(this@iconButton,name,if(name=="spark")accent else ink,if(name=="refresh")23 else 21)
    ic.background=round(if(name=="close")bg else surface,22)
    addView(ic,FrameLayout.LayoutParams(dp(40),dp(40),Gravity.CENTER))
    setOnClickListener {
        if(name=="refresh" && motion && !busy){
            ic.animate().cancel()
            ic.rotation=when(level){
                MotionLevel.SOFT -> -45f
                MotionLevel.BALANCED -> -90f
                MotionLevel.LIVELY -> -135f
            }
            ic.alpha=.72f
            ic.animate().rotation(0f).alpha(1f).setDuration(level.bodyMs)
                .setInterpolator(android.view.animation.PathInterpolator(.22f,.06f,.2f,1f)).start()
        }
        action()
    }
    foreground=pressed(radius=24)
}
internal fun MainActivity.section(title:String,note:String=""){
    val r=horizontal().apply{setPadding(dp(6),dp(11),dp(6),dp(9))}
    if(pagePaper!=null){
        r.background=round(alphaOf(bg,.87f),14)
        r.setPadding(dp(12),dp(8),dp(12),dp(8))
    }
    page.addView(r,lp().apply{if(pagePaper!=null)bottomMargin=dp(8)})
    r.addView(label(title,15,readableInk,true).apply{if(Build.VERSION.SDK_INT>=28)isAccessibilityHeading=true},lp(0,-2,1f))
    if(note.isNotEmpty())r.addView(label(note,12,readableInk).apply{maxWidth=resources.displayMetrics.widthPixels*2/5;gravity=Gravity.END})
}
internal fun MainActivity.card(block:LinearLayout.()->Unit){
    val box=column().apply {background=round(cardTint,24);clipToOutline=true;setPadding(0,dp(3),0,dp(3));block()}
    page.addView(box,lp().apply{bottomMargin=dp(12)})
}
internal fun MainActivity.note(text:String){
    val covered=pagePaper!=null
    page.addView(label(text,13,readableInk).apply{
        if(covered){background=round(alphaOf(bg,.88f),16);setPadding(dp(12),dp(9),dp(12),dp(9))}
        else setPadding(dp(7),0,dp(7),dp(13))
        setLineSpacing(dp(3).toFloat(),1f)
    },lp().apply{if(covered)bottomMargin=dp(12)})
}
internal fun MainActivity.bodyText(box:LinearLayout,text:String,size:Int=15,color:Int=muted){
    box.addView(label(text,size,color).apply{setLineSpacing(dp(3).toFloat(),1f);setPadding(dp(18),dp(12),dp(18),dp(12))},lp())
}
private fun MainActivity.tileColor(icon:String):Int = when(icon){
    "moon","layers","spark","star"->if(dark)0xffb8a7ff.toInt() else 0xff6447cd.toInt()
    "shield","leaf","battery","pulse"->if(dark)0xff64ddc2.toInt() else 0xff008168.toInt()
    "bolt","temp","sun"->if(dark)0xffffbd7c.toInt() else 0xffb65902.toInt()
    else->accent
}
internal fun MainActivity.line(box:LinearLayout,inset:Int=19){
    if(box.childCount>0)box.addView(View(this).apply {setBackgroundColor(alphaOf(ink,if(dark).1f else .074f))},lp(-1,dp(.5f).coerceAtLeast(1)).apply{marginStart=dp(inset);marginEnd=dp(18)})
}
private fun MainActivity.captions(t:String,s:String,fg:Int)=column().apply{
    addView(label(t,16,fg,true),lp())
    if(s.isNotEmpty())addView(label(s,13,muted).apply{setLineSpacing(dp(2).toFloat(),1f)},lp().apply{topMargin=dp(4)})
}
internal fun MainActivity.row(box:LinearLayout,title:String,sub:String="",value:String="",icon:String="",enabled:Boolean=true,tint:Int=ink,action:(()->Unit)?=null){
    line(box,if(icon.isEmpty())19 else 64)
    val r=horizontal().apply {
        minimumHeight=dp(if(sub.isEmpty())56 else 70);isEnabled=enabled;alpha=if(enabled)1f else .57f
        if(action!=null){background=pressed();isFocusable=true;setOnClickListener{if(isEnabled)action()}}
        setPadding(dp(18),dp(11),dp(if(action==null)18 else 13),dp(11))
    }
    if(icon.isNotEmpty()){
        val c=if(tint==danger)danger else tileColor(icon)
        r.addView(SymbolView(this,icon,c,20).apply {background=round(alphaOf(c,if(dark).17f else .09f),12)},lp(dp(34),dp(34)).apply{marginEnd=dp(12)})
    }
    r.addView(captions(title,sub,tint),lp(0,-2,1f))
    if(value.isNotEmpty())r.addView(label(value,14,if(tint==ink)muted else tint,true).apply {
        maxWidth=(resources.displayMetrics.widthPixels*.36f).toInt();gravity=Gravity.END;maxLines=3;ellipsize=TextUtils.TruncateAt.END
    },lp(-2,-2).apply{marginStart=dp(6)})
    if(action!=null)r.addView(SymbolView(this,"right",alphaOf(muted,.76f),16),lp(dp(20),dp(22)))
    box.addView(r,lp())
}
internal fun MainActivity.toggle(box:LinearLayout,title:String,sub:String,checked:Boolean,enabled:Boolean=true,change:(Boolean)->Unit){
    line(box)
    val r=horizontal().apply {minimumHeight=dp(58);alpha=if(enabled)1f else .56f;setPadding(dp(18),dp(9),dp(17),dp(9))}
    r.addView(captions(title,sub,ink),lp(0,-2,1f).apply{marginEnd=dp(12)})
    val sw=Switch(this).apply{
        isChecked=checked;isEnabled=enabled;contentDescription=title;showText=false
        switchMinWidth=dp(49);thumbDrawable=round(Color.WHITE,14).apply{setSize(dp(25),dp(25))}
        trackDrawable=StateListDrawable().apply{
            fun track(color:Int)=round(color,16).apply{setSize(dp(50),dp(29))}
            addState(intArrayOf(android.R.attr.state_checked),track(accent));addState(intArrayOf(),track(mix(surface,ink,.23f)))
        }
        setOnCheckedChangeListener { button,newValue ->
            if(isEnabled && !busy)change(newValue)
            else if(button.isChecked!=checked)button.isChecked=checked
        }
    }
    r.addView(sw,lp(-2,dp(48)))
    if(enabled){r.background=pressed();r.setOnClickListener{sw.performClick()}}
    box.addView(r,lp())
}
internal fun MainActivity.slider(box:LinearLayout,title:String,sub:String,value:Int,range:IntRange,step:Int=1,unit:String="",enabled:Boolean=true,change:(Int)->Unit){
    line(box)
    val r=column().apply{setPadding(dp(18),dp(14),dp(18),dp(3));alpha=if(enabled)1f else .58f}
    val h=horizontal();h.addView(label(title,15,ink,true),lp(0,-2,1f))
    val valText=label("$value$unit",15,accent,true);h.addView(valText,lp(-2,-2));r.addView(h,lp())
    if(sub.isNotEmpty())r.addView(label(sub,13,muted),lp().apply{topMargin=dp(5)})
    val seek=SeekBar(this).apply {
        max=((range.last-range.first)/step).coerceAtLeast(1);progress=((value-range.first)/step).coerceIn(0,max)
        isEnabled=enabled;contentDescription=title;progressTintList=ColorStateList.valueOf(accent);thumbTintList=ColorStateList.valueOf(accent)
        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            var held=false
            override fun onProgressChanged(s:SeekBar,p:Int,fromUser:Boolean){
                val n=range.first+p*step;valText.text="$n$unit"
                if(Build.VERSION.SDK_INT>=30)s.stateDescription=valText.text
                if(fromUser && !held && enabled)change(n)
            }
            override fun onStartTrackingTouch(s:SeekBar){held=true}
            override fun onStopTrackingTouch(s:SeekBar){held=false;if(enabled)change(range.first+s.progress*step)}
        })
    }
    r.addView(seek,lp(-1,dp(48)));box.addView(r,lp())
}
internal fun MainActivity.actionLabel(title:String,secondary:Boolean=false,enabled:Boolean=true,action:()->Unit)=
    label(title,16,if(secondary)accent else if(dark)bg else Color.WHITE,true).apply{
        gravity=Gravity.CENTER;minimumHeight=dp(52);isEnabled=enabled;alpha=if(enabled)1f else .48f
        background=pressed(if(secondary)mix(surface,accent,.09f) else accent,26);isFocusable=true
        setOnClickListener{if(isEnabled)action()};setPadding(dp(12),dp(9),dp(12),dp(9))
    }
internal fun MainActivity.button(title:String,enabled:Boolean=true,secondary:Boolean=false,action:()->Unit){
    page.addView(actionLabel(title,secondary,enabled,action),lp().apply{topMargin=dp(4);bottomMargin=dp(7)})
}

internal fun MainActivity.body(box:LinearLayout,text:String,size:Float=14f,color:Int=muted)=bodyText(box,text,size.roundToInt(),color)
