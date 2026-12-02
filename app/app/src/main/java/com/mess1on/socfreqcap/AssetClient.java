package com.mess1on.socfreqcap;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 把 APK 里的 WebUI 以 https://appassets.local/ 的形式提供给 WebView。
 *
 * 为什么不用 file://：
 *  - file:// 源下 localStorage 默认被 WebView 禁用，而 WebUI 用它存主题与折叠状态；
 *  - 现代 WebView 对 file:// 的 XHR/模块加载限制越来越多。
 * 用一个假的 https 源，页面看到的是正常同源环境，行为和管理器里的 WebUI 一致。
 *
 * 注入点选在服务端拼（不是 onPageStarted + evaluateJavascript）：后者跟页面里的
 * 内联脚本抢时序，慢一点就会变成"桥还没定义、页面已经开始探测"，白白多等 3 秒重试。
 */
public final class AssetClient extends WebViewClient {

    public static final String ORIGIN = "https://appassets.local";
    public static final String HOME = ORIGIN + "/webroot/index.html";

    private final Context ctx;
    private final String injectJs;

    public AssetClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.injectJs = buildShim();
    }

    @Override
    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        Uri u = request.getUrl();
        if (u == null) return null;
        String host = u.getHost();
        String scheme = u.getScheme();
        if (!"https".equals(scheme) || !"appassets.local".equals(host)) return null;

        String path = u.getPath();
        if (path == null || path.length() == 0 || "/".equals(path)) path = "/webroot/index.html";
        if (path.contains("..")) return notFound();

        String assetPath = "module" + path;
        try {
            if (path.endsWith("/index.html")) {
                String html = readAsset(assetPath);
                if (html == null) return notFound();
                String out = inject(html);
                Map<String, String> h = new HashMap<String, String>();
                h.put("Cache-Control", "no-store");
                return new WebResourceResponse("text/html", "utf-8",
                        new ByteArrayInputStream(out.getBytes("UTF-8")));
            }
            InputStream in = ctx.getAssets().open(assetPath, android.content.res.AssetManager.ACCESS_STREAMING);
            return new WebResourceResponse(mimeOf(path), null, in);
        } catch (IOException e) {
            return notFound();
        }
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return openOutside(request.getUrl());
    }

    @SuppressWarnings("deprecation")
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
        return openOutside(Uri.parse(url));
    }

    /**
     * 页面里的外链交给系统浏览器。
     *
     * 两个原因必须拦：一是应用没有 INTERNET 权限，在 WebView 里打开只会白屏；
     * 二是关于页的作者卡片（「点击进入主页查看更新」）是 target="_blank" 的 <a>，
     * 不拦的话 WebView 会当成页面内跳转，用户看到的就是"点了没反应"。
     *
     * 返回 true = 这次导航我们自己处理了，WebView 不要再去加载。
     */
    private boolean openOutside(Uri u) {
        if (u == null) return true;
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        if (("https".equals(scheme)) && "appassets.local".equals(u.getHost())) {
            return false; // 自己的资源，交给 shouldInterceptRequest
        }
        if ("http".equals(scheme) || "https".equals(scheme)
                || "mailto".equals(scheme) || "tel".equals(scheme)) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, u);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {
                // 没有浏览器/没有处理该 scheme 的应用：什么都不做，别在 WebView 里打开
            }
        }
        return true;
    }

    private WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8",
                new ByteArrayInputStream("not found".getBytes()));
    }

    private String readAsset(String assetPath) {
        InputStream in = null;
        try {
            in = ctx.getAssets().open(assetPath, android.content.res.AssetManager.ACCESS_STREAMING);
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), "UTF-8");
        } catch (IOException e) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 在 <head> 之后插入桥；找不到 head 就插在最前面，宁可早不要晚。 */
    private String inject(String html) {
        String tag = "<script>" + injectJs + "</script>";
        int i = html.indexOf("<head>");
        if (i >= 0) {
            int at = i + "<head>".length();
            return html.substring(0, at) + tag + html.substring(at);
        }
        return tag + html;
    }

    private static String mimeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    /**
     * 桥必须叫 kernelsu：WebUI 里的 exec() 按这个优先级挑接口
     * (kernelsu → ksu → mm → magisk)，名字对不上就走不到 Promise 分支。
     */
    private static String buildShim() {
        return ""
                + "(function(){"
                + "if(typeof SOC_APP_NATIVE==='undefined'){return;}"
                + "var R='';try{R=SOC_APP_NATIVE.modRoots()||'';}catch(e){R='';}"
                + "window.SOC_APP={modRoots:function(){return R;}};"
                + "var cbs={};"
                + "window.__sfcb=function(id,json){var f=cbs[id];if(!f){return;}delete cbs[id];"
                + "var o;try{o=JSON.parse(json);}catch(e){o={code:-1,stdout:'',stderr:'回调数据损坏'};}f(o);};"
                + "window.kernelsu={exec:function(cmd){return new Promise(function(res){"
                + "var id='sf'+Math.random().toString(36).slice(2);cbs[id]=res;"
                + "try{SOC_APP_NATIVE.execAsync(String(cmd),id);}"
                + "catch(e){delete cbs[id];res({code:-1,stdout:'',stderr:String(e)});}});}};"
                + "})();";
    }
}
