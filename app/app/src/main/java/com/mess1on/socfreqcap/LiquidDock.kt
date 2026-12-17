// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.animation.ValueAnimator
import android.graphics.*
import android.os.SystemClock
import android.view.*
import android.view.animation.PathInterpolator
import android.widget.*
import kotlin.math.*

/** Only samples our own scrolling layer, never the window, system or other apps.
 * The downsampled surface and both box-filter buffers survive scrolling. */
private class Refraction(val ui:MainActivity) {
    private lateinit var image:Bitmap
    private lateinit var from:IntArray
    private lateinit var scratch:IntArray
    private lateinit var capture:Canvas
    private val p=Paint(Paint.FILTER_BITMAP_FLAG)
    private val out=RectF()
    private var next=0L
    private var dirty=true
    fun changed(){dirty=true}
    fun render(c:Canvas,host:View){
        val w=host.width; val h=host.height
        val extra=ui.dp(15);val ratio=0.54f/ui.resources.displayMetrics.density
        val nx=max(8,((w+2*extra)*ratio).roundToInt());val ny=max(8,((h+2*extra)*ratio).roundToInt())
        if(!::image.isInitialized || image.width!=nx || image.height!=ny){
            image=Bitmap.createBitmap(nx,ny,Bitmap.Config.ARGB_8888);capture=Canvas(image)
            from=IntArray(nx*ny);scratch=IntArray(nx*ny);dirty=true;next=0L
        }
        val now=SystemClock.uptimeMillis()
        if(dirty && now>=next){
            next=now+33;dirty=false
            image.eraseColor(ui.bg)
            val count=capture.save()
            capture.scale(ratio,ratio)
            // Sample the stationary scene in container space before translating the scrolled content.
            if(ui.pagePaper!=null){
                val behind=capture.save()
                capture.translate((extra-host.left).toFloat(),(extra-host.top).toFloat())
                try{ui.container.background?.draw(capture)}finally{capture.restoreToCount(behind)}
            }
            val x=ui.scroll.left+ui.page.left-host.left+extra
            val y=ui.scroll.top+ui.page.top-ui.scroll.scrollY-host.top+extra
            capture.translate(x.toFloat(),y.toFloat())
            try { ui.page.draw(capture) } finally { capture.restoreToCount(count) }
            image.getPixels(from,0,nx,0,0,nx,ny)
            repeat(2){blur(nx,ny,1,nx,from,scratch);blur(ny,nx,nx,1,scratch,from)}
            // Refract toward the centre along the capsule's local surface normal.
            val r=h*.5f*ratio;val cy=ny*.5f;val mid=nx*.5f;val half=(w-h).coerceAtLeast(0)*.5f*ratio
            for(j in 0 until ny) for(i in 0 until nx){
                val dx=i-(i.toFloat().coerceIn(mid-half,mid+half));val dy=j-cy
                val d=sqrt(dx*dx+dy*dy);val t=((d-r+7f)/7f).coerceIn(0f,1f)
                val k=t*t*4f/max(1f,d)
                val u=(i-k*dx).roundToInt().coerceIn(0,nx-1);val v=(j-k*dy).roundToInt().coerceIn(0,ny-1)
                scratch[j*nx+i]=from[v*nx+u]
            }
            image.setPixels(scratch,0,nx,0,0,nx,ny)
        } else if(dirty) host.postInvalidateDelayed(next-now+1)
        out.set(-extra.toFloat(),-extra.toFloat(),w+extra.toFloat(),h+extra.toFloat())
        c.drawBitmap(image,null,out,p)
    }
    private fun blur(n:Int,lines:Int,stride:Int,pitch:Int,input:IntArray,output:IntArray){
        for(line in 0 until lines){
            val base=line*pitch;var r=0;var g=0;var b=0
            for(i in -8 until n){
                val a=input[base+(i+4).coerceIn(0,n-1)*stride]
                r+=a shr 16 and 255;g+=a shr 8 and 255;b+=a and 255
                if(i>=0){
                    output[base+i*stride]=Color.rgb(r/9,g/9,b/9)
                    val z=input[base+(i-4).coerceAtLeast(0)*stride]
                    r-=z shr 16 and 255;g-=z shr 8 and 255;b-=z and 255
                }
            }
        }
    }
}

internal class LiquidDock(val ui:MainActivity):LinearLayout(ui){
    private val blur=Refraction(ui)
    private val items=listOf("概览" to "home","策略" to "sliders","应用" to "app","设置" to "gear")
    private val blend=DockBlend(items.size)
    private val fadeCurve=PathInterpolator(.22f,.05f,.25f,1f)
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var highlighted=-1
    private val icons=mutableListOf<SymbolView>()
    private val labels=mutableListOf<TextView>()
    private val edge=ui.dp(5)
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip=Path();private val rect=RectF();private val lens=RectF()
    private var shine:Shader?=null
    private var tint:Shader?=null
    private var anim:ValueAnimator?=null
    private var start=0f;private var startY=0f;private var dragged=false
    private var blurOk=true
    init {
        setWillNotDraw(false);orientation=HORIZONTAL;setPadding(edge,edge,edge,edge)
        outlineProvider=object:ViewOutlineProvider(){override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,v.height*.5f)}}
        elevation=ui.dp(9).toFloat()
        items.forEachIndexed { i,(name,icon) ->
            val b=LinearLayout(ui).apply {
                orientation=VERTICAL
                gravity=Gravity.CENTER
                isFocusable=true
                contentDescription=name
                setOnClickListener { ui.tab(i) }
                val mark=SymbolView(ui,icon,ui.muted,23)
                icons.add(mark)
                addView(mark,LayoutParams(LayoutParams.MATCH_PARENT,ui.dp(26)))
                // A vertical LinearLayout gives an unspecified child MATCH_PARENT width.
                // Centre the glyphs *inside* that width, not just the TextView itself.
                val title=ui.label(name,12,ui.muted,true).apply {
                    isSingleLine=true
                    gravity=Gravity.CENTER
                    textAlignment=View.TEXT_ALIGNMENT_CENTER
                    setPadding(0,ui.dp(2),0,0)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                labels.add(title)
                addView(title,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
            }
            addView(b,LayoutParams(0,-1,1f))
        }
    }
    private val centres=FloatArray(items.size)
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
        super.onLayout(changed,l,t,r,b)
        for(i in centres.indices){
            val slot=getChildAt(i)
            centres[i]=(slot.left+slot.right)*.5f
        }
        if(changed)blur.changed()
    }
    fun changed(){blur.changed();invalidate()}
    private fun updateLabels(index:Int){
        if(highlighted==index)return
        highlighted=index
        icons.indices.forEach { k ->
            val c=if(index==k)ui.accent else ui.muted
            getChildAt(k).isSelected=k==index;icons[k].tone=c;labels[k].setTextColor(c)
        }
    }
    private fun stopFade(){
        anim?.removeAllUpdateListeners();anim?.cancel();anim=null
    }
    fun settle(i:Int){
        stopFade();dragged=false
        blend.snap(i);updateLabels(i);invalidate()
    }
    fun select(i:Int,smooth:Boolean){
        // A data refresh must not restart or snap an in-flight gesture or tab fade.
        if(!smooth && (dragged || highlighted==i))return
        if(!ui.motion || width==0 || !smooth){settle(i);return}
        if(!blend.tracking && highlighted==i && blend.target==i)return
        stopFade();updateLabels(i)
        if(!blend.begin(i,true)){invalidate();return}
        anim=ValueAnimator.ofFloat(0f,1f).apply {
            duration=CalmMotion.DOCK_MS;interpolator=fadeCurve
            addUpdateListener{blend.frame(it.animatedValue as Float);invalidate()}
            start()
        }
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        val unit=resources.displayMetrics.density*.35f
        rect.set(unit,unit,w-unit,h-unit);clip.reset();clip.addRoundRect(rect,h*.5f,h*.5f,Path.Direction.CW)
        val light=Color.WHITE
        shine=LinearGradient(0f,0f,w.toFloat(),h.toFloat(),intArrayOf(alphaOf(light,.96f),alphaOf(light,.15f),alphaOf(light,.7f),alphaOf(light,.28f)),null,Shader.TileMode.CLAMP)
        val c=ui.surface
        tint=LinearGradient(0f,0f,0f,h.toFloat(),alphaOf(c,.81f),alphaOf(c,if(ui.dark).7f else .59f),Shader.TileMode.CLAMP)
        changed()
    }
    override fun onDraw(c:Canvas){
        val count=c.save();c.clipPath(clip)
        if(ui.glass && blurOk)try{blur.render(c,this)}catch(_:RuntimeException){blurOk=false}
        p.style=Paint.Style.FILL;p.color=ui.surface
        if(ui.glass && blurOk)p.shader=tint
        c.drawRect(rect,p);p.shader=null
        // Never slide through intermediate destinations. Only mix the source and target slots.
        if(ui.glass){
            p.style=Paint.Style.STROKE;p.strokeWidth=resources.displayMetrics.density*.85f
            p.color=Color.WHITE;p.shader=shine;p.alpha=if(ui.dark)92 else 255
            c.drawRoundRect(rect,height*.5f,height*.5f,p)
            p.shader=null
        }
        val selectedTint=mix(ui.surface,ui.accent,if(ui.dark).18f else .125f)
        for(i in items.indices){
            val weight=blend[i]
            if(weight<=0f)continue
            val slot=getChildAt(i)
            lens.set(slot.left.toFloat(),edge.toFloat(),slot.right.toFloat(),(height-edge).toFloat())
            val radius=lens.height()*.5f
            p.style=Paint.Style.FILL;p.color=selectedTint
            p.alpha=((if(ui.glass)216 else 255)*weight).roundToInt()
            c.drawRoundRect(lens,radius,radius,p)
            if(ui.glass){
                p.style=Paint.Style.STROKE;p.color=Color.WHITE;p.shader=shine
                p.alpha=((if(ui.dark)48 else 200)*weight).roundToInt()
                c.drawRoundRect(lens,radius,radius,p);p.shader=null
            }
        }
        c.restoreToCount(count)
    }
    private fun trackFinger(x:Float){
        val slot=dockPosition(x,centres)
        blend.track(if(ui.motion)slot else slot.roundToInt().toFloat())
        invalidate()
    }
    override fun onInterceptTouchEvent(ev:MotionEvent):Boolean {
        when(ev.actionMasked){
            MotionEvent.ACTION_DOWN->{start=ev.x;startY=ev.y;dragged=false}
            MotionEvent.ACTION_MOVE->if(width>0 && ev.pointerCount==1 && CalmMotion.dragStarts(ev.x-start,ev.y-startY,slop)){
                stopFade();dragged=true;trackFinger(ev.x);return true
            }
        }
        return false
    }
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if(!dragged)return super.onTouchEvent(e)
        when(e.actionMasked){
            MotionEvent.ACTION_MOVE->trackFinger(e.x)
            MotionEvent.ACTION_UP->{
                dragged=false
                val next=dockPosition(e.x,centres).roundToInt()
                // Returning to the starting slot is not a re-tap; do not jump to the top.
                if(next==ui.index)select(next,true) else ui.tab(next)
            }
            MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN->{dragged=false;select(ui.index,true)}
        }
        return true
    }
    override fun onDetachedFromWindow(){stopFade();super.onDetachedFromWindow()}
}
