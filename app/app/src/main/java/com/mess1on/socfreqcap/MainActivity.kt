package com.mess1on.socfreqcap

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ── 界面状态 ─────────────────────────────────────────────── */

enum class Level { OK, WARN, ERR, MUTED }

data class DialogButton(
    val label: String,
    val primary: Boolean = false,
    val danger: Boolean = false,
    val action: (() -> Unit)? = null
)

data class DialogSpec(
    val title: String,
    val message: String,
    val buttons: List<DialogButton> = listOf(DialogButton("关闭", primary = true))
)

data class MenuEntry(
    val glyph: String,
    val label: String,
    val danger: Boolean = false,
    val action: () -> Unit
)

data class UiState(
    val overlay: Boolean = true,
    val title: String = "正在准备",
    val message: String = "检查 root 权限…",
    val loading: Boolean = true,
    val button: String? = null,
    val status: String = "启动中…",
    val level: Level = Level.WARN,
    val sheet: Boolean = false,
    val dialog: DialogSpec? = null
)

sealed interface Action {
    data object Reload : Action
    data object OpenMenu : Action
    data object CloseMenu : Action
    data object Restart : Action
    data object Redeploy : Action
    data object Logs : Action
    data object Uninstall : Action
    data object GameWatch : Action
    data object About : Action
    data object Retry : Action
}

/**
 * 原生外壳：Compose + miuix + Liquid Glass。
 *
 * 界面分两层：
 *  - 顶栏与浮层（遮罩 / 菜单 / 对话框）用 Compose，玻璃材质走 backdrop；
 *  - 功能页仍然是模块的 index.html（WebView），6000 行界面与 8 套 UI 测试继续有效。
 */
class MainActivity : ComponentActivity() {

    companion object {
        @JvmField
        @Volatile
        var CUR: MainActivity? = null
    }

    private var web: WebView? = null
    private var pageLoaded = false
    @Volatile
    private var demoMode = false

    @Volatile
    private var alive = true
    private var pollJob: Job? = null

    private var ui by mutableStateOf(UiState())
    private var dark by mutableStateOf(false)
    private var selectedTab by mutableStateOf("home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CUR = this
        edgeToEdge()
        createWebView()
        setContent {
            AppScreen(
                state = ui,
                dark = dark,
                webView = web,
                selectedTab = selectedTab,
                onSelectTab = { tab ->
                    selectedTab = tab
                    web?.evaluateJavascript(
                        "window.__sfTab && window.__sfTab('" + tab + "')", null
                    )
                },
                onAction = ::handle
            )
        }
        bootstrap()
    }

    /* ── 窗口 ─────────────────────────────────────────────── */

    private fun edgeToEdge() {
        window.statusBarColor = AndroidColor.TRANSPARENT
        window.navigationBarColor = AndroidColor.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun fromWebDark(isDark: Boolean) {
        runOnUiThread {
            dark = isDark
            val c = if (Build.VERSION.SDK_INT >= 30) window.insetsController else null
            if (c != null) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                c.setSystemBarsAppearance(if (isDark) 0 else mask, mask)
            } else {
                @Suppress("DEPRECATION")
                var vis = window.decorView.systemUiVisibility
                vis = if (isDark) vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                else vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = vis
            }
        }
    }

    fun fromWebRedeploy() {
        runOnUiThread { actRedeploy() }
    }

    fun isDemoMode(): Boolean = demoMode

    fun dismissDialog() {
        ui = ui.copy(dialog = null)
    }

    /* ── WebView ──────────────────────────────────────────── */

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() {
        val w = WebView(this)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            setSupportMultipleWindows(false)
            textZoom = 100
        }
        w.setBackgroundColor(AndroidColor.parseColor("#F7F7F9"))
        w.webViewClient = AssetClient(this)
        w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                android.util.Log.i("SocWebUI", m.message() + " @" + m.lineNumber())
                return true
            }
        }
        w.addJavascriptInterface(Bridge(w), "SOC_APP_NATIVE")
        web = w
    }

    /* ── 动作分发 ─────────────────────────────────────────── */

    private fun handle(a: Action) {
        when (a) {
            Action.Reload -> web?.reload()
            Action.OpenMenu -> ui = ui.copy(sheet = true)
            Action.CloseMenu -> ui = ui.copy(sheet = false)
            Action.Restart -> { ui = ui.copy(sheet = false); actRestart() }
            Action.Redeploy -> { ui = ui.copy(sheet = false); actRedeploy() }
            Action.Logs -> { ui = ui.copy(sheet = false); actLog() }
            Action.Uninstall -> { ui = ui.copy(sheet = false); actUninstall() }
            Action.GameWatch -> { ui = ui.copy(sheet = false); actGameWatch() }
            Action.About -> { ui = ui.copy(sheet = false); actAbout() }
            Action.Retry -> bootstrap()
        }
    }

    /* ── 启动流程 ─────────────────────────────────────────── */

    private fun bootstrap() {
        ui = ui.copy(
            overlay = true, loading = true, button = null,
            title = "正在准备", message = "检查 root 权限…",
            level = Level.WARN, status = "检查 root…"
        )
        lifecycleScope.launch {
            val rootOk = withContext(Dispatchers.IO) { RootShell.haveRoot() }
            if (!rootOk) {
                val probe = withContext(Dispatchers.IO) { RootShell.execSync("id", 30000) }
                ui = ui.copy(
                    loading = false, title = "需要 root 权限",
                    message = "首次使用请在系统弹出的授权框里选「允许」。\n" +
                        "如果没看到授权框：打开管理器（KernelSU / Magisk / APatch）→ 超级用户 → " +
                        "把「Soc智能限频」设为允许，再点下面的按钮。\n\n诊断：" + probe.why(),
                    button = "重新申请", level = Level.ERR, status = "无 root"
                )
                return@launch
            }

            val deployed = withContext(Dispatchers.IO) { Payload.isDeployed(this@MainActivity) }
            android.util.Log.i("SocBoot", "isDeployed=" + deployed)
            if (!deployed) {
                // 没刷模块也能进：界面用演示数据，功能动作会提示"未安装模块"。
                demoMode = true
                showWeb(demo = true)
                return@launch
            }
            demoMode = false

            ui = ui.copy(message = "启动守护…")
            withContext(Dispatchers.IO) { Payload.ensureRunning() }
            showWeb()
        }
    }

    private fun showWeb(demo: Boolean = false) {
        if (!alive) return
        ui = if (demo) {
            ui.copy(overlay = false, status = "演示模式 · 未安装模块", level = Level.WARN)
        } else {
            ui.copy(overlay = false, status = "运行中", level = Level.OK)
        }
        web?.visibility = View.VISIBLE
        if (!pageLoaded) {
            web?.loadUrl(AssetClient.HOME)
            pageLoaded = true
        }
        if (!demo) startPolling()
        maybeAskAccOnce()
    }

    private fun maybeAskAccOnce() {
        try {
            val sp = getSharedPreferences("app", Context.MODE_PRIVATE)
            if (sp.getBoolean("acc_prompted", false)) return
            sp.edit().putBoolean("acc_prompted", true).apply()
            if (GameWatchService.enabled(this)) return
        } catch (e: Exception) {
            return
        }
        web?.postDelayed({ if (alive) actGameWatch() }, 1200)
    }

    /* ── 状态轮询 ─────────────────────────────────────────── */

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = lifecycleScope.launch {
            while (alive) {
                val snap = withContext(Dispatchers.IO) { Payload.statusSnapshot() }
                applyStatus(snap)
                delay(5000)
            }
        }
    }

    private fun applyStatus(snap: String?) {
        if (!alive || demoMode) return
        val running = snap != null && snap.contains("ALIVE=1")
        if (running) {
            val state = field(snap, "STATE=")
            val screen = field(snap, "SCREEN=")
            val b = StringBuilder("运行中")
            if (state.isNotEmpty()) b.append(" · ").append(state)
            if (screen.isNotEmpty()) b.append(" · 屏").append(screen)
            ui = ui.copy(status = b.toString(), level = Level.OK)
        } else {
            ui = ui.copy(status = "已停止", level = Level.MUTED)
        }
    }

    private fun field(text: String?, key: String): String {
        if (text == null) return ""
        for (line in text.split("\n")) if (line.startsWith(key)) return line.substring(key.length).trim()
        return ""
    }

    /* ── 菜单动作 ─────────────────────────────────────────── */

    private fun actRestart() {
        if (demoMode) {
            ui = ui.copy(
                dialog = DialogSpec(
                    "演示模式",
                    "当前没有检测到已刷入的模块，所以没有守护可启动。\n\n" +
                        "界面、场景和开关都可以点，但不会写入任何配置。\n" +
                        "刷入模块并重启后，重新打开 App 即可连接。"
                )
            )
            return
        }
        ui = ui.copy(status = "正在启动守护…", level = Level.WARN)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Payload.ensureRunning() }
            if (r == null || r.ok()) {
                ui = ui.copy(status = "已启动", level = Level.OK)
                if (pageLoaded) web?.reload()
            } else {
                ui = ui.copy(status = "启动失败：" + r.why(), level = Level.ERR)
            }
        }
    }

    private fun actRedeploy() {
        ui = ui.copy(
            dialog = DialogSpec(
                title = "重新部署 payload",
                message = "会把模块文件重新解包到 /data/adb/soc_freqcap/app 并重跑一次安装脚本。\n" +
                    "现有配置和名单不会丢（它们在数据目录里，不在 payload 里）。",
                buttons = listOf(
                    DialogButton("部署", primary = true) { startDeploy(Payload.moduleEnabled()) },
                    DialogButton("取消")
                )
            )
        )
    }

    private fun startDeploy(takeover: Boolean) {
        ui = ui.copy(
            overlay = true, loading = true, button = null,
            title = if (takeover) "接管并部署" else "重新部署",
            message = "准备…", level = Level.WARN, status = "部署中…"
        )
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                val progress = object : Payload.Progress {
                    override fun step(msg: String) {
                        runOnUiThread { ui = ui.copy(message = "$msg…") }
                    }
                }
                if (!takeover) RootShell.execSync("rm -f " + Payload.APP + "/payload.stamp", 8000)
                Payload.deploy(this@MainActivity, progress, takeover)
            }
            if (err != null) {
                ui = ui.copy(
                    loading = false, title = "部署失败", message = err,
                    button = "重试", level = Level.ERR, status = "部署失败"
                )
            } else {
                pageLoaded = false
                showWeb()
            }
        }
    }

    private fun actLog() {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                RootShell.execSync("tail -n 400 " + Payload.DATA + "/socfreqd.log 2>/dev/null", 15000)
            }
            val text = if (r.out.isNullOrBlank()) "（没有日志：守护可能还没启动过）" else r.out
            ui = ui.copy(dialog = DialogSpec("守护日志", text ?: ""))
        }
    }

    private fun actUninstall() {
        ui = ui.copy(
            dialog = DialogSpec(
                title = "卸载还原",
                message = "会停掉守护、还原频率节点、删掉开机脚本和 payload。\n\n" +
                    "配置与名单（socfreq.conf / games.txt 等）怎么处理？",
                buttons = listOf(
                    DialogButton("保留配置", primary = true) { doUninstall(false) },
                    DialogButton("全部删除", danger = true) { doUninstall(true) },
                    DialogButton("取消")
                )
            )
        )
    }

    private fun doUninstall(purge: Boolean) {
        ui = ui.copy(
            overlay = true, loading = true, button = null,
            title = "正在还原", message = "停止守护、还原节点…",
            level = Level.WARN, status = "还原中…"
        )
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Payload.runUninstall(this@MainActivity, purge) }
            pollJob?.cancel()
            if (r.ok()) {
                pageLoaded = false
                ui = ui.copy(
                    loading = false, title = "已还原",
                    message = "守护已停止、节点已还原、payload 已删除。\n" +
                        (if (purge) "配置与名单也已清除。\n" else "配置与名单已保留。\n") +
                        "\n现在可以直接卸载本应用。",
                    button = "重新部署", level = Level.OK, status = "已还原"
                )
            } else {
                ui = ui.copy(
                    loading = false, title = "还原失败",
                    message = r.why() + "\n\n可以再点一次重试。",
                    button = "重试", level = Level.ERR, status = "还原失败"
                )
            }
        }
    }

    private fun actAbout() {
        val stamp = Payload.deployedStamp()
        ui = ui.copy(
            dialog = DialogSpec(
                "关于",
                "应用版本 " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n\n" +
                    "payload: " + Payload.MOD + "\n" +
                    "数据目录: " + Payload.DATA + "\n" +
                    "开机脚本: " + Payload.BOOT + "\n" +
                    "已部署标记: " + (if (stamp.isEmpty()) "（未部署）" else stamp) + "\n\n" +
                    "限频由 payload 里的 socfreqd 负责，App 只做部署、启停和界面。"
            )
        )
    }

    private fun actGameWatch() {
        val on = GameWatchService.enabled(this)
        val last = GameWatchService.lastPkg(this)
        val b = StringBuilder()
        b.append("当前：").append(if (on) "已开启" else "未开启").append('\n')
        if (on) b.append("最近识别到：").append(if (last.isEmpty()) "（还没切换过窗口）" else last).append('\n')
        b.append('\n')
            .append("部分系统上，守护自己取到的前台包名是错的（例如一直报 com.android.incallui），")
            .append("结果游戏里也照常限频。开启后由系统把「当前窗口属于哪个应用」告诉本应用，")
            .append("再交给守护判断，不依赖 dumpsys。\n\n")
            .append("只读包名，不读屏幕内容、文字或任何个人信息。")
        ui = ui.copy(
            dialog = DialogSpec(
                "游戏识别", b.toString(),
                listOf(
                    DialogButton(
                        if (on) "去系统设置管理" else "去系统设置开启",
                        primary = true
                    ) {
                        try {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } catch (ignored: Exception) {
                        }
                    },
                    DialogButton("稍后设置")
                )
            )
        )
    }

    /* ── 生命周期 ─────────────────────────────────────────── */

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w != null) {
            /* 页面用 pushState 记了每个 tab，canGoBack 永远为真——直接 goBack 会
               回到"上一次点的页面"，用户要的是：二级页回一级，一级才退 App。 */
            w.evaluateJavascript("(window.sfBack && window.sfBack()) ? '1' : '0'") { r ->
                if (r != "\"1\"") {
                    /* 一级页：直接退出，别再走回 onBackPressed（会绕回自己） */
                    finish()
                }
            }
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        alive = false
        pollJob?.cancel()
        web?.let {
            try {
                it.loadUrl("about:blank")
                it.destroy()
            } catch (ignored: Throwable) {
            }
        }
        web = null
        if (CUR === this) CUR = null
        super.onDestroy()
    }
}

/* ── Compose 界面 ─────────────────────────────────────────── */

@Composable
private fun AppScreen(
    state: UiState,
    dark: Boolean,
    webView: WebView?,
    selectedTab: String,
    onSelectTab: (String) -> Unit,
    onAction: (Action) -> Unit
) {
    val backdrop = rememberLayerBackdrop()
    /* 顶栏是 wrap_content，写死 86dp 会小于实际高度，栏就压到内容上。
       这里用实测高度：栏多高，内容就从多高开始。 */
    val density = androidx.compose.ui.platform.LocalDensity.current
    var topBarHeight by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(86.dp)
    }
    val tabBarSpace = 96.dp
    Box(Modifier.fillMaxSize().background(Miuix.bg(dark).copy(alpha = if (dark) 0.42f else 0.35f))) {
        // 采样层只放静态背景：WebView 每帧变化，放进来会让 layer 每帧重录、玻璃闪烁。
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            DecorativeBackground(dark)
        }
        // 内容层不参与采样；上下留出原生顶栏与底栏的位置
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = 0.dp, bottom = tabBarSpace)
        ) {
            if (webView != null) {
                AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
            }
        }
        TopBar(
            state, dark, backdrop, onAction,
            modifier = Modifier.onSizeChanged {
                val dp = with(density) { it.height.toDp() }
                if (dp != topBarHeight) {
                    topBarHeight = dp
                    /* 网页顶部留白由页面自己画：这样顶栏是压在页面内容上的，
                       玻璃后面透的是页面底色/渐变，不会出现一条纯背景色的断带。 */
                    webView?.evaluateJavascript(
                        "document.documentElement.style.setProperty('--sf-top','" + dp.value + "px')",
                        null
                    )
                }
            }
        )
        GlassTabBar(
            backdrop = backdrop,
            dark = dark,
            selected = selectedTab,
            onSelect = onSelectTab,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
        if (state.overlay) Overlay(state, dark, backdrop, onAction)
        if (state.sheet) MenuSheet(dark, backdrop, onAction)
        state.dialog?.let { DialogHost(it, dark, backdrop) }
    }
}

@Composable
private fun TopBar(
    state: UiState,
    dark: Boolean,
    backdrop: Backdrop,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val barShape = androidx.compose.foundation.shape.RoundedCornerShape(
        topStart = 0.dp, topEnd = 0.dp, bottomEnd = 20.dp, bottomStart = 20.dp
    )
    val statusColor = when (state.level) {
        Level.OK -> Miuix.ok(dark)
        Level.ERR -> Miuix.danger(dark)
        Level.WARN -> Miuix.warn(dark)
        Level.MUTED -> Miuix.text2(dark)
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(barShape)
            .drawBackdrop(
                backdrop = backdrop,
                shape = { barShape },
                effects = {
                    vibrancy()
                    blur(6.dp.toPx())
                    lens(
                        refractionHeight = 10.dp.toPx(),
                        refractionAmount = 20.dp.toPx()
                    )
                }
            )
            .background(Miuix.bg(dark))
    ) {
        Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            /* 头部按旧版排：圆角图标 + 模块名 + 作者行（带版本胶囊）+ 状态小字 */
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                WaveMark(Color(0xFF2F6BFF), Modifier.size(22.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Soc智能限频",
                    color = Miuix.text(dark),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("梦笙Mess1on & Ktwo ·", color = Miuix.text2(dark), fontSize = 11.sp)
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x1A2F6BFF))
                            .padding(horizontal = 7.dp, vertical = 1.dp)
                    ) {
                        Text(
                            moduleVersion(),
                            color = Color(0xFF2F6BFF),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(statusColor, 6)
                    Spacer(Modifier.width(5.dp))
                    Text(state.status, color = Miuix.text2(dark), fontSize = 10.sp)
                }
            }
            GlassIconButton("↻", dark, backdrop) { onAction(Action.Reload) }
            Spacer(Modifier.width(8.dp))
            GlassIconButton("⋯", dark, backdrop) { onAction(Action.OpenMenu) }
        }
    }
}

@Composable
private fun GlassTabBar(
    backdrop: Backdrop,
    dark: Boolean,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(28.dp)
    val tabs = listOf(
        "home" to "概览",
        "tune" to "调控",
        "apps" to "应用",
        "me" to "我的"
    )
    Column(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(shape)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(8.dp.toPx())
                        lens(
                            refractionHeight = 14.dp.toPx(),
                            refractionAmount = 28.dp.toPx()
                        )
                    }
                )
                .background(if (dark) Color(0x4D1C1C1E) else Color(0x55FFFFFF))
                .border(1.dp, Miuix.line(dark), shape),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { t ->
                val on = selected == t.first
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            if (on) Miuix.accent(dark).copy(alpha = 0.14f)
                            else Color.Transparent
                        )
                        .clickable { onSelect(t.first) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    TabGlyph(
                        kind = t.first,
                        color = if (on) Miuix.accent(dark) else Miuix.text2(dark)
                    )
                    Text(
                        t.second,
                        color = if (on) Miuix.accent(dark) else Miuix.text2(dark),
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun Overlay(
    state: UiState,
    dark: Boolean,
    backdrop: Backdrop,
    onAction: (Action) -> Unit
) {
    OverlayScrim(dark) {
        GlassPanel(
            backdrop = backdrop,
            dark = dark,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp),
            radius = 24,
            alpha = 0.9f,
            contentPadding = 22
        ) {
            Text(
                state.title,
                color = Miuix.text(dark),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(10.dp))
            Text(
                state.message,
                color = Miuix.text2(dark),
                fontSize = 13.sp,
                lineHeight = 20.sp
            )
            if (state.loading) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TinyProgress(dark)
                }
            }
            val btn = state.button
            if (btn != null) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MiuixButton(btn, dark, primary = true) { onAction(Action.Retry) }
                }
            }
        }
    }
}

@Composable
private fun MenuSheet(
    dark: Boolean,
    backdrop: Backdrop,
    onAction: (Action) -> Unit
) {
    val entries = listOf(
        MenuEntry("▷", "启动 / 重启守护") { onAction(Action.Restart) },
        MenuEntry("⇣", "重新部署 payload") { onAction(Action.Redeploy) },
        MenuEntry("≡", "查看日志") { onAction(Action.Logs) },
        MenuEntry("◌", "游戏识别") { onAction(Action.GameWatch) },
        MenuEntry("ⓘ", "关于") { onAction(Action.About) },
        MenuEntry("↺", "卸载还原", danger = true) { onAction(Action.Uninstall) }
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .clickable { onAction(Action.CloseMenu) },
        contentAlignment = Alignment.BottomCenter
    ) {
        GlassPanel(
            backdrop = backdrop,
            dark = dark,
            modifier = Modifier.fillMaxWidth(),
            radius = 28,
            alpha = 0.94f,
            contentPadding = 8
        ) {
            Text(
                "更多操作",
                color = Miuix.text2(dark),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 4.dp)
            )
            entries.forEach { e ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { e.action() }
                        .padding(horizontal = 12.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        e.glyph,
                        color = if (e.danger) Miuix.danger(dark) else Miuix.text2(dark),
                        fontSize = 15.sp
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        e.label,
                        color = if (e.danger) Miuix.danger(dark) else Miuix.text(dark),
                        fontSize = 15.sp
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DialogHost(spec: DialogSpec, dark: Boolean, backdrop: Backdrop) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x66000000)),
        contentAlignment = Alignment.Center
    ) {
        GlassPanel(
            backdrop = backdrop,
            dark = dark,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            radius = 24,
            alpha = 0.95f,
            contentPadding = 22
        ) {
            Text(
                spec.title,
                color = Miuix.text(dark),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(10.dp))
            Text(
                spec.message,
                color = Miuix.text2(dark),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            )
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                spec.buttons.forEach { b ->
                    MiuixButton(
                        text = b.label,
                        dark = dark,
                        primary = b.primary,
                        danger = b.danger,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            b.action?.invoke()
                            MainActivity.CUR?.dismissDialog()
                        }
                    )
                }
            }
        }
    }
}


@Composable
private fun TabGlyph(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val s = size.minDimension
        val sw = s * 0.095f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            "home" -> {
                drawArc(
                    color = color, startAngle = 200f, sweepAngle = 140f, useCenter = false,
                    topLeft = Offset(s * 0.12f, s * 0.18f),
                    size = Size(s * 0.76f, s * 0.76f), style = stroke
                )
                drawLine(
                    color, Offset(s * 0.5f, s * 0.56f), Offset(s * 0.69f, s * 0.28f),
                    strokeWidth = sw, cap = StrokeCap.Round
                )
            }
            "tune" -> {
                drawLine(color, Offset(s * 0.16f, s * 0.3f), Offset(s * 0.84f, s * 0.3f), sw, StrokeCap.Round)
                drawLine(color, Offset(s * 0.16f, s * 0.5f), Offset(s * 0.62f, s * 0.5f), sw, StrokeCap.Round)
                drawLine(color, Offset(s * 0.16f, s * 0.7f), Offset(s * 0.46f, s * 0.7f), sw, StrokeCap.Round)
                drawCircle(color, s * 0.075f, Offset(s * 0.68f, s * 0.3f))
                drawCircle(color, s * 0.075f, Offset(s * 0.38f, s * 0.5f))
                drawCircle(color, s * 0.075f, Offset(s * 0.62f, s * 0.7f))
            }
            "apps" -> {
                val r = s * 0.16f
                listOf(
                    Offset(s * 0.3f, s * 0.3f), Offset(s * 0.7f, s * 0.3f),
                    Offset(s * 0.3f, s * 0.7f), Offset(s * 0.7f, s * 0.7f)
                ).forEach {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(it.x - r, it.y - r),
                        size = Size(r * 2, r * 2),
                        cornerRadius = CornerRadius(r * 0.55f),
                        style = stroke
                    )
                }
            }
            else -> {
                drawCircle(color, s * 0.15f, Offset(s * 0.5f, s * 0.34f), style = stroke)
                drawArc(
                    color = color, startAngle = 200f, sweepAngle = 140f, useCenter = false,
                    topLeft = Offset(s * 0.2f, s * 0.5f),
                    size = Size(s * 0.6f, s * 0.46f), style = stroke
                )
            }
        }
    }
}


/** 从 assets/module/module.prop 读版本号；读不到就退回常量。 */
private fun moduleVersion(): String {
    return try {
        MainActivity.CUR?.assets?.open("module/module.prop")?.bufferedReader()?.useLines { lines ->
            lines.firstOrNull { it.startsWith("version=") }?.removePrefix("version=")?.trim()
        }?.let { v -> if (v.startsWith("V")) v else "V$v" } ?: "V2.5 Beta7"
    } catch (e: Throwable) {
        "V2.5 Beta7"
    }
}

/** 头部那条波形图标：和网页里的 path 同形。 */
@Composable
private fun WaveMark(color: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val p = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.10f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.50f)
            lineTo(w * 0.40f, h * 0.18f)
            lineTo(w * 0.55f, h * 0.82f)
            lineTo(w * 0.68f, h * 0.50f)
            lineTo(w * 0.90f, h * 0.50f)
        }
        drawPath(
            p, color,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = h * 0.12f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round
            )
        )
    }
}
