package com.mess1on.socfreqcap;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodManager;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * 游戏识别：把"当前前台是谁"告诉守护。
 *
 * 为什么不用守护原来的探测：厂商 ROM 上 top-app cpuset 和 dumpsys 都可能拿不到
 * 真正的前台包。实测某台机器在游戏里一直报 com.android.incallui —— 于是
 * "游戏在前台"永远不成立，游戏里也照常限频，这是用户能直接感觉到的错。
 *
 * 无障碍服务的 TYPE_WINDOW_STATE_CHANGED 带的是系统认的窗口包名，最可靠，
 * 而且不需要读窗口内容（见 res/xml/accessibility_service_config.xml 里
 * canRetrieveWindowContent=false）。
 *
 * 通信方式：写自己 files 目录下的 fg_acc（一行包名）。守护以 root 身份读，
 * 用 mtime 判断新鲜度；服务每 20 秒刷一次 mtime 当心跳，这样"长时间停在
 * 同一屏"不会被误判成服务已停。服务被关/被杀后文件不再更新，守护自动回退
 * 原有探测，不会卡在旧的包名上。
 */
public class GameWatchService extends AccessibilityService {

    /** 与 socfreqd.c 的 FG_ACC_FILE 最后一段必须一致。 */
    public static final String FILE_NAME = "fg_acc";
    private static final long HEARTBEAT_MS = 20000;
    private static final String TAG = "sf-acc";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String lastPkg;
    /** 这些包频繁触发窗口事件却不是"前台应用"，推了会盖掉真实前台。 */
    private final java.util.Set<String> ignore = new java.util.HashSet<>();
    private PowerManager power;

    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (interactive()) {
                /* 先重新枚举窗口：万一切换瞬间的事件被系统丢掉，盲推 lastPkg 会让守护
                   一直以为"前台没变"。枚举到不同就按新的推，相同才只刷新鲜度。 */
                String cur = mainAppFromWindows();
                if (cur != null && !cur.equals(lastPkg)) write(cur, false);
                else if (lastPkg != null) write(lastPkg, true);
            }
            ui.postDelayed(this, HEARTBEAT_MS);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        ignore.add("com.android.systemui");
        ignore.add("com.oplus.systemui");
        ignore.add("com.coloros.systemui");
        ignore.add("android");
        ignore.add("com.android.intentresolver");
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null)
                for (android.view.inputmethod.InputMethodInfo i : imm.getInputMethodList())
                    ignore.add(i.getPackageName());
        } catch (Throwable ignored) {
        }
        power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        ui.removeCallbacks(heartbeat);
        ui.post(heartbeat);
    }

    /**
     * 主应用 = 所有应用窗口里面积最大的那个。
     * 只看事件包名会被浮窗/对话框/输入法骗到；按面积选才是"用户正在看的那个界面"。
     */
    private String mainAppFromWindows() {
        java.util.List<AccessibilityWindowInfo> ws;
        try {
            ws = getWindows();
        } catch (Throwable t) {
            return null;
        }
        if (ws == null) return null;
        String best = null;
        long bestArea = 0;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            CharSequence p = root.getPackageName();
            if (p == null) continue;
            String pkg = p.toString();
            if (shouldIgnore(pkg)) continue;
            Rect r = new Rect();
            w.getBoundsInScreen(r);
            long area = (long) r.width() * r.height();
            if (area > bestArea) {
                bestArea = area;
                best = pkg;
            }
        }
        return best;
    }

    private boolean shouldIgnore(String pkg) {
        if (pkg == null || pkg.length() == 0 || pkg.indexOf('.') < 0) return true;
        if (pkg.equals(getPackageName())) return true;
        return ignore.contains(pkg);
    }

    private boolean interactive() {
        try {
            return power == null || power.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        if (!interactive()) return;                 // 息屏不推：前台不会变，白唤醒守护
        String pkg = mainAppFromWindows();
        if (pkg == null) {
            CharSequence p = event.getPackageName();
            if (p == null || shouldIgnore(p.toString())) return;
            pkg = p.toString();
        }
        write(pkg, false);
    }

    @Override
    public void onInterrupt() {
        // 不需要反馈，也没有中断时的清理动作
    }

    @Override
    public void onDestroy() {
        ui.removeCallbacks(heartbeat);
        super.onDestroy();
    }

    private void write(String pkg, boolean heartbeatOnly) {
        if (pkg == null || pkg.length() == 0) return;
        if (!heartbeatOnly && pkg.equals(lastPkg)) return;   // 同一屏不重复写
        lastPkg = pkg;
        FileOutputStream out = null;
        try {
            /* 先写临时文件再 rename：守护是另一个进程，直接截断重写会让它
               正好读到 0 字节，被判成"无障碍文件不可用"而回退到 dumpsys。 */
            File dir = getFilesDir();
            File tmp = new File(dir, FILE_NAME + ".tmp");
            out = new FileOutputStream(tmp);
            out.write((pkg + "\n").getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            out = null;
            if (!tmp.renameTo(new File(dir, FILE_NAME))) {
                Log.w(TAG, "rename fg_acc 失败");
            }
        } catch (Exception e) {
            Log.w(TAG, "写前台包名失败", e);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * 这些包出现在窗口事件里时，用户其实还停在原来的应用上：
     * 输入法弹出、下拉通知栏、权限/系统对话框、厂商浮窗。
     * 记成前台会让守护误判"游戏已经退出"，进而在游戏里照常限频。
     */
    private static boolean isOverlayOrIme(String pkg) {
        if (pkg == null) return true;
        if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) return true;
        String p = pkg.toLowerCase(java.util.Locale.US);
        return p.contains("inputmethod") || p.contains(".ime")
                || p.contains("permissioncontroller") || p.contains("packageinstaller")
                || p.contains("settings.intelligence");
    }

    /** 服务是否已在系统里启用（给「游戏识别」面板显示状态用）。 */
    public static boolean enabled(Context c) {
        try {
            AccessibilityManager am = (AccessibilityManager)
                    c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (AccessibilityServiceInfo i : list) {
                if (i.getResolveInfo() == null || i.getResolveInfo().serviceInfo == null) continue;
                if (c.getPackageName().equals(i.getResolveInfo().serviceInfo.packageName)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** 最近一次写出去的包名（没写过返回空串），给面板显示用。 */
    public static String lastPkg(Context c) {
        try {
            File f = new File(c.getFilesDir(), FILE_NAME);
            if (!f.exists()) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[128];
            int n = in.read(b);
            in.close();
            if (n <= 0) return "";
            String s = new String(b, 0, n, "UTF-8").trim();
            int nl = s.indexOf('\n');
            return nl >= 0 ? s.substring(0, nl) : s;
        } catch (Exception e) {
            return "";
        }
    }
}
