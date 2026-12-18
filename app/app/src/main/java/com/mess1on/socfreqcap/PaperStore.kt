// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.annotation.TargetApi
import android.content.ContentResolver
import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import java.io.*
import java.util.concurrent.Executors
import kotlin.math.*

internal data class Paper(val picture:Bitmap, val display:Bitmap, val style:PaperStyle)

/** Accessed only on the background lane. Never store the picker URI or the original file. */
internal object PaperStore {
    val worker = Executors.newSingleThreadExecutor { r -> Thread(r,"Soc-wallpaper").apply {isDaemon=true} }
    private fun file(context:Context):AtomicFile {
        val name = if (BuildConfig.SOC_PREVIEW) "prism-background-v1" else "soc-background-v1"
        return AtomicFile(File(context.noBackupFilesDir, name))
    }

    fun load(context:Context, lowRam:Boolean):Paper? {
        val store=file(context)
        val input=try { store.openRead() } catch (_: FileNotFoundException) { return null }
        return DataInputStream(BufferedInputStream(input)).use { stream ->
            val style=PaperStyle.read(stream)
            val size=stream.readInt()
            require(size in 1..IMAGE_LIMIT)
            val encoded=ByteArray(size);stream.readFully(encoded)
            val info=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(encoded,0,encoded.size,info)
            require(info.outWidth>0 && info.outHeight>0)
            val (w,h)=paperSize(info.outWidth,info.outHeight,lowRam)
            require(info.outWidth<=w+1 && info.outHeight<=h+1)
            val b=checkNotNull(BitmapFactory.decodeByteArray(encoded,0,encoded.size)) {"背景副本无法读取"}
            Paper(b,soften(b,style.blur),style)
        }
    }
    fun save(context:Context, paper:Paper?) {
        val store=file(context)
        if(paper==null){
            store.delete()
            check(!store.baseFile.exists() && !File(store.baseFile.path+".bak").exists())
            return
        }
        val stream=store.startWrite()
        try {
            val dos=DataOutputStream(BufferedOutputStream(stream))
            paper.style.write(dos)
            // Store one scaled, metadata-free image and its settings in the same transaction.
            val bytes=ByteArrayOutputStream()
            val format=if(paper.picture.hasAlpha())Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            check(paper.picture.compress(format,94,bytes)) {"背景保存失败"}
            check(bytes.size() in 1..IMAGE_LIMIT) {"图片副本过大"}
            dos.writeInt(bytes.size());bytes.writeTo(dos)
            dos.flush();stream.fd.sync();store.finishWrite(stream)
        } catch(t:Throwable){store.failWrite(stream);throw t}
    }

    fun importPhoto(context:Context,uri:Uri,lowRam:Boolean):Bitmap {
        require(uri.scheme==ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()) {"请通过系统选择器选图"}
        val tmp=File.createTempFile("soc-pick-",".tmp",context.cacheDir)
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)){"无法读取这张图片"}.use {input ->
                tmp.outputStream().use {output -> copyPicture(input,output)}
            }
            return if(Build.VERSION.SDK_INT>=28)modern(tmp,lowRam) else legacy(tmp,lowRam)
        } finally { tmp.delete() }
    }

    @TargetApi(28)
    private fun modern(file:File,lowRam:Boolean):Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){ decoder,info,_->
        val (w,h)=paperSize(info.size.width,info.size.height,lowRam)
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.setTargetSize(w,h)
    }

    private fun legacy(file:File,lowRam:Boolean):Bitmap {
        val info=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,info)
        val (w,h)=paperSize(info.outWidth,info.outHeight,lowRam)
        val orientation=runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) }.getOrDefault(1)
        val options=BitmapFactory.Options().apply{
            inSampleSize=1
            while(info.outWidth/inSampleSize>w || info.outHeight/inSampleSize>h)inSampleSize*=2
            inPreferredConfig=Bitmap.Config.ARGB_8888
        }
        val bitmap=checkNotNull(BitmapFactory.decodeFile(file.path,options)){"不支持这张图片"}
        val m=Matrix()
        when(orientation){
            2->m.setScale(-1f,1f)
            3->m.setRotate(180f)
            4->m.setScale(1f,-1f)
            5->{m.setRotate(90f);m.postScale(-1f,1f)}
            6->m.setRotate(90f)
            7->{m.setRotate(-90f);m.postScale(-1f,1f)}
            8->m.setRotate(-90f)
            else->return bitmap
        }
        return Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,m,true)
    }

    /** Keep the full resolution for sharp images. A blurred wallpaper needs far fewer pixels. */
    fun soften(source:Bitmap,level:Int):Bitmap {
        if(level==0)return source
        val ratio=min(1f,640f/max(source.width,source.height))
        val w=max(1,(source.width*ratio).roundToInt());val h=max(1,(source.height*ratio).roundToInt())
        val scaled=Bitmap.createScaledBitmap(source,w,h,true)
        val px=IntArray(w*h);scaled.getPixels(px,0,w,0,0,w,h)
        if(scaled!==source)scaled.recycle()
        if(source.hasAlpha())for(i in px.indices){
            val p=px[i];val a=p ushr 24
            px[i]=Color.argb(a,Color.red(p)*a/255,Color.green(p)*a/255,Color.blue(p)*a/255)
        }
        softenPixels(px,w,h,max(1,(level*max(w,h)/640f).roundToInt()))
        if(source.hasAlpha())for(i in px.indices){
            val p=px[i];val a=p ushr 24
            if(a>0)px[i]=Color.argb(a,min(255,Color.red(p)*255/a),min(255,Color.green(p)*255/a),min(255,Color.blue(p)*255/a))
        }
        return Bitmap.createBitmap(px,w,h,Bitmap.Config.ARGB_8888)
    }
}
