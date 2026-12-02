package com.mess1on.socfreqcap;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * root 通道。
 *
 * 全部走 {@code su -c <cmd>}：KernelSU / Magisk / APatch 的 su 都支持这个形式，
 * 不需要额外装任何二进制。App 自己不做特权操作，所有特权动作都交给这里。
 *
 * 三条约束，都是真机上踩出来的：
 * 1) stdout / stderr 必须各自起线程读。只有一个管道时，另一路写满 64KB 缓冲
 *    就会把子进程堵死，而主线程正卡在 waitFor 上 —— 表现为"命令永远不返回"。
 * 2) 必须有超时。su 首次调用会弹授权框，用户不理它就永远不返回；
 *    命令本身也可能挂住（dumpsys 在某些 ROM 上会）。
 * 3) 超时后要 destroy 而不是只放弃等待，否则每超时一次就留一个僵尸 root 进程。
 */
public final class RootShell {

    public interface Callback {
        void onResult(Result r);
    }

    public static final class Result {
        public final int code;
        public final String out;
        public final String err;
        public final boolean timeout;
        public final long ms;

        Result(int code, String out, String err, boolean timeout, long ms) {
            this.code = code;
            this.out = out;
            this.err = err;
            this.timeout = timeout;
            this.ms = ms;
        }

        public boolean ok() {
            return !timeout && code == 0;
        }

        /** 给界面看的简短失败原因。 */
        public String why() {
            if (timeout) return "执行超时";
            String e = err == null ? "" : err.trim();
            if (e.length() > 0) return e;
            return "退出码 " + code;
        }

        public String firstLine() {
            String o = out == null ? "" : out.trim();
            int nl = o.indexOf('\n');
            return nl < 0 ? o : o.substring(0, nl);
        }
    }

    private static final ExecutorService POOL =
            Executors.newCachedThreadPool(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "sf-root");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static final ScheduledExecutorService TIMER =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "sf-root-timer");
                    t.setDaemon(true);
                    return t;
                }
            });

    private RootShell() {
    }

    /** 异步执行。回调保证在调用线程之外的线程上发生一次。 */
    public static void exec(final String cmd, final long timeoutMs, final Callback cb) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                Result r = execSync(cmd, timeoutMs);
                if (cb != null) cb.onResult(r);
            }
        });
    }

    /**
     * su 的候选路径。
     *
     * 不能只写 "su" 让 PATH 去解析：KernelSU 的 su_compat 是在内核里拦 execve 的，
     * 拦的是绝对路径；而 /system/bin/su 在应用进程的 mount namespace 里可能
     * 根本 stat 不到（SUSFS / 按需挂载都会这样），execvp 在尝试前就可能先判不存在。
     * 直接给绝对路径，让 execve 撞上内核钩子，这条路在本机验证过是通的。
     */
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "su"
    };

    /** 已经成功过的那个路径，后续直接用，避免每次都试一遍。 */
    private static volatile String sSuPath = null;

    /** 同步执行。**不要在主线程调用**。 */
    public static Result execSync(String cmd, long timeoutMs) {
        long t0 = System.currentTimeMillis();
        Process p = null;
        StreamGobbler outG = null, errG = null;
        String lastErr = null;
        String[] order = sSuPath != null ? new String[]{sSuPath} : SU_PATHS;
        for (String su : order) {
            try {
                p = new ProcessBuilder(su, "-c", cmd).start();
                sSuPath = su;
                break;
            } catch (Exception e) {
                lastErr = su + ": " + e.getMessage();
            }
        }
        if (p == null) {
            android.util.Log.e("sf-root", "起不来 su：" + lastErr);
            return new Result(-1, "", "su 不可用：" + lastErr, false,
                    System.currentTimeMillis() - t0);
        }
        try {
            outG = new StreamGobbler(p.getInputStream());
            errG = new StreamGobbler(p.getErrorStream());
            outG.start();
            errG.start();

            final Process fp = p;
            final java.util.concurrent.atomic.AtomicBoolean killed =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            ScheduledFuture<?> killer = TIMER.schedule(new Runnable() {
                @Override
                public void run() {
                    killed.set(true);
                    try {
                        fp.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }, timeoutMs, TimeUnit.MILLISECONDS);

            int code;
            try {
                code = p.waitFor();
            } finally {
                killer.cancel(false);
            }
            outG.join(2000);
            errG.join(2000);

            return new Result(code, outG.text(), errG.text(), killed.get(),
                    System.currentTimeMillis() - t0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, outG == null ? "" : outG.text(), "被中断", false,
                    System.currentTimeMillis() - t0);
        } catch (Exception e) {
            return new Result(-1, outG == null ? "" : outG.text(),
                    String.valueOf(e.getMessage()), false,
                    System.currentTimeMillis() - t0);
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 是否已经拿到 root（会触发一次授权框）。 */
    public static boolean haveRoot() {
        Result r = execSync("id", 60000);
        return r.ok() && r.out != null && r.out.contains("uid=0");
    }

    private static final class StreamGobbler extends Thread {
        private final InputStream in;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        StreamGobbler(InputStream in) {
            this.in = in;
            setDaemon(true);
        }

        @Override
        public void run() {
            byte[] b = new byte[4096];
            try {
                int n;
                while ((n = in.read(b)) > 0) {
                    // 只留最后 512KB：日志类命令可能吐很多，全留没必要
                    if (buf.size() < 512 * 1024) buf.write(b, 0, n);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }

        String text() {
            return new String(buf.toByteArray());
        }
    }
}
