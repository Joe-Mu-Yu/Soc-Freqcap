package com.mess1on.socfreqcap;

import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

/**
 * 注入到 WebView 的原生对象（window.SOC_APP_NATIVE）。
 *
 * 只暴露两个方法：
 *  - modRoots()：告诉 WebUI 模块根在哪，避免它去 /data/adb/modules 下瞎找
 *  - execAsync(cmd, cbId)：跑一条 root 命令，完成后回调 window.__sfcb(cbId, json)
 *
 * 为什么是回调而不是让 exec 直接返回：addJavascriptInterface 只能返回基础类型，
 * 而 WebUI 需要 {code, stdout, stderr} 三样东西。同步阻塞 JS 线程等 su 也不行，
 * 一次 icons 批量取图就能把页面卡死十几秒。
 */
public final class Bridge {

    private final WebView webView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    public Bridge(WebView webView) {
        this.webView = webView;
    }

    @JavascriptInterface
    public void setDark(final int dark) {
        MainActivity a = MainActivity.CUR;
        if (a != null) a.fromWebDark(dark != 0);
    }

    @JavascriptInterface
    public void redeploy() {
        MainActivity a = MainActivity.CUR;
        if (a != null) a.fromWebRedeploy();
    }

    @JavascriptInterface
    public String modRoots() {
        return "/data/adb/modules";
    }

    @JavascriptInterface
    public void execAsync(final String cmd, final String cbId) {
        if (cmd == null || cbId == null) return;
        RootShell.exec(cmd, 120000, new RootShell.Callback() {
            @Override
            public void onResult(final RootShell.Result r) {
                String json;
                try {
                    json = new JSONObject()
                            .put("code", r.code)
                            .put("stdout", r.out == null ? "" : r.out)
                            .put("stderr", r.err == null ? "" : r.err)
                            .toString();
                } catch (Exception e) {
                    json = "{\"code\":-1,\"stdout\":\"\",\"stderr\":\"回调序列化失败\"}";
                }
                final String js = "window.__sfcb(" + JSONObject.quote(cbId) + "," + JSONObject.quote(json) + ")";
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            webView.evaluateJavascript(js, null);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        });
    }

    /** 无障碍服务是否已启用（关于页那一行用）。 */
    @JavascriptInterface
    public boolean accEnabled() {
        try {
            return GameWatchService.enabled(webView.getContext());
        } catch (Throwable e) {
            return false;
        }
    }

    /** 直接跳到系统的无障碍页面，省得用户自己翻菜单。 */
    @JavascriptInterface
    public void openAccSettings() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            webView.getContext().startActivity(i);
        } catch (Throwable ignored) {
        }
    }
}
