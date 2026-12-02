package com.mess1on.socfreqcap;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 部署与生命周期。
 *
 * 目录约定（与模块版共用同一个数据目录，升级/接管时用户配置不用搬）：
 *   /data/adb/soc_freqcap                 数据：socfreq.conf / games.txt / 名单 / 日志
 *   /data/adb/soc_freqcap/app/modules/soc_freqcap   payload：socfreqd + scripts + webroot
 *   /data/adb/service.d/socfreqcap_app.sh  开机入口（root）
 *
 * 为什么 payload 不放 App 私有目录：/data/adb 下的文件 SELinux 标签是 adb_data_file，
 * su 域可以直接 exec；App 私有目录（app_data_file）在部分机型上会被拒绝执行。
 * 这一点在真机上验证过，不是猜的。
 */
public final class Payload {

    public static final String DATA = "/data/adb/soc_freqcap";
    public static final String APP = DATA + "/app";
    /** 限频实现只有一份：刷进管理器的模块。App 不复制、不部署第二份。 */
    public static final String MOD = "/data/adb/modules/soc_freqcap";
    public static final String BOOT = "/data/adb/service.d/socfreqcap_app.sh";
    /** 模块版（KernelSU 刷入的那份）目录：接管时要停掉它，否则两套守护抢同一批节点。 */
    public static final String OLD_MODULE = "/data/adb/modules/soc_freqcap";

    private static final String STAMP = APP + "/payload.stamp";

    public interface Progress {
        void step(String msg);
    }

    private Payload() {
    }

    /** 每次 APK 更新都强制重部署：payload 和 APK 是一起发的，版本号相同也可能换了二进制。 */
    public static String stamp(Context c) {
        long t = 0;
        try {
            t = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (Exception ignored) {
        }
        return BuildConfig.VERSION_CODE + "-" + t;
    }

    public static String deployedStamp() {
        RootShell.Result r = RootShell.execSync("cat " + STAMP + " 2>/dev/null", 8000);
        return r.out == null ? "" : r.out.trim();
    }

    /** 模块是否已刷入且完整（守护 + webroot 都在）。 */
    public static boolean isDeployed(Context c) {
        RootShell.Result r = RootShell.execSync(
                "[ -x " + MOD + "/socfreqd ] && [ -f " + MOD + "/webroot/api.sh ] && echo y", 8000);
        return r.out != null && r.out.trim().equals("y");
    }

    /** 模块版是否装着且没被停用（停用过的就不用再问用户了）。 */
    public static boolean moduleEnabled() {
        RootShell.Result r = RootShell.execSync(
                "[ -d " + OLD_MODULE + " ] && [ ! -f " + OLD_MODULE + "/disable ] && echo y", 8000);
        return r.out != null && r.out.trim().equals("y");
    }

    /**
     * 完整部署。**必须在后台线程调用**，整个过程要几秒到几十秒。
     *
     * @param takeover true 时才去停模块版守护并写 disable —— 这会让管理器里的模块变灰，
     *                 属于用户可见的行为，必须由用户点过确认再传 true。
     * @return null 表示成功，否则是给人看的原因
     */
    public static String deploy(Context c, Progress p, boolean takeover) {
        // 串行化：Activity 重建 / 用户连点重试 / 重装后的首启都可能同时进来两份。
        // 两份 deploy 会互相 rm -rf 对方的 modules 目录，症状是"装好了但目录是空的"。
        synchronized (DEPLOY_LOCK) {
            return deployLocked(c, p, takeover);
        }
    }

    private static final Object DEPLOY_LOCK = new Object();

    private static String deployLocked(Context c, Progress p, boolean takeover) {
        try {
            p.step("准备目录");
            RootShell.Result r = run("mkdir -p " + DATA + " " + APP + " " + DATA + "/run", 15000);
            if (!r.ok()) return "创建数据目录失败：" + r.why();

            // 深睡是独立脚本进程，socfreqd stop 管不到它。模块版留下的那个必须杀掉：
            // 它和我们的深睡守护会同时 force-idle、同时改白名单。
            // 只发 TERM 不够：它可能正阻塞在 logcat 等 screen_toggled，trap 要等命令
            // 返回才执行，于是进程一直挂着；而且 service.sh 的 ds_alive 按 cmdline 认人，
            // 见到这个残废的旧实例就以为"深睡已经在跑"，我们自己的那份反而起不来。
            p.step("停止旧深睡守护");
            run("for p in /proc/[0-9]*; do [ -r $p/cmdline ] || continue; "
                    + "c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); "
                    + "case \"$c\" in *deep_sleep.sh*) kill ${p#/proc/} 2>/dev/null ;; esac; done; "
                    + "i=0; while [ $i -lt 3 ]; do "
                    + "  n=0; "
                    + "  for p in /proc/[0-9]*; do [ -r $p/cmdline ] || continue; "
                    + "    c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); "
                    + "    case \"$c\" in *deep_sleep.sh*) n=$((n+1)); kill -9 ${p#/proc/} 2>/dev/null ;; esac; done; "
                    + "  [ $n -eq 0 ] && break; "
                    + "  sleep 1; i=$((i+1)); "
                    + "done; true", 40000);

            if (takeover) {
                // 模块版在跑的话先让它停：它的 stop 会写 pause，下面的 restart 会清掉。
                // 再写 disable，避免下次开机的 service.sh 又把它拉起来。
                p.step("停用模块版");
                run("if [ -x " + OLD_MODULE + "/socfreqd ]; then " + OLD_MODULE + "/socfreqd stop; fi", 20000);
                run("if [ -d " + OLD_MODULE + " ]; then touch " + OLD_MODULE + "/disable; fi", 15000);
            }

            p.step("解包 payload");
            File stage = new File(c.getFilesDir(), "payload");
            deleteTree(stage);
            if (!copyAssetTree(c.getAssets(), "module", stage)) {
                return "APK 内缺少 payload（打包时没同步模块文件？）";
            }
            File scripts = new File(c.getFilesDir(), "app");
            deleteTree(scripts);
            if (!copyAssetTree(c.getAssets(), "app", scripts)) {
                return "APK 内缺少部署脚本";
            }

            p.step("写入 payload");
            // 原子替换：先在新目录里备好整套文件并校验，再一次性换过去。
            // 直接 rm -rf 旧的再 mv 的话，中途失败会留下"目录在但里面是空的"，
            // 而那正是最难排查的状态（stamp 已写、界面显示已部署、守护起不来）。
            r = run("set -e; "
                    + "rm -rf " + APP + "/.new; mkdir -p " + APP + "/.new; "
                    + "cp -a '" + stage.getAbsolutePath() + "/.' " + APP + "/.new/; "
                    // assets 解出来的文件没有执行位，cp -a 会照抄成 0600：
                    // 不先补上，下面的 -x 校验必然失败。
                    + "chmod 0755 " + APP + "/.new/socfreqd " + APP + "/.new/*.sh " + APP + "/.new/scripts/*.sh "
                    + APP + "/.new/webroot/api.sh 2>/dev/null; "
                    + "[ -x " + APP + "/.new/socfreqd ] || exit 3; "
                    + "rm -rf " + APP + "/.old; "
                    + "if [ -d " + MOD + " ]; then mv " + MOD + " " + APP + "/.old; fi; "
                    + "mkdir -p " + APP + "/modules; "
                    + "mv " + APP + "/.new " + MOD + "; "
                    + "if [ ! -x " + MOD + "/socfreqd ]; then rm -rf " + MOD + "; "
                    + "  if [ -d " + APP + "/.old ]; then mv " + APP + "/.old " + MOD + "; fi; exit 4; fi; "
                    + "rm -rf " + APP + "/.old", 90000);
            if (!r.ok()) return "写入 payload 失败（退出码 " + r.code + "）：" + r.why();

            p.step("设置权限");
            r = run("chmod 0755 " + MOD + " " + MOD + "/scripts " + MOD + "/webroot " + MOD + "/adapt 2>/dev/null; "
                    + "chmod 0755 " + MOD + "/socfreqd " + MOD + "/*.sh " + MOD + "/scripts/*.sh "
                    + MOD + "/webroot/api.sh 2>/dev/null; "
                    + "chmod 0644 " + MOD + "/*.conf " + MOD + "/games.txt " + MOD + "/vendors.txt "
                    + MOD + "/module.prop 2>/dev/null; true", 20000);
            if (!r.ok()) return "设置权限失败：" + r.why();

            // 真正跑一遍模块的安装脚本（配置搬家 / 名单合并 / adapt 选择 / 深睡白名单）
            p.step("执行安装脚本");
            r = run("sh '" + new File(scripts, "app_install.sh").getAbsolutePath() + "' " + MOD
                    + " > " + APP + "/install.log 2>&1; echo RC=$?; tail -n 6 " + APP + "/install.log", 180000);
            if (!r.ok()) return "安装脚本执行失败：" + r.why();
            if (!r.out.contains("RC=0")) return "安装脚本中途退出：" + lastLines(r.out, 4);

            // 安装脚本会搬配置、合并名单，跑完再确认一遍 payload 还是完整的：
            // 半途失败时宁可在这儿报错，也不要把"装好了"的假象留给 WebUI。
            r = run("[ -x " + MOD + "/socfreqd ] && [ -f " + MOD + "/webroot/api.sh ] && echo OK", 10000);
            if (r.out == null || !r.out.contains("OK")) return "payload 不完整（安装脚本后校验失败）";

            p.step("写开机脚本");
            r = run("mkdir -p /data/adb/service.d; cp -f '" + new File(scripts, "app_boot.sh").getAbsolutePath()
                    + "' " + BOOT + "; chmod 0755 " + BOOT, 15000);
            if (!r.ok()) return "写开机脚本失败：" + r.why();

            // 还原脚本落到 root 目录一份：用户清了 App 数据也还能卸载干净
            r = run("cp -f '" + new File(scripts, "app_uninstall.sh").getAbsolutePath()
                    + "' " + APP + "/app_uninstall.sh; chmod 0755 " + APP + "/app_uninstall.sh", 15000);

            p.step("启动守护");
            r = run("rm -f " + DATA + "/pause; " + MOD + "/socfreqd restart", 30000);
            if (!r.ok()) return "启动守护失败：" + r.why();
            // 看门狗独立于 App 运行；flock 保证和开机那份不会重复
            startBoot();

            p.step("记录版本");
            r = run("echo '" + stamp(c) + "' > " + STAMP, 10000);
            if (!r.ok()) return "写入版本标记失败：" + r.why();

            return null;
        } catch (Throwable t) {
            return "部署异常：" + t;
        }
    }

    /** 只拉起看门狗（App 启动/用户点启动时用）。 */
    public static RootShell.Result ensureRunning() {
        /* 开机自启由模块的 service.sh 负责，App 只负责"现在就拉起来"。
           已经在跑就什么都别做：以前每次点开 App 都 restart，
           重启期间 status 读不到 pid，界面就显示"未运行"，要等一两秒才恢复。
           用户划掉后台再进来，又会重启一次，所以每次都要等。 */
        if (daemonAlive()) return null;
        return run("rm -f " + DATA + "/pause; " + MOD + "/socfreqd start", 30000);
    }

    /**
     * 后台拉起开机脚本（它会 exec 到 service.sh 的看门狗循环，永远不返回）。
     * 必须 setsid + & 分离：直接 execSync 跑会一直等到超时，超时 destroy
     * 又把刚起来的看门狗一起杀掉。
     */
    public static void startBoot() {
        run("nohup setsid sh " + BOOT + " >/dev/null 2>&1 </dev/null &", 12000);
    }

    /** 用户主动停止：写 pause，看门狗和开机脚本都会因此不再拉起。 */
    public static RootShell.Result stop() {
        return run(MOD + "/socfreqd stop", 25000);
    }

    /**
     * 卸载还原。脚本优先用 /data/adb 下那份（清过 App 数据也还在），
     * 没有再退回 App 私有目录里的副本。
     */
    public static RootShell.Result runUninstall(Context c, boolean purgeData) {
        String rootCopy = APP + "/app_uninstall.sh";
        String privCopy = new File(new File(c.getFilesDir(), "app"), "app_uninstall.sh")
                .getAbsolutePath();
        return run("[ -f " + rootCopy + " ] || cp -f '" + privCopy + "' " + rootCopy + " 2>/dev/null; "
                + "sh " + rootCopy + " " + (purgeData ? "purge" : "keep"), 120000);
    }

    /** 守护状态：true = 活着。读 run/status 里的 pid 再核 /proc。 */
    public static boolean daemonAlive() {
        RootShell.Result r = RootShell.execSync(
                "p=$(sed -n 's/^pid=//p' " + DATA + "/run/status 2>/dev/null | head -n 1); "
                        + "case \"$p\" in ''|*[!0-9]*) echo n ;; *) "
                        + "[ -d /proc/$p ] && echo y || echo n ;; esac", 8000);
        return r.out != null && r.out.trim().equals("y");
    }

    public static String statusLine() {
        RootShell.Result r = RootShell.execSync(
                MOD + "/socfreqd status 2>/dev/null | head -n 6", 8000);
        return r.out == null ? "" : r.out.trim();
    }

    /**
     * 一次 su 同时拿到存活与状态，给顶部状态条用。
     * 分开跑两次 su 的话，每 5 秒就多 fork 一个 root shell，没必要。
     */
    public static String statusSnapshot() {
        String cmd = "P=$(sed -n 's/^pid=//p' " + DATA + "/run/status 2>/dev/null | head -n 1); "
                + "case \"$P\" in ''|*[!0-9]*) echo ALIVE=0 ;; *) "
                + "[ -d /proc/$P ] && echo ALIVE=1 || echo ALIVE=0 ;; esac; "
                + MOD + "/socfreqd status 2>/dev/null "
                + "| sed -n 's/^state=/STATE=/p;s/^screen=/SCREEN=/p'";
        RootShell.Result r = run(cmd, 15000);
        return r.out == null ? "" : r.out;
    }

    // ── 内部工具 ────────────────────────────────────────────────

    private static RootShell.Result run(String cmd, long timeoutMs) {
        return RootShell.execSync(cmd, timeoutMs);
    }

    private static String lastLines(String s, int n) {
        if (s == null) return "";
        String[] lines = s.trim().split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, lines.length - n); i < lines.length; i++) {
            if (b.length() > 0) b.append(" / ");
            b.append(lines[i].trim());
        }
        return b.toString();
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** 递归复制 assets 目录。返回 false 表示源目录根本不存在。 */
    private static boolean copyAssetTree(AssetManager am, String assetPath, File dest) {
        String[] kids;
        try {
            kids = am.list(assetPath);
        } catch (IOException e) {
            return false;
        }
        if (kids == null || kids.length == 0) {
            // 可能是空目录，也可能是文件：试着当文件拷一次
            if (!copyAssetFile(am, assetPath, dest)) return false;
            return true;
        }
        if (!dest.exists() && !dest.mkdirs()) return false;
        for (String k : kids) {
            if (!copyAssetTree(am, assetPath + "/" + k, new File(dest, k))) return false;
        }
        return true;
    }

    private static boolean copyAssetFile(AssetManager am, String assetPath, File dest) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = am.open(assetPath, AssetManager.ACCESS_STREAMING);
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            out = new FileOutputStream(dest);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Exception ignored) {
            }
        }
    }
}
