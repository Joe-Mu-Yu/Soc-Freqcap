package com.mess1on.socfreqcap

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import java.io.File

/**
 * 参考 Kin：窗口切换先发提示，亮屏时定期复核；top-app 和输入焦点由守护交叉判断。
 * fg_acc 第一行是包名，仅窗口复核通过才加第二行 window。只取包名与窗口属性，不读文本。
 */
class GameWatchService : AccessibilityService() {
    companion object {
        const val FILE_NAME = "fg_acc"
        private const val HEARTBEAT_MS = 2_000L
        // 复核频率和文件续期分开：每 2 秒看窗口，约 4 秒续期，留 2 秒调度余量。
        private const val REFRESH_MS = 2 * HEARTBEAT_MS
        private const val FRESH_MS = 3 * HEARTBEAT_MS
        private const val EVAL_MS = 300L
        private const val SWITCH_MS = 900L
        private const val TAG = "sf-acc"
        private val PACKAGE = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")

        @Volatile
        var connected = false
            private set

        /** 只查当前用户授权的完整组件，不把同包其他服务、守护配置或旧文件当授权。 */
        fun authorization(c: Context): Boolean? = try {
            val services = Settings.Secure.getString(
                c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val target = ComponentName(c, GameWatchService::class.java)
            services.split(':').any { ComponentName.unflattenFromString(it) == target }
        } catch (_: Exception) {
            null
        }

        @JvmStatic
        fun enabled(c: Context): Boolean = authorization(c) == true

        /** 只改变控制面板在最近任务中的可见性，不结束任务，也不干预系统绑定。 */
        fun syncPanelRecents(c: Context) {
            if (BuildConfig.SOC_PREVIEW) return
            // 发起设置跳转后界面可能一直留在后台。临时断连不等于撤销授权。
            val hide = authorization(c) ?: return
            val panel = ComponentName(c, MainActivity::class.java)
            try {
                val manager = c.getSystemService(ActivityManager::class.java) ?: return
                for (task in manager.appTasks) {
                    val base = task.taskInfo?.baseIntent ?: continue
                    if (base.component != panel) continue
                    val hidden = (base.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0
                    if (hidden != hide) task.setExcludeFromRecents(hide)
                }
            } catch (e: RuntimeException) {
                // 划走任务或 ROM 拒绝修改时不影响识别，下一次打开面板再同步。
                Log.w(TAG, "无法更新最近任务卡片", e)
            }
        }

        @JvmStatic
        fun lastPkg(c: Context): String {
            if (!connected) return ""
            return try {
                val file = File(c.filesDir, FILE_NAME)
                if (System.currentTimeMillis() - file.lastModified() !in 0L..FRESH_MS) return ""
                file.bufferedReader().use { it.readLine() }.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private val power by lazy { getSystemService(Context.POWER_SERVICE) as PowerManager }
    private val hint by lazy { File(filesDir, FILE_NAME) }
    private val tmp by lazy { File(filesDir, "$FILE_NAME.tmp") }
    // 只发送短期场景信号，不保存窗口标题、控件内容、相机编号或扫码数据。
    private val scanFile by lazy { File(filesDir, "fg_camera") }
    private val scanTmp by lazy { File(filesDir, "fg_camera.tmp") }
    private var listeningFor: String? = null
    private var cameraCallback: CameraManager.AvailabilityCallback? = null
    private var scanAt = -5_000L
    private var scanKind = ""

    private fun scanPackage(pkg: String) = pkg == "com.tencent.mm" || pkg == "com.eg.android.AlipayGphone"

    private fun cameraHint(pkg: String, kind: String) {
        if (!running || !power.isInteractive || !scanPackage(pkg)) return
        val now = SystemClock.elapsedRealtime()
        if (now - scanAt < 800 && (scanKind == "scan" || scanKind == kind)) return
        runCatching {
            scanTmp.writeText("$pkg $kind $now\n")
            if (scanTmp.renameTo(scanFile)) { scanAt = now; scanKind = kind } else scanTmp.delete()
        }
    }

    private fun watchCamera(pkg: String?) {
        val next = pkg?.takeIf { scanPackage(it) }
        if (next == listeningFor) return
        val manager = getSystemService(CameraManager::class.java) ?: return
        cameraCallback?.let { runCatching { manager.unregisterAvailabilityCallback(it) } }
        cameraCallback = null
        listeningFor = next
        if (next == null) return
        // 不打开相机。系统通知只要求守护复核使用方，其他应用占用不能触发交权。
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) {
                if (cameraCallback === this && listeningFor == next) cameraHint(next, "probe")
            }
        }
        cameraCallback = callback
        runCatching { manager.registerAvailabilityCallback(callback, ui) }.onFailure {
            cameraCallback = null; listeningFor = null
        }
    }
    private var receiverRegistered = false
    private var running = false
    private var lastPkg: String? = null
    private var verified = false
    private var lastEvalMs = -EVAL_MS
    private var pendingEventPkg: String? = null
    private var pendingUntil = 0L
    private var staleWindowPkg: String? = null
    private val ignore = mutableSetOf(
        "com.android.systemui", "com.oplus.systemui", "com.coloros.systemui", "android",
        "com.android.incallui", "com.android.phone", "com.android.intentresolver",
        "com.omarea.vtools", "bin.mt.plus", "bin.mt.plus.canary",
        "com.tencent.wetype", "com.tencent.qqpinyin", "com.oplus.keyboard"
    )
    private val overlays = listOf("gamespace", "gameassist", "gameopt", "gamecenter", "oplus.games", "coloros.games")

    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!connected) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> stopScreenWork()
                Intent.ACTION_SCREEN_ON -> startScreenWork()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        syncPanelRecents(this)
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.inputMethodList.forEach { ignore.add(it.packageName) }
        } catch (_: Exception) {
        }
        if (!receiverRegistered) {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenEvents, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenEvents, filter)
            }
            receiverRegistered = true
        }
        startScreenWork()
    }

    private fun startScreenWork() {
        stopScreenWork()
        if (!connected || !power.isInteractive) return
        running = true
        ui.post(heartbeat)
    }

    private fun stopScreenWork() {
        running = false
        ui.removeCallbacks(heartbeat)
        ui.removeCallbacks(trailing)
        lastEvalMs = -EVAL_MS
        pendingEventPkg = null
        pendingUntil = 0L
        staleWindowPkg = null
        forgetHint()
        tmp.delete()
        watchCamera(null)
        scanAt = -5_000L; scanKind = ""
        scanFile.delete(); scanTmp.delete()
    }

    private fun disconnect() {
        connected = false
        syncPanelRecents(this)
        stopScreenWork()
        if (receiverRegistered) {
            unregisterReceiver(screenEvents)
            receiverRegistered = false
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // 系统中断反馈不等于服务断开。
    }

    private fun shouldIgnore(pkg: String): Boolean = pkg.length > 255 || !PACKAGE.matches(pkg) ||
        pkg in ignore || pkg.contains("inputmethod") || pkg.contains(".ime") ||
        pkg.contains("sogou") || pkg.contains("baidu.input") || pkg.contains("iflytek") ||
        overlays.any { pkg.contains(it) }

    /** 分屏优先看有焦点的主窗；不把画中画、小浮窗或副屏当主应用。 */
    @Suppress("DEPRECATION")
    private fun mainAppFromWindows(): String? {
        val ws = runCatching { windows }.getOrNull() ?: return null
        val screen = resources.displayMetrics.let { it.widthPixels.toLong() * it.heightPixels }
        val r = Rect()
        var best: String? = null
        var bestArea = 0L
        var focused: String? = null
        var focusedArea = 0L
        for (w in ws) {
            try {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                if (Build.VERSION.SDK_INT >= 30 && w.displayId != Display.DEFAULT_DISPLAY) continue
                if (Build.VERSION.SDK_INT >= 26 && w.isInPictureInPictureMode) continue
                w.getBoundsInScreen(r)
                val area = r.width().coerceAtLeast(0).toLong() * r.height().coerceAtLeast(0)
                if (area <= 0 || area * 5 < screen * 2) continue
                val root = w.root ?: continue
                val pkg = try {
                    root.packageName?.toString()
                } finally {
                    root.recycle()
                } ?: continue
                if (shouldIgnore(pkg)) continue
                if (area > bestArea) { bestArea = area; best = pkg }
                if (w.isFocused && area > focusedArea) { focusedArea = area; focused = pkg }
            } catch (_: Exception) {
                // 窗口可能在枚举过程中消失，继续检查其余窗口。
            } finally {
                runCatching { w.recycle() }
            }
        }
        return focused ?: best
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (!running || !connected) return
            evaluate(heartbeatOnly = true)
            if (running) ui.postDelayed(this, HEARTBEAT_MS)
        }
    }
    private val trailing = Runnable { evaluate(heartbeatOnly = false) }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || !running || event == null) return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        if (!power.isInteractive) return stopScreenWork()
        val now = SystemClock.uptimeMillis()
        // 窗口列表变化会携带旧窗口包名，只触发复核，绝不覆盖新切换事件。
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventTime >= pendingUntil - SWITCH_MS && now - event.eventTime in 0L until SWITCH_MS) {
            val pkg = event.packageName?.toString().orEmpty()
            if (scanPackage(pkg)) {
                val name = event.className?.toString().orEmpty().lowercase()
                if (name.contains("scanner") || name.contains("scanqrcode") || name.contains("qrcodescan") ||
                    name.contains("scanactivity") || name.contains("scan.ui.") || name.contains("captureactivity") ||
                    name.contains("cameraui") || name.contains("cameraactivity") || name.contains("scanentry")) {
                    cameraHint(pkg, "scan")
                }
            }
            if (!shouldIgnore(pkg) && pkg != pendingEventPkg && (pkg != lastPkg || !verified)) {
                pendingEventPkg = pkg
                pendingUntil = event.eventTime + SWITCH_MS
                if (verified) staleWindowPkg = lastPkg
                push(pkg, window = false)
                ui.removeCallbacks(trailing)
                ui.postAtTime(trailing, minOf(now + EVAL_MS, pendingUntil))
                return
            }
        }
        if (pendingEventPkg != null) return
        ui.removeCallbacks(trailing)
        val due = lastEvalMs + EVAL_MS
        if (due > now) ui.postAtTime(trailing, due) else evaluate(heartbeatOnly = false)
    }

    /** 动画期间旧窗口可能仍最大。短暂等待新窗口，超时撤回提示，不拿冲突快照反复续期。 */
    private fun evaluate(heartbeatOnly: Boolean) {
        if (!connected || !running) return
        if (!power.isInteractive) return stopScreenWork()
        val now = SystemClock.uptimeMillis()
        lastEvalMs = now
        val cur = mainAppFromWindows()
        if (!power.isInteractive) return stopScreenWork()
        val eventPkg = pendingEventPkg
        if (eventPkg != null && cur != eventPkg) {
            if (now < pendingUntil) {
                ui.removeCallbacks(trailing)
                ui.postAtTime(trailing, minOf(now + EVAL_MS, pendingUntil))
                return
            }
            if (cur != null) staleWindowPkg = cur
            pendingEventPkg = null
            return forgetHint()
        }
        pendingEventPkg = null
        if (cur == null || (eventPkg == null && cur == staleWindowPkg)) return forgetHint()
        staleWindowPkg = null
        watchCamera(cur)
        if (cur != lastPkg || !verified) push(cur, window = true)
        else if (heartbeatOnly) refreshWindow(cur)
    }

    /** 只在本轮确实看到同一主窗后续期；不靠上次包名保鲜，不碰单行切换提示。
     * 目录监听不订阅属性变动。同包只更新修改时间，不唤醒守护重新裁决。
     * 文件丢失、过期、时钟回拨或 ROM 不支持修改时间时，重新原子发布真实快照。 */
    private fun refreshWindow(pkg: String) {
        val now = System.currentTimeMillis()
        val renewed = runCatching {
            val age = now - hint.lastModified()
            if (age in 0L until REFRESH_MS) return
            age in REFRESH_MS..FRESH_MS && hint.length() == pkg.length + 8L &&
                hint.readText() == "$pkg\nwindow\n" && hint.setLastModified(now)
        }.getOrDefault(false)
        if (!renewed) push(pkg, window = true)
    }

    private fun forgetHint() {
        lastPkg = null
        verified = false
        hint.delete()
        watchCamera(null)
    }

    /** 所有发布和清理都在同一队列。先关闭临时文件再原子替换，失败时不留下旧前台。 */
    private fun push(pkg: String, window: Boolean) {
        try {
            tmp.writeText(if (window) "$pkg\nwindow\n" else "$pkg\n")
            if (!tmp.renameTo(hint)) {
                Log.w(TAG, "替换 fg_acc 失败")
                forgetHint()
                tmp.delete()
                return
            }
            lastPkg = pkg
            verified = window
        } catch (e: Exception) {
            Log.w(TAG, "写前台包名失败", e)
            forgetHint()
            tmp.delete()
        }
    }
}
