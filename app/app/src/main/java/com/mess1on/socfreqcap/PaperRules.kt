// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import java.io.DataInput
import java.io.DataOutput
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.*

internal enum class PaperTarget(val title: String) {
    PAGES("页面背景"), HERO("仅首页主卡"), BOTH("页面和首页主卡")
}

internal data class PaperStyle(
    val target: PaperTarget = PaperTarget.PAGES,
    val visible: Int = 60,
    val blur: Int = 0,
    val cards: Int = 91,
    val focusX: Int = 50,
    val focusY: Int = 50
) {
    init {
        require(visible in 10..100 && blur in 0..24 && cards in 78..100)
        require(focusX in 0..100 && focusY in 0..100)
    }
    fun write(out: DataOutput) = with(out) {
        writeInt(0x534F4301)
        writeByte(target.ordinal); writeByte(visible); writeByte(blur); writeByte(cards)
        writeByte(focusX); writeByte(focusY)
    }
    companion object {
        fun read(input: DataInput): PaperStyle = with(input) {
            require(readInt() == 0x534F4301)
            val target = requireNotNull(PaperTarget.entries.getOrNull(readUnsignedByte()))
            PaperStyle(target, readUnsignedByte(), readUnsignedByte(), readUnsignedByte(), readUnsignedByte(), readUnsignedByte())
        }
    }
}

internal const val IMAGE_LIMIT = 32 * 1024 * 1024
internal fun copyPicture(input: InputStream, output: OutputStream, limit:Int=IMAGE_LIMIT) {
    val buf = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val count = input.read(buf)
        if (count < 0) break
        check(count > 0 && count <= limit - total) { "图片过大或无法读取，请选择 32 MB 以内的图片" }
        output.write(buf, 0, count)
        total += count
    }
    check(total > 0) { "图片为空" }
}

internal fun paperSize(w: Int, h: Int, lowRam: Boolean): Pair<Int, Int> {
    require(w in 1..32768 && h in 1..32768 && w.toLong() * h <= 160_000_000L) { "图片尺寸不支持" }
    val edge = if (lowRam) 1440.0 else 2304.0
    val area = if (lowRam) 1_130_000.0 else 2_800_000.0
    val scale = minOf(1.0, edge / max(w, h), sqrt(area / w / h))
    return max(1, (w * scale).toInt()) to max(1, (h * scale).toInt())
}

internal data class PaperRect(val x:Float,val y:Float,val w:Float,val h:Float)
/** Cover without stretching. Focus is the percentage of available pan, not a pixel offset. */
internal fun paperRect(srcW:Int,srcH:Int,dstW:Int,dstH:Int,style:PaperStyle):PaperRect {
    require(minOf(srcW,srcH,dstW,dstH)>0)
    val scale = max(dstW.toFloat()/srcW, dstH.toFloat()/srcH)
    val w = max(dstW.toFloat(), srcW*scale); val h = max(dstH.toFloat(),srcH*scale)
    return PaperRect((dstW-w)*style.focusX/100f, (dstH-h)*style.focusY/100f, w, h)
}

/** Sliding window, edge replication. Premultiply on transparent inputs before calling. */
internal fun softenPixels(pixels:IntArray,width:Int,height:Int,radius:Int){
    require(width>0 && height>0 && width.toLong()*height==pixels.size.toLong() && radius in 0..64)
    if(radius==0)return
    val tmp=IntArray(pixels.size)
    val n=radius*2+1
    fun pass(src:IntArray, dst:IntArray, count:Int, length:Int, step:Int, pitch:Int){
        for(line in 0 until count){
            val base=line*pitch
            var a=0;var r=0;var g=0;var b=0
            for(i in -2*radius until length){
                val p=src[base+(i+radius).coerceIn(0,length-1)*step]
                a+=p ushr 24;r+=(p ushr 16) and 255;g+=(p ushr 8) and 255;b+=p and 255
                if(i<0)continue
                dst[base+i*step]=(((a+radius)/n) shl 24) or (((r+radius)/n) shl 16) or (((g+radius)/n) shl 8) or ((b+radius)/n)
                val q=src[base+(i-radius).coerceAtLeast(0)*step]
                a-=q ushr 24;r-=(q ushr 16) and 255;g-=(q ushr 8) and 255;b-=q and 255
            }
        }
    }
    repeat(2){
        pass(pixels,tmp,height,width,1,width)
        pass(tmp,pixels,width,height,width,1)
    }
}
