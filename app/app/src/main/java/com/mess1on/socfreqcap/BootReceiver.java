package com.mess1on.socfreqcap;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机兜底。
 *
 * 正常路径是 /data/adb/service.d/socfreqcap_app.sh —— KernelSU / Magisk 会在开机时
 * 以 root 执行它。但这条路径依赖管理器实现，个别版本/机型不一定跑，所以这里再补一次：
 * 广播里只负责把同一个脚本后台拉起来，脚本自己有 flock 单实例，重复调用无副作用。
 *
 * 不在广播里做部署：首次部署要解包几十个文件、还要跑安装脚本，耗时远超广播时限，
 * 放这里会被系统判成 ANR/超时。用户第一次打开 App 时部署就够了。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (a == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            return;
        }
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    /* 开机自启归模块的 service.sh，App 不再写 service.d 脚本，
                       也不再从自己的旧副本拉守护（那正是"重启后跑到旧路径"的原因）。 */
                    Payload.ensureRunning();
                } catch (Throwable ignored) {
                } finally {
                    try {
                        pr.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "sf-boot").start();
    }
}
