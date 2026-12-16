/* 扫码只判场景。实际交权复用主循环和原有账本，绝不直接写 CPU/GPU。 */
#ifndef SF_SCAN_CAMERA_H
#define SF_SCAN_CAMERA_H
#define SCAN_HINT_FILE "/data/user/0/com.mess1on.socfreqcap/files/fg_camera"
#define SCAN_WX "com.tencent.mm"
#define SCAN_ALI "com.eg.android.AlipayGphone"

static int scan_app(const char *pkg) {
  if (!pkg) return 0;
  return !strcmp(pkg, SCAN_WX) ? 1 : !strcmp(pkg, SCAN_ALI) ? 2 : 0;
}

struct scan_state {
  int app;
  long hint_at, until, next, denied_until;
};
static struct scan_state g_scan;

/* 权限为 allow/foreground、过去用过、曾经拒绝过，都不代表此刻相机正在工作。 */
static int scan_op_line(const char *line) {
  line += strspn(line, " \t");
  if (strncmp(line, "CAMERA:", 7) && strncmp(line, "android:camera:", 15)) return -1;
  if (strstr(line, "(running)") || strstr(line, "(running,") ||
      strstr(line, " running=true") || strstr(line, " running=1;")) return 1;
  return 0;
}

static int scan_camera_running(int app) {
  /* 仅查询固定包名的 CAMERA 操作，不读相机缓冲、屏幕或交易内容。 */
  const char *cmd = app == 1 ? "timeout 1 cmd appops get --user current " SCAN_WX " CAMERA 2>/dev/null" :
                    app == 2 ? "timeout 1 cmd appops get --user current " SCAN_ALI " CAMERA 2>/dev/null" : NULL;
  if (!cmd) return -1;
  FILE *f = popen(cmd, "r");
  if (!f) return -1;
  char line[768]; int active = -1;
  while (fgets(line, sizeof line, f)) {
    int rc = scan_op_line(line);
    if (rc > active) active = rc;
  }
  int failed = ferror(f);
  return pclose(f) || failed ? -1 : active;
}

/* 入口提示只预留启动时间；相机可用性变化只触发复核，不能证明是谁在用。 */
static int scan_hint_parse(const char *text, int app, long now, long last, long *at) {
  char pkg[64], kind[12], extra; long stamp;
  if (app <= 0 || sscanf(text, "%63s %11s %ld %c", pkg, kind, &stamp, &extra) != 3 ||
      scan_app(pkg) != app || stamp <= 0 || stamp <= last || stamp > now || now-stamp > 1800) return 0;
  int rc = !strcmp(kind, "scan") ? 2 : !strcmp(kind, "probe") ? 1 : 0;
  if (rc) *at = stamp;
  return rc;
}

static int scan_hint(int app, long now, long *at) {
  if (!cfg.fg_acc) return 0;
  int fd = open(SCAN_HINT_FILE, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
  if (fd < 0) return 0;
  char line[112]; struct stat st;
  int valid = !fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_size > 0 && st.st_size < sizeof line;
  ssize_t n = valid ? read(fd, line, sizeof line - 1) : -1;
  close(fd);
  if (n <= 0 || n != st.st_size || memchr(line, 0, n)) return 0;
  line[n] = 0;
  return scan_hint_parse(line, app, now, g_scan.hint_at, at);
}

static void scan_reset(void) {
  /* 已消费的事件不能在切回原应用时再次使用。 */
  g_scan = (struct scan_state){.hint_at=g_scan.hint_at};
}

static int scan_step(int app, long now, int event, long at, int active, int assisted) {
  if (g_scan.app != app) scan_reset();
  if (!app || now <= 0) { scan_reset(); return 0; }
  g_scan.app = app;
  if (event) g_scan.hint_at = at;
  if (event == 2) {
    g_scan.until = now + 3000;
    g_scan.next = now + 1100;
    g_scan.denied_until = 0;
  } else if (active == 1) {
    /* 只凭新的在用证据续期；关相机后给识别结果和支付页面留短暂过渡。 */
    g_scan.until = now + 3000;
    g_scan.next = now + 1500;
    g_scan.denied_until = 0;
  } else if (active != -2) {
    if (active < 0) g_scan.denied_until = now + 15000;
    else g_scan.denied_until = 0;
    g_scan.next = now + (event == 1 ? 350 : now < g_scan.until ? 900 : assisted ? 8000 : 1500);
  }
  return now < g_scan.until;
}

static int scan_protected(const char *fg, int eligible) {
  int app = eligible && cfg.camera_hold && !g_screen_off ? scan_app(fg) : 0;
  if (!app || screen_sig_read() == 0) { scan_reset(); return 0; }
  if (g_scan.app != app) scan_reset();
  long now = sleep_elapsed_ms(), at = 0;
  int event = scan_hint(app, now, &at);
  int assisted = cfg.fg_acc && g_acc_kind == 1 && !strcmp(g_acc_seen, fg);
  int active = -2;
  if (event != 2 && (event || (now >= g_scan.next && now >= g_scan.denied_until))) {
    active = scan_camera_running(app);
    now = sleep_elapsed_ms();
  }
  return scan_step(app, now, event, at, active, assisted);
}

static int scan_wait_ms(int ms) {
  if (!g_scan.app) return ms;
  long now = sleep_elapsed_ms();
  long next = g_scan.next > g_scan.denied_until ? g_scan.next : g_scan.denied_until;
  if (g_scan.until > 0 && !strcmp(g_reason, "camera") && g_scan.until < next) next = g_scan.until;
  if (next <= now) return 0;
  return next-now < ms ? (int)(next-now) : ms;
}
#endif
