package com.mess1on.socfreqcap

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 部署与生命周期。
 *
 * 目录约定（与模块版共用同一个数据目录）：
 *   /data/adb/soc_freqcap                          数据：socfreq.conf / games.txt / 日志
 *   /data/adb/soc_freqcap/app/modules/soc_freqcap  payload：socfreqd + scripts + webroot
 *   /data/adb/service.d/socfreqcap_app.sh          开机入口（root）
 */
object Payload {

    const val DATA = "/data/adb/soc_freqcap"
    const val APP = "$DATA/app"
    const val MOD = "/data/adb/modules/soc_freqcap"
    const val BOOT = "/data/adb/service.d/socfreqcap_app.sh"
    const val OLD_MODULE = "/data/adb/modules/soc_freqcap"

    private const val STAMP = "$APP/payload.stamp"
    private val DEPLOY_LOCK = Any()

    fun interface Progress {
        fun step(msg: String)
    }

    /** 每次 APK 更新都强制重部署：payload 与 APK 一起发，版本号相同也可能换了二进制。 */
    fun stamp(c: Context): String {
        var t = 0L
        try {
            t = c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime
        } catch (ignored: Exception) {
        }
        return BuildConfig.VERSION_CODE.toString() + "-" + t
    }

    fun deployedStamp(): String {
        val r = RootShell.execSync("cat $STAMP 2>/dev/null", 8000)
        return r.out?.trim().orEmpty()
    }

    /** 模块是否已刷入且完整（守护 + webroot 都在）。 */
    fun isDeployed(c: Context): Boolean {
        val r = RootShell.execSync(
            "[ -x $MOD/socfreqd ] && [ -f $MOD/webroot/api.sh ] && echo y", 8000
        )
        return r.out?.trim() == "y"
    }

    /** 模块版是否装着且没被停用。 */
    fun moduleEnabled(): Boolean {
        val r = RootShell.execSync(
            "[ -d $OLD_MODULE ] && [ ! -f $OLD_MODULE/disable ] && echo y", 8000
        )
        return r.out?.trim() == "y"
    }

    /**
     * 完整部署。必须在后台线程调用。
     *
     * @param takeover true 时才去停模块版守护并写 disable（用户确认后再传）。
     * @return null 表示成功，否则是给人看的原因
     */
    fun deploy(c: Context, p: Progress, takeover: Boolean): String? =
        synchronized(DEPLOY_LOCK) { deployLocked(c, p, takeover) }

    private fun deployLocked(c: Context, p: Progress, takeover: Boolean): String? {
        try {
            p.step("准备目录")
            var r = run("mkdir -p $DATA $APP $DATA/run", 15000)
            if (!r.ok()) return "创建数据目录失败：" + r.why()

            // 深睡是独立脚本进程，socfreqd stop 管不到它，先按 cmdline 清一遍
            p.step("停止旧深睡守护")
            run(
                "for p in /proc/[0-9]*; do [ -r \$p/cmdline ] || continue; " +
                    "c=\$(tr '\\0' ' ' < \$p/cmdline 2>/dev/null); " +
                    "case \"\$c\" in *deep_sleep.sh*) kill \${p#/proc/} 2>/dev/null ;; esac; done; " +
                    "i=0; while [ \$i -lt 3 ]; do " +
                    "  n=0; " +
                    "  for p in /proc/[0-9]*; do [ -r \$p/cmdline ] || continue; " +
                    "    c=\$(tr '\\0' ' ' < \$p/cmdline 2>/dev/null); " +
                    "    case \"\$c\" in *deep_sleep.sh*) n=\$((n+1)); kill -9 \${p#/proc/} 2>/dev/null ;; esac; done; " +
                    "  [ \$n -eq 0 ] && break; " +
                    "  sleep 1; i=\$((i+1)); " +
                    "done; true", 40000
            )

            if (takeover) {
                p.step("停用模块版")
                run("if [ -x $OLD_MODULE/socfreqd ]; then $OLD_MODULE/socfreqd stop; fi", 20000)
                run("if [ -d $OLD_MODULE ]; then touch $OLD_MODULE/disable; fi", 15000)
            }

            p.step("解包 payload")
            val stage = File(c.filesDir, "payload")
            deleteTree(stage)
            if (!copyAssetTree(c.assets, "module", stage)) {
                return "APK 内缺少 payload（打包时没同步模块文件？）"
            }
            val scripts = File(c.filesDir, "app")
            deleteTree(scripts)
            if (!copyAssetTree(c.assets, "app", scripts)) {
                return "APK 内缺少部署脚本"
            }

            p.step("写入 payload")
            r = run(
                "set -e; " +
                    "rm -rf $APP/.new; mkdir -p $APP/.new; " +
                    "cp -a '" + stage.absolutePath + "/.' $APP/.new/; " +
                    "chmod 0755 $APP/.new/socfreqd $APP/.new/*.sh $APP/.new/scripts/*.sh " +
                    "$APP/.new/webroot/api.sh 2>/dev/null; " +
                    "[ -x $APP/.new/socfreqd ] || exit 3; " +
                    "rm -rf $APP/.old; " +
                    "if [ -d $MOD ]; then mv $MOD $APP/.old; fi; " +
                    "mkdir -p $APP/modules; " +
                    "mv $APP/.new $MOD; " +
                    "if [ ! -x $MOD/socfreqd ]; then rm -rf $MOD; " +
                    "  if [ -d $APP/.old ]; then mv $APP/.old $MOD; fi; exit 4; fi; " +
                    "rm -rf $APP/.old", 90000
            )
            if (!r.ok()) return "写入 payload 失败（退出码 ${r.code}）：" + r.why()

            p.step("设置权限")
            r = run(
                "chmod 0755 $MOD $MOD/scripts $MOD/webroot $MOD/adapt 2>/dev/null; " +
                    "chmod 0755 $MOD/socfreqd $MOD/*.sh $MOD/scripts/*.sh $MOD/webroot/api.sh 2>/dev/null; " +
                    "chmod 0644 $MOD/*.conf $MOD/games.txt $MOD/vendors.txt $MOD/module.prop 2>/dev/null; true",
                20000
            )
            if (!r.ok()) return "设置权限失败：" + r.why()

            p.step("执行安装脚本")
            r = run(
                "sh '" + File(scripts, "app_install.sh").absolutePath + "' $MOD" +
                    " > $APP/install.log 2>&1; echo RC=\$?; tail -n 6 $APP/install.log", 180000
            )
            if (!r.ok()) return "安装脚本执行失败：" + r.why()
            if (r.out?.contains("RC=0") != true) return "安装脚本中途退出：" + lastLines(r.out, 4)

            r = run("[ -x $MOD/socfreqd ] && [ -f $MOD/webroot/api.sh ] && echo OK", 10000)
            if (r.out?.contains("OK") != true) return "payload 不完整（安装脚本后校验失败）"

            p.step("写开机脚本")
            r = run(
                "mkdir -p /data/adb/service.d; cp -f '" +
                    File(scripts, "app_boot.sh").absolutePath + "' $BOOT; chmod 0755 $BOOT", 15000
            )
            if (!r.ok()) return "写开机脚本失败：" + r.why()

            r = run(
                "cp -f '" + File(scripts, "app_uninstall.sh").absolutePath +
                    "' $APP/app_uninstall.sh; chmod 0755 $APP/app_uninstall.sh", 15000
            )

            p.step("启动守护")
            r = run("rm -f $DATA/pause; $MOD/socfreqd restart", 30000)
            if (!r.ok()) return "启动守护失败：" + r.why()
            startBoot()

            p.step("记录版本")
            r = run("echo '" + stamp(c) + "' > $STAMP", 10000)
            if (!r.ok()) return "写入版本标记失败：" + r.why()

            return null
        } catch (t: Throwable) {
            return "部署异常：$t"
        }
    }

    /** 只拉起守护（App 启动/用户点启动时用）。已在跑就什么都不做。 */
    fun ensureRunning(): RootShell.Result? {
        if (daemonAlive()) return null
        return run("rm -f $DATA/pause; $MOD/socfreqd start", 30000)
    }

    /** 后台拉起开机脚本（它会 exec 到 service.sh 的看门狗循环，永远不返回）。 */
    fun startBoot() {
        run("nohup setsid sh $BOOT >/dev/null 2>&1 </dev/null &", 12000)
    }

    /** 用户主动停止：写 pause，看门狗和开机脚本都会因此不再拉起。 */
    fun stop(): RootShell.Result = run("$MOD/socfreqd stop", 25000)

    /** 卸载还原。优先用 /data/adb 下那份（清过 App 数据也还在）。 */
    fun runUninstall(c: Context, purgeData: Boolean): RootShell.Result {
        val rootCopy = "$APP/app_uninstall.sh"
        val privCopy = File(File(c.filesDir, "app"), "app_uninstall.sh").absolutePath
        return run(
            "[ -f $rootCopy ] || cp -f '$privCopy' $rootCopy 2>/dev/null; " +
                "sh $rootCopy " + (if (purgeData) "purge" else "keep"), 120000
        )
    }

    /** 守护状态：true = 活着。读 run/status 里的 pid 再核 /proc。 */
    fun daemonAlive(): Boolean {
        val r = RootShell.execSync(
            "p=\$(sed -n 's/^pid=//p' $DATA/run/status 2>/dev/null | head -n 1); " +
                "case \"\$p\" in ''|*[!0-9]*) echo n ;; *) " +
                "[ -d /proc/\$p ] && echo y || echo n ;; esac", 8000
        )
        return r.out?.trim() == "y"
    }

    fun statusLine(): String {
        val r = RootShell.execSync("$MOD/socfreqd status 2>/dev/null | head -n 6", 8000)
        return r.out?.trim().orEmpty()
    }

    /** 一次 su 同时拿到存活与状态，给顶部状态条用。 */
    fun statusSnapshot(): String {
        val cmd = "P=\$(sed -n 's/^pid=//p' $DATA/run/status 2>/dev/null | head -n 1); " +
            "case \"\$P\" in ''|*[!0-9]*) echo ALIVE=0 ;; *) " +
            "[ -d /proc/\$P ] && echo ALIVE=1 || echo ALIVE=0 ;; esac; " +
            "$MOD/socfreqd status 2>/dev/null " +
            "| sed -n 's/^state=/STATE=/p;s/^screen=/SCREEN=/p'"
        val r = run(cmd, 15000)
        return r.out.orEmpty()
    }

    /* ── 工具 ─────────────────────────────────────────────── */

    private fun run(cmd: String, timeoutMs: Long): RootShell.Result =
        RootShell.execSync(cmd, timeoutMs)

    private fun lastLines(s: String?, n: Int): String {
        if (s == null) return ""
        val lines = s.trim().split("\n")
        val from = maxOf(0, lines.size - n)
        return lines.subList(from, lines.size).joinToString(" / ") { it.trim() }
    }

    private fun deleteTree(f: File?) {
        if (f == null || !f.exists()) return
        f.listFiles()?.forEach { deleteTree(it) }
        f.delete()
    }

    /** 递归复制 assets 目录。返回 false 表示源目录根本不存在。 */
    private fun copyAssetTree(am: AssetManager, assetPath: String, dest: File): Boolean {
        val kids = try {
            am.list(assetPath)
        } catch (e: IOException) {
            return false
        }
        if (kids.isNullOrEmpty()) return copyAssetFile(am, assetPath, dest)
        if (!dest.exists() && !dest.mkdirs()) return false
        for (k in kids) {
            if (!copyAssetTree(am, "$assetPath/$k", File(dest, k))) return false
        }
        return true
    }

    private fun copyAssetFile(am: AssetManager, assetPath: String, dest: File): Boolean {
        var input: InputStream? = null
        var output: OutputStream? = null
        return try {
            input = am.open(assetPath, AssetManager.ACCESS_STREAMING)
            dest.parentFile?.let { if (!it.exists() && !it.mkdirs()) return false }
            output = FileOutputStream(dest)
            val buf = ByteArray(16384)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
            }
            true
        } catch (e: IOException) {
            false
        } finally {
            try {
                input?.close()
            } catch (ignored: Exception) {
            }
            try {
                output?.close()
            } catch (ignored: Exception) {
            }
        }
    }
}
