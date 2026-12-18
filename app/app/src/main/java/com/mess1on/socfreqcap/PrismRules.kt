// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Resolve touch against measured slot centres, including odd widths and RTL order. */
internal fun dockPosition(x:Float,centres:FloatArray):Float {
    if(centres.size<2 || !x.isFinite())return 0f
    val direction=if(centres.last()>=centres.first())1f else -1f
    for(i in 1..centres.lastIndex){
        if((x-centres[i])*direction<=0){
            val delta=centres[i]-centres[i-1]
            return i-1f+if(delta==0f)0f else ((x-centres[i-1])/delta).coerceIn(0f,1f)
        }
    }
    return centres.lastIndex.toFloat()
}

internal enum class RefreshAction { WAIT, CONFIRM, RETRY, BOOK, LOGS, RELOAD }
internal fun refreshAction(page:String,preview:Boolean,ready:Boolean,busy:Boolean):RefreshAction=when {
    busy->RefreshAction.WAIT
    preview->RefreshAction.CONFIRM
    !ready->RefreshAction.RETRY
    page in listOf("apps","white","sleep")->RefreshAction.BOOK
    page=="logs"->RefreshAction.LOGS
    else->RefreshAction.RELOAD
}

internal enum class GuestOp(val path:String) {
    QUOTA("/ai/guest/quota"), TUNE("/ai/guest/tune"), KIN("/ai/kin-tune")
}

/** Only a fresh, confirmed server quota can suppress a NEW suggestion. */
internal class GuestUsage {
    private var day=""
    private var left=-1
    private var generation=0L
    var loading=false
        private set
    var message=""
        private set
    fun start():Long {loading=true;message="";return ++generation}
    fun consume() {generation++; loading=false; day="";left=-1;message=""}
    fun current(at:Long=System.currentTimeMillis()):Int? = left.takeIf{it in 0..3 && day==beijingDate(at)}
    fun text()=current()?.let{"今日剩余 $it / 3 次"}?:if(loading)"正在查询…" else "额度待确认"
    fun update(stamp:Long?,date:String?,remaining:Int,limit:Int,reason:String="") {
        if(stamp!=null && generation!=stamp)return
        generation++;loading=false;message=reason
        if(date!=null && remaining in 0..3 && limit==3){day=date;left=remaining}
    }
    fun canSend(retry:Boolean,at:Long=System.currentTimeMillis())=retry || current(at)!=0
    companion object {
        fun beijingDate(at:Long)=SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).apply{timeZone=TimeZone.getTimeZone("GMT+08:00")}.format(Date(at))
    }
}
