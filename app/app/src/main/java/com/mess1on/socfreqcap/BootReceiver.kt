package com.mess1on.socfreqcap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机兜底。
 *
 * 正常路径是 /data/adb/service.d/socfreqcap_app.sh（KernelSU / Magisk 开机以 root 执行），
 * 但个别版本/机型不跑，这里再补一次：只把同一个脚本后台拉起来，脚本自己有 flock 单实例。
 * 不在广播里做部署：解包几十个文件 + 跑安装脚本会超过广播时限。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val a = intent.action ?: return
        if (a != Intent.ACTION_BOOT_COMPLETED &&
            a != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            a != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        val pr = goAsync()
        Thread({
            try {
                Payload.ensureRunning()
            } catch (ignored: Throwable) {
            } finally {
                try {
                    pr.finish()
                } catch (ignored: Throwable) {
                }
            }
        }, "sf-boot").start()
    }
}
