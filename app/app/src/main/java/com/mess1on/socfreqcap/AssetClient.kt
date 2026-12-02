package com.mess1on.socfreqcap

import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * 把 APK 里的 WebUI 以 https://appassets.local/ 的形式提供给 WebView。
 *
 * 为什么不用 file://：file:// 源下 localStorage 默认被禁用，而 WebUI 用它存主题；
 * 现代 WebView 对 file:// 的 XHR/模块加载限制也越来越多。用假 https 源，
 * 页面看到的是正常同源环境，行为与管理器里的 WebUI 一致。
 */
class AssetClient(private val ctx: Context) : WebViewClient() {

    companion object {
        const val ORIGIN = "https://appassets.local"
        const val HOME = "$ORIGIN/webroot/index.html"

        /**
         * 桥必须叫 kernelsu：WebUI 的 exec() 按 kernelsu → ksu → mm → magisk 挑接口，
         * 名字对不上就走不到 Promise 分支。
         */
        private fun buildShim(): String = """
            (function(){
              if(typeof SOC_APP_NATIVE==='undefined'){return;}
              var R='';try{R=SOC_APP_NATIVE.modRoots()||'';}catch(e){R='';}
              window.SOC_APP={modRoots:function(){return R;}};
              var cbs={};
              window.__sfcb=function(id,json){
                var f=cbs[id];if(!f){return;}delete cbs[id];
                var o;try{o=JSON.parse(json);}catch(e){o={code:-1,stdout:'',stderr:'回调数据损坏'};}
                f(o);
              };
              window.kernelsu={exec:function(cmd){
                return new Promise(function(res){
                  var id='sf'+Math.random().toString(36).slice(2);
                  cbs[id]=res;
                  try{SOC_APP_NATIVE.execAsync(String(cmd),id);}
                  catch(e){delete cbs[id];res({code:-1,stdout:'',stderr:String(e)});}
                });
              }};
            })();
        """.trimIndent()
    }

    private val injectJs: String = buildShim()

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val u = request.url ?: return null
        val scheme = u.scheme
        val host = u.host
        if (scheme != "https" || host != "appassets.local") return null

        var path = u.path
        if (path.isNullOrEmpty() || path == "/") path = "/webroot/index.html"
        if (path.contains("..")) return notFound()

        val assetPath = "module$path"
        return try {
            if (path.endsWith("/index.html")) {
                val html = readAsset(assetPath) ?: return notFound()
                val out = inject(html)
                val headers = HashMap<String, String>()
                headers["Cache-Control"] = "no-store"
                WebResourceResponse(
                    "text/html", "utf-8",
                    ByteArrayInputStream(out.toByteArray(Charsets.UTF_8))
                ).apply { responseHeaders = headers }
            } else {
                val input: InputStream = ctx.assets.open(assetPath, AssetManager.ACCESS_STREAMING)
                WebResourceResponse(mimeOf(path), null, input)
            }
        } catch (e: IOException) {
            notFound()
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        openOutside(request.url)

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
        openOutside(Uri.parse(url))

    /**
     * 页面里的外链交给系统浏览器：应用没有 INTERNET 权限，WebView 内打开只会白屏；
     * 关于页的作者卡片是 target="_blank"，不拦会变成"点了没反应"。
     */
    private fun openOutside(u: Uri?): Boolean {
        if (u == null) return true
        val scheme = (u.scheme ?: "").lowercase()
        if (scheme == "https" && u.host == "appassets.local") return false
        if (scheme == "http" || scheme == "https" || scheme == "mailto" || scheme == "tel") {
            try {
                val i = Intent(Intent.ACTION_VIEW, u)
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (ignored: Exception) {
                // 没有浏览器 / 没有处理该 scheme 的应用：什么都不做
            }
        }
        return true
    }

    private fun notFound(): WebResourceResponse = WebResourceResponse(
        "text/plain", "utf-8",
        ByteArrayInputStream("not found".toByteArray())
    )

    private fun readAsset(assetPath: String): String? {
        var input: InputStream? = null
        return try {
            input = ctx.assets.open(assetPath, AssetManager.ACCESS_STREAMING)
            val b = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                b.write(buf, 0, n)
            }
            String(b.toByteArray(), Charsets.UTF_8)
        } catch (e: IOException) {
            null
        } finally {
            try {
                input?.close()
            } catch (ignored: Exception) {
            }
        }
    }

    /** 在 <head> 之后插入桥；找不到 head 就插在最前面，宁可早不要晚。 */
    private fun inject(html: String): String {
        val tag = "<script>$injectJs</script>"
        val i = html.indexOf("<head>")
        return if (i >= 0) {
            val at = i + "<head>".length
            html.substring(0, at) + tag + html.substring(at)
        } else {
            tag + html
        }
    }

    private fun mimeOf(path: String): String {
        val p = path.lowercase()
        return when {
            p.endsWith(".html") || p.endsWith(".htm") -> "text/html"
            p.endsWith(".js") -> "application/javascript"
            p.endsWith(".css") -> "text/css"
            p.endsWith(".png") -> "image/png"
            p.endsWith(".jpg") || p.endsWith(".jpeg") -> "image/jpeg"
            p.endsWith(".webp") -> "image/webp"
            p.endsWith(".svg") -> "image/svg+xml"
            p.endsWith(".json") -> "application/json"
            else -> "application/octet-stream"
        }
    }
}
