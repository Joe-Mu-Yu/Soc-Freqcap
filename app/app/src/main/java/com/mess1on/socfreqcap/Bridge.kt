package com.mess1on.socfreqcap

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * 注入到 WebView 的原生对象（window.SOC_APP_NATIVE）。
 *
 *  - modRoots()：告诉 WebUI 模块根在哪
 *  - execAsync(cmd, cbId)：跑一条 root 命令，完成后回调 window.__sfcb(cbId, json)
 *
 * 用回调而不是让 exec 直接返回：addJavascriptInterface 只能返回基础类型，
 * 而 WebUI 需要 {code, stdout, stderr} 三样东西；同步阻塞 JS 线程等 su 也不行。
 */
class Bridge(private val webView: WebView) {

    private val ui = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun setDark(dark: Int) {
        MainActivity.CUR?.fromWebDark(dark != 0)
    }

    @JavascriptInterface
    fun redeploy() {
        MainActivity.CUR?.fromWebRedeploy()
    }

    @JavascriptInterface
    fun modRoots(): String = "/data/adb/modules"

    @JavascriptInterface
    fun execAsync(cmd: String?, cbId: String?) {
        if (cmd == null || cbId == null) return
        android.util.Log.i("SocExec", "call " + cbId + " :: " + cmd.take(120))
        RootShell.exec(cmd, 8000) { r ->
            android.util.Log.i("SocExec", "ret " + cbId + " code=" + r.code + " out=" + (r.out ?: "").take(80) + " err=" + (r.err ?: "").take(80))
            val json = try {
                JSONObject()
                    .put("code", r.code)
                    .put("stdout", r.out ?: "")
                    .put("stderr", r.err ?: "")
                    .toString()
            } catch (e: Exception) {
                """{"code":-1,"stdout":"","stderr":"回调序列化失败"}"""
            }
            /* 函数名里带 cbId：原来用 window.__sfcb(id, json) 查表，
               实测回调到了但表里找不到对应 id（页面可能重载过），
               改成"一调用一个全局函数"，不存在查不到的情况。 */
            val fn = "__sfcb_" + cbId
            val js = "window['" + fn + "'] && window['" + fn + "'](" + JSONObject.quote(json) + ")"
            ui.post {
                try {
                    android.util.Log.i("SocExec", "eval " + js.take(100))
                    webView.evaluateJavascript(js, null)
                } catch (ignored: Throwable) {
                }
            }
        }
    }

    /** 当前是否演示模式（未安装模块）。 */
    @JavascriptInterface
    fun isDemo(): Boolean = MainActivity.CUR?.isDemoMode() ?: false

    /** 本机已安装的第三方应用：pkg\t名称，一行一个。 */
    @JavascriptInterface
    fun apps(): String {
        return try {
            val pm = webView.context.packageManager
            pm.getInstalledApplications(0)
                .filter { (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.packageName + "\t" + pm.getApplicationLabel(it).toString() }
                .sorted()
                .joinToString("\n")
        } catch (e: Throwable) {
            ""
        }
    }

    /** 应用图标：模块没装时 WebUI 也能显示真实图标。 */
    @JavascriptInterface
    fun iconOf(pkg: String?): String {
        if (pkg.isNullOrEmpty()) return ""
        return try {
            val ctx = webView.context
            val d = ctx.packageManager.getApplicationIcon(pkg)
            val w = d.intrinsicWidth.coerceAtLeast(1)
            val h = d.intrinsicHeight.coerceAtLeast(1)
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            d.setBounds(0, 0, w, h)
            d.draw(c)
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, out)
            bmp.recycle()
            "data:image/png;base64," + android.util.Base64.encodeToString(
                out.toByteArray(), android.util.Base64.NO_WRAP
            )
        } catch (e: Throwable) {
            ""
        }
    }

    /** 无障碍服务是否已启用（关于页那一行用）。 */
    @JavascriptInterface
    fun accEnabled(): Boolean {
        return try {
            GameWatchService.enabled(webView.context)
        } catch (e: Throwable) {
            false
        }
    }

    /** 直接跳到系统的无障碍页面。 */
    @JavascriptInterface
    fun openAccSettings() {
        try {
            val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            webView.context.startActivity(i)
        } catch (ignored: Throwable) {
        }
    }
}
