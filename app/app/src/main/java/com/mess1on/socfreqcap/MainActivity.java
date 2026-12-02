package com.mess1on.socfreqcap;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 唯一界面。
 *
 * 结构是「原生外壳 + WebUI」：
 *  - 原生部分负责 root 授权、部署进度、守护状态和逃生菜单（重部署 / 还原）
 *  - 功能页直接把模块原本的 index.html 装进 WebView，api.sh 原样跑
 *
 * 这样做的原因很实际：WebUI 那 6000 行是从真机问题里一条条磨出来的，
 * 重写成原生控件等于把那些坑再踩一遍；而 root 授权、部署、开机自启这些
 * 是模块版没有的东西，必须原生实现。
 */
public class MainActivity extends Activity {


    private WebView web;
    private TextView dot;
    private TextView stateText;
    private FrameLayout overlay;
    private TextView overlayTitle;
    private TextView overlayMsg;
    private ProgressBar overlayBar;
    private TextView overlayBtn;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean pageLoaded = false;
    private Runnable pollTask;
    /**
     * Activity 是否还活着。部署/轮询都是后台线程，回调可能在 onDestroy 之后才到；
     * 那时候 web 已经是 null，直接 setVisibility 就是 NPE（12:11 那次崩溃就是这个）。
     */
    private volatile boolean alive = true;

    /** 网页要能触发"重新部署"，用这个静态引用回到 Activity。 */
    static MainActivity CUR;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CUR = this;
        edgeToEdge();
        buildUi();
        bootstrap();
    }

    // ── 界面 ────────────────────────────────────────────────────

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    /** 网页「维护」里的入口：重新部署 payload。 */
    void fromWebRedeploy() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                actRedeploy();
            }
        });
    }

    /** 全屏：页面自己留安全区（index.html 已有 viewport-fit=cover + env(safe-area-inset)），
     *  原生不再拿系统底色去填状态栏那块，深色模式下就不会出现一条对不上的横条。 */
    private void edgeToEdge() {
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                  | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                  | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    /** 页面主题变了：状态栏/导航栏图标跟着切明暗，否则深色页面上时间电量是黑的。 */
    void fromWebDark(final boolean dark) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    android.view.WindowInsetsController c = getWindow().getInsetsController();
                    if (c != null) {
                        int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                 | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        c.setSystemBarsAppearance(dark ? 0 : mask, mask);
                    }
                } else {
                    int vis = getWindow().getDecorView().getSystemUiVisibility();
                    if (dark) vis &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
                    else vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    getWindow().getDecorView().setSystemUiVisibility(vis);
                }
            }
        });
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Glass.BG);

        // ── 顶栏：状态点 + 名称 + 两个玻璃圆钮 ──
        // 和 WebUI 同底色，视觉上跟页面连成一片；按钮用圆形玻璃片，不用系统图标。
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(4), dp(10), dp(6));
        head.setBackgroundColor(Glass.BG);

        dot = new TextView(this);
        dot.setText("\u25CF");
        dot.setTextSize(11);
        dot.setTextColor(Glass.MUT);
        dot.setPadding(0, 0, dp(8), 0);
        head.addView(dot);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText("Soc智能限频");
        name.setTextColor(Glass.FG);
        name.setTextSize(15);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        titles.addView(name);

        stateText = new TextView(this);
        stateText.setText("正在启动…");
        stateText.setTextColor(Glass.MUT);
        stateText.setTextSize(11);
        titles.addView(stateText);
        head.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        head.addView(Glass.iconButton(this, "\u27F3", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (web != null) web.reload();
            }
        }));
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        menuLp.leftMargin = dp(8);
        head.addView(Glass.iconButton(this, "\u22EF", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMenu(v);
            }
        }), menuLp);

        // ── 内容：WebView + 启动遮罩 ──
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setSupportMultipleWindows(false);
        s.setTextZoom(100);
        web.setBackgroundColor(Glass.BG);
        web.setWebViewClient(new AssetClient(this));
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(web), "SOC_APP_NATIVE");
        web.setVisibility(View.INVISIBLE);

        FrameLayout body = new FrameLayout(this);
        body.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 遮罩：一层与页面同色的薄雾 + 居中的玻璃卡片。
        // 不用整屏纯色，是因为部署/授权往往只要几秒，能看到底下的界面不会显得"卡死"。
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xF2E9EDF3);

        LinearLayout card = Glass.card(this);
        card.setPadding(dp(22), dp(20), dp(22), dp(18));

        overlayTitle = new TextView(this);
        overlayTitle.setTextColor(Glass.FG);
        overlayTitle.setTextSize(18);
        overlayTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        overlayTitle.setGravity(Gravity.CENTER);
        card.addView(overlayTitle);

        overlayMsg = new TextView(this);
        overlayMsg.setTextColor(Glass.MUT);
        overlayMsg.setTextSize(13);
        overlayMsg.setGravity(Gravity.CENTER);
        overlayMsg.setLineSpacing(dp(3), 1f);
        overlayMsg.setPadding(0, dp(10), 0, dp(4));
        card.addView(overlayMsg);

        overlayBar = new ProgressBar(this);
        overlayBar.setIndeterminate(true);
        // 系统默认的圈是灰的，放在玻璃卡片里像个脏点；染成主色，尺寸也给足，
        // 否则 26dp 的默认内边距会把图形挤成一个小点。
        try {
            overlayBar.getIndeterminateDrawable().setTint(Glass.ACC);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(30), dp(30));
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        bp.topMargin = dp(12);
        card.addView(overlayBar, bp);

        overlayBtn = new TextView(this);
        overlayBtn.setTextSize(14);
        overlayBtn.setGravity(Gravity.CENTER);
        overlayBtn.setPadding(dp(18), dp(12), dp(18), dp(12));
        overlayBtn.setBackground(Glass.pill(this, true));
        overlayBtn.setTextColor(0xFFF3F6FA);
        overlayBtn.setClickable(true);
        overlayBtn.setVisibility(View.GONE);
        overlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                bootstrap();
            }
        });
        LinearLayout.LayoutParams btnp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnp.gravity = Gravity.CENTER_HORIZONTAL;
        btnp.topMargin = dp(16);
        card.addView(overlayBtn, btnp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.leftMargin = dp(26);
        clp.rightMargin = dp(26);
        overlay.addView(card, clp);

        body.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        /* 顶栏不挂了：状态、维护入口都在 index.html 里，原生只保留部署遮罩。
           head 仍然建着（dot/stateText 有引用），只是不上屏。 */
        column.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    private void showMenu(View anchor) {
        Glass.sheet(this, "更多操作", Glass.items(
                new Glass.Item("\u25B7", "启动 / 重启守护", false, new Runnable() {
                    @Override
                    public void run() {
                        actRestart();
                    }
                }),
                new Glass.Item("\u21E3", "重新部署 payload", false, new Runnable() {
                    @Override
                    public void run() {
                        actRedeploy();
                    }
                }),
                new Glass.Item("\u2261", "查看日志", false, new Runnable() {
                    @Override
                    public void run() {
                        actLog();
                    }
                }),
                new Glass.Item("\u27F2", "卸载还原", true, new Runnable() {
                    @Override
                    public void run() {
                        actUninstall();
                    }
                }),
                new Glass.Item("\u25CE", "游戏识别", false, new Runnable() {
                    @Override
                    public void run() {
                        actGameWatch();
                    }
                }),
                new Glass.Item("\u24D8", "关于", false, new Runnable() {
                    @Override
                    public void run() {
                        actAbout();
                    }
                })
        ));
    }

    // ── 启动流程 ────────────────────────────────────────────────

    private void bootstrap() {
        overlay.setVisibility(View.VISIBLE);
        overlayBtn.setVisibility(View.GONE);
        overlayBar.setVisibility(View.VISIBLE);
        overlayTitle.setText("正在准备");
        overlayMsg.setText("检查 root 权限…");
        dot.setTextColor(Glass.WARN);
        stateText.setText("检查 root…");

        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!RootShell.haveRoot()) {
                    final RootShell.Result probe = RootShell.execSync("id", 30000);
                    android.util.Log.e("sf-app", "root 探针失败 code=" + probe.code
                            + " out=" + probe.out + " err=" + probe.err);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            overlayTitle.setText("需要 root 权限");
                            overlayMsg.setText("首次使用请在系统弹出的授权框里选「允许」。\n"
                                    + "如果没看到授权框：打开管理器（KernelSU / Magisk / APatch）→ 超级用户 → "
                                    + "把「Soc智能限频」设为允许，再点下面的按钮。\n\n"
                                    + "诊断：" + probe.why());
                            overlayBar.setVisibility(View.GONE);
                            overlayBtn.setText("重新申请");
                            overlayBtn.setVisibility(View.VISIBLE);
                            dot.setTextColor(Glass.ERR);
                            stateText.setText("无 root");
                        }
                    });
                    return;
                }

                if (!Payload.isDeployed(MainActivity.this)) {
                    /* 只有一个实现：管理器里刷入的模块。App 不再自带一份 payload，
                       也不再替用户部署——那是"单 App"形态，出问题两套守护打架。 */
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            overlayBar.setVisibility(View.GONE);
                            overlayTitle.setText("未检测到模块");
                            overlayMsg.setText("限频由模块提供，App 只是界面。\n\n"
                                    + "请先在 KernelSU / Magisk / APatch 里刷入"
                                    + "「Soc智能限频」模块并重启，然后点下面的按钮。");
                            stateText.setText("未安装模块");
                            dot.setTextColor(Glass.WARN);
                            overlayBtn.setText("重新检测");
                            overlayBtn.setVisibility(View.VISIBLE);
                            overlayBtn.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    bootstrap();
                                }
                            });
                        }
                    });
                    return;
                }

                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        overlayMsg.setText("启动守护…");
                    }
                });
                Payload.ensureRunning();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        showWeb();
                    }
                });
            }
        }, "sf-bootstrap").start();
    }

    /** 检测到模块版时的选择：接管（停用模块）或先不动。 */
    private void askTakeover() {
        overlayBar.setVisibility(View.GONE);
        overlayTitle.setText("检测到模块版");
        overlayMsg.setText("这台机器上还装着 KernelSU 模块版，而且它正在限频。\n\n"
                + "两套守护同时写同一批 sysfs 节点会互相打架，所以只能留一个。");
        Glass.dialog(this, "模块版正在运行",
                "由本应用接管后：\n"
                        + "· 模块版守护会停止，并在管理器里被停用（不会删除）\n"
                        + "· 现有配置和名单继续沿用（数据目录是同一个）\n"
                        + "· 以后想换回模块版：在管理器里重新启用模块即可",
                Glass.btns(
                        new Glass.Btn("停用模块并接管", true, false, new Runnable() {
                            @Override
                            public void run() {
                                startDeploy(true);
                            }
                        }),
                        new Glass.Btn("先不动", false, false, new Runnable() {
                            @Override
                            public void run() {
                                overlayTitle.setText("已取消接管");
                                overlayMsg.setText("模块版仍在运行，本应用不会启动自己的守护。\n\n"
                                        + "想切换时点下面的按钮重新选择。");
                                overlayBtn.setText("重新选择");
                                overlayBtn.setVisibility(View.VISIBLE);
                                dot.setTextColor(Glass.MUT);
                                stateText.setText("未接管");
                            }
                        })
                ));
    }

    private void startDeploy(final boolean takeover) {
        overlay.setVisibility(View.VISIBLE);
        overlayBtn.setVisibility(View.GONE);
        overlayBar.setVisibility(View.VISIBLE);
        overlayTitle.setText(takeover ? "接管并部署" : "首次部署");
        overlayMsg.setText("准备…");
        web.setVisibility(View.INVISIBLE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String err = Payload.deploy(MainActivity.this, new Payload.Progress() {
                    @Override
                    public void step(final String msg) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                overlayMsg.setText(msg + "…");
                            }
                        });
                    }
                }, takeover);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (err != null) {
                            overlayTitle.setText("部署失败");
                            overlayMsg.setText(err);
                            overlayBar.setVisibility(View.GONE);
                            overlayBtn.setText("重试");
                            overlayBtn.setVisibility(View.VISIBLE);
                            dot.setTextColor(Glass.ERR);
                            stateText.setText("部署失败");
                            return;
                        }
                        pageLoaded = false;
                        showWeb();
                    }
                });
            }
        }, "sf-deploy").start();
    }

    private void showWeb() {
        if (!alive || web == null) return;
        overlay.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        if (!pageLoaded) {
            web.loadUrl(AssetClient.HOME);
            pageLoaded = true;
        }
        startPolling();
        maybeAskAccOnce();
    }

    /**
     * 首次装好后问一次要不要开无障碍（游戏识别）。
     *
     * 只弹一次：之后想开就去「关于」页那一行点进去，不再主动打扰。
     * 标记在弹之前就落盘——就算用户点了「稍后设置」或者直接杀进程，也算问过了。
     */
    private void maybeAskAccOnce() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("app", android.content.Context.MODE_PRIVATE);
            if (sp.getBoolean("acc_prompted", false)) return;
            sp.edit().putBoolean("acc_prompted", true).apply();
            if (GameWatchService.enabled(this)) return;
        } catch (Exception e) {
            return;
        }
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (alive) actGameWatch();
            }
        }, 1200);
    }

    // ── 状态轮询 ────────────────────────────────────────────────

    private void startPolling() {
        stopPolling();
        pollTask = new Runnable() {
            @Override
            public void run() {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String snap = Payload.statusSnapshot();
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                applyStatus(snap);
                            }
                        });
                    }
                }, "sf-poll").start();
                ui.postDelayed(pollTask, 5000);
            }
        };
        ui.postDelayed(pollTask, 600);
    }

    private void stopPolling() {
        if (pollTask != null) {
            ui.removeCallbacks(pollTask);
            pollTask = null;
        }
    }

    private void applyStatus(String snap) {
        if (!alive) return;
        boolean aliveDaemon = snap != null && snap.contains("ALIVE=1");
        String state = field(snap, "STATE=");
        String screen = field(snap, "SCREEN=");
        if (aliveDaemon) {
            dot.setTextColor(Glass.OK);
            StringBuilder b = new StringBuilder("运行中");
            if (!TextUtils.isEmpty(state)) b.append(" · ").append(state);
            if (!TextUtils.isEmpty(screen)) b.append(" · 屏").append(screen);
            stateText.setText(b.toString());
        } else {
            dot.setTextColor(Glass.MUT);
            stateText.setText("已停止");
        }
    }

    private static String field(String text, String key) {
        if (text == null) return "";
        for (String line : text.split("\n")) {
            if (line.startsWith(key)) return line.substring(key.length()).trim();
        }
        return "";
    }

    // ── 菜单动作 ────────────────────────────────────────────────

    private void actRestart() {
        toastBlocking("正在启动守护…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = Payload.ensureRunning();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toastBlocking(r.ok() ? "已启动" : "启动失败：" + r.why());
                        if (pageLoaded) web.reload();
                    }
                });
            }
        }, "sf-restart").start();
    }

    private void actRedeploy() {
        Glass.dialog(this, "重新部署 payload",
                "会把模块文件重新解包到 /data/adb/soc_freqcap/app 并重跑一次安装脚本。\n"
                        + "现有配置和名单不会丢（它们在数据目录里，不在 payload 里）。",
                Glass.btns(
                        new Glass.Btn("部署", true, false, new Runnable() {
                            @Override
                            public void run() {
                                redeploy();
                            }
                        }),
                        new Glass.Btn("取消", false, false, null)
                ));
    }

    private void redeploy() {
        overlay.setVisibility(View.VISIBLE);
        overlayBar.setVisibility(View.VISIBLE);
        overlayBtn.setVisibility(View.GONE);
        overlayTitle.setText("重新部署");
        overlayMsg.setText("准备…");
        web.setVisibility(View.INVISIBLE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 先清版本戳，deploy 才会无条件重跑
                RootShell.execSync("rm -f " + Payload.APP + "/payload.stamp", 8000);
                final String err = Payload.deploy(MainActivity.this, new Payload.Progress() {
                    @Override
                    public void step(final String msg) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                overlayMsg.setText(msg + "…");
                            }
                        });
                    }
                }, Payload.moduleEnabled());
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (err != null) {
                            overlayTitle.setText("部署失败");
                            overlayMsg.setText(err);
                            overlayBar.setVisibility(View.GONE);
                            overlayBtn.setText("重试");
                            overlayBtn.setVisibility(View.VISIBLE);
                        } else {
                            pageLoaded = false;
                            showWeb();
                        }
                    }
                });
            }
        }, "sf-redeploy").start();
    }

    private void actLog() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                RootShell.Result r = RootShell.execSync(
                        "tail -n 400 " + Payload.DATA + "/socfreqd.log 2>/dev/null", 15000);
                final String text = r.out == null || r.out.trim().length() == 0
                        ? "（没有日志：守护可能还没启动过）" : r.out;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        showTextDialog("守护日志", text);
                    }
                });
            }
        }, "sf-log").start();
    }

    private void showTextDialog(String title, String text) {
        Glass.textPanel(this, title, text);
    }

    private void actUninstall() {
        Glass.dialog(this, "卸载还原",
                "会停掉守护、还原频率节点、删掉开机脚本和 payload。\n\n"
                        + "配置与名单（socfreq.conf / games.txt 等）怎么处理？",
                Glass.btns(
                        new Glass.Btn("保留配置", true, false, new Runnable() {
                            @Override
                            public void run() {
                                doUninstall(false);
                            }
                        }),
                        new Glass.Btn("全部删除", false, true, new Runnable() {
                            @Override
                            public void run() {
                                doUninstall(true);
                            }
                        }),
                        new Glass.Btn("取消", false, false, null)
                ));
    }

    private void doUninstall(final boolean purge) {
        overlay.setVisibility(View.VISIBLE);
        overlayBar.setVisibility(View.VISIBLE);
        overlayBtn.setVisibility(View.GONE);
        overlayTitle.setText("正在还原");
        overlayMsg.setText("停止守护、还原节点…");
        web.setVisibility(View.INVISIBLE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = Payload.runUninstall(MainActivity.this, purge);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        overlayBar.setVisibility(View.GONE);
                        if (r.ok()) {
                            pageLoaded = false;
                            overlayTitle.setText("已还原");
                            overlayMsg.setText("守护已停止、节点已还原、payload 已删除。\n"
                                    + (purge ? "配置与名单也已清除。\n" : "配置与名单已保留。\n")
                                    + "\n现在可以直接卸载本应用。");
                            overlayBtn.setText("重新部署");
                        } else {
                            overlayTitle.setText("还原失败");
                            overlayMsg.setText(r.why() + "\n\n可以再点一次重试。");
                            overlayBtn.setText("重试");
                        }
                        overlayBtn.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                bootstrap();
                            }
                        });
                        overlayBtn.setVisibility(View.VISIBLE);
                        dot.setTextColor(Glass.MUT);
                        stateText.setText(r.ok() ? "已还原" : "还原失败");
                        stopPolling();
                    }
                });
            }
        }, "sf-uninstall").start();
    }

    private void actAbout() {
        String payloadStamp = Payload.deployedStamp();
        String text = "应用版本 " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n\n"
                + "payload: " + Payload.MOD + "\n"
                + "数据目录: " + Payload.DATA + "\n"
                + "开机脚本: " + Payload.BOOT + "\n"
                + "已部署标记: " + (payloadStamp.length() == 0 ? "（未部署）" : payloadStamp) + "\n\n"
                + "限频由 payload 里的 socfreqd 负责，App 只做部署、启停和界面。";
        Glass.dialog(this, "关于", text,
                Glass.btns(new Glass.Btn("关闭", true, false, null)));
    }

    /**
     * 游戏识别：把系统认的窗口包名交给守护。
     *
     * 触发场景很具体：某些 ROM 上守护自己取前台包名会一直报
     * com.android.incallui（通话界面），于是"游戏在前台"永远不成立，
     * 游戏里也照常限频。无障碍的窗口事件是系统直接给的，最可靠。
     */
    private void actGameWatch() {
        boolean on = GameWatchService.enabled(this);
        String last = GameWatchService.lastPkg(this);
        StringBuilder b = new StringBuilder();
        b.append("当前：").append(on ? "已开启" : "未开启").append('\n');
        if (on) {
            b.append("最近识别到：").append(last.length() == 0 ? "（还没切换过窗口）" : last).append('\n');
        }
        b.append('\n')
         .append("部分系统上，守护自己取到的前台包名是错的（例如一直报 com.android.incallui），")
         .append("结果游戏里也照常限频。开启后由系统把「当前窗口属于哪个应用」告诉本应用，")
         .append("再交给守护判断，不依赖 dumpsys。\n\n")
         .append("只读包名，不读屏幕内容、文字或任何个人信息。");
        Glass.dialog(this, "游戏识别", b.toString(),
                Glass.btns(
                        new Glass.Btn(on ? "去系统设置管理" : "去系统设置开启", true, false,
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            startActivity(new Intent(
                                                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                                        } catch (Exception ignored) {
                                        }
                                    }
                                }),
                        new Glass.Btn("稍后设置", false, false, null)
                ));
    }

    private void toastBlocking(String msg) {
        stateText.setText(msg);
    }

    // ── 生命周期 ────────────────────────────────────────────────

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        stopPolling();
        if (web != null) {
            try {
                web.loadUrl("about:blank");
                web.destroy();
            } catch (Throwable ignored) {
            }
            web = null;
        }
        super.onDestroy();
    }
}
