/* 深睡只给原有 CPU 巡检提供目标，不单独写节点，不改变日用上限或最低频。 */
#ifndef SF_SLEEP_CAP_H
#define SF_SLEEP_CAP_H

#define SLEEP_SIGNAL RUN_DIR "/ds_idle"
#define BAT_BASE "/sys/class/power_supply/battery/"

static long sleep_elapsed_ms(void) {
  struct timespec ts;
  return clock_gettime(CLOCK_BOOTTIME, &ts) ? -1 : ts.tv_sec * 1000L + ts.tv_nsec / 1000000;
}

static int sleep_battery_state(void) {
  char status[48];
  if (read_file(BAT_BASE "status", status, sizeof status)) return -1;
  if (!strcasecmp(status, "Charging") || !strcasecmp(status, "Full")) return 0;
  if (strcasecmp(status, "Discharging")) return -1;
  return read_num("/sys/class/power_supply/usb/online") != 1 &&
         read_num("/sys/class/power_supply/wireless/online") != 1 &&
         read_num("/sys/class/power_supply/ac/online") != 1;
}

static long sleep_charge_uah(void) {
  long full = read_num(BAT_BASE "charge_full");
  if (full <= 0) full = read_num(BAT_BASE "charge_full_design");
  long remaining = read_num(BAT_BASE "charge_counter");
  return meter_sane(remaining, full) ? remaining : -1;
}

static int sleep_stamp_valid(const char *text, long now, long pid, long lock) {
  long owner, stamp;
  char extra;
  return pid > 1 && pid == lock && pid <= 4194304 &&
         sscanf(text, "%ld %ld %c", &owner, &stamp, &extra) == 2 && owner == pid &&
         stamp > 0 && now >= stamp && now - stamp <= 90;
}

/* 配置修改和上一轮熄屏遗留的信号不能跨会话复用。 */
static int sleep_enabled(void) {
  FILE *f=fopen(SF_DATADIR "/dsleep.conf", "re");
  if (!f) return 0;
  char line[512], value, tail;
  int enabled=0;
  while (fgets(line,sizeof line,f)) {
    if (!strchr(line,'\n') && !feof(f)) break;
    line[strcspn(line,"#")]=0;
    int start=0;
    (void)sscanf(line," enable = %n",&start);
    if (start) { enabled=sscanf(line+start,"%c %c",&value,&tail)==1 && value=='1'; break; }
  }
  fclose(f);
  return enabled;
}

static void sleep_invalidate(void) {
  off_event.reject_through=sleep_elapsed_ms()/1000;
  off_event.rejected_file=file_stamp(SLEEP_SIGNAL);
  g_sleep_idle=g_sleep_trim=0;
}

/* 低电流不是 Doze。只认本次启动、仍在运行的深睡脚本刚确认的 IDLE。 */
static int sleep_signal_live(void) {
  char msg[80], path[64], cmd[512];
  if (read_file(SLEEP_SIGNAL, msg, sizeof msg)) return 0;
  long pid = read_num(RUN_DIR "/dsleep.pid"), stamp, owner;
  if (!sleep_stamp_valid(msg, sleep_elapsed_ms()/1000, pid, read_num(RUN_DIR "/dsleep.lock.d/pid")) ||
      sscanf(msg,"%ld %ld",&owner,&stamp)!=2 || stamp < off_event.reject_through ||
      (stamp==off_event.reject_through && off_event.rejected_file==file_stamp(SLEEP_SIGNAL)) || !sleep_enabled()) return 0;
  snprintf(path, sizeof path, "/proc/%ld/cmdline", pid);
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  ssize_t n = read(fd, cmd, sizeof cmd);
  close(fd);
  for (ssize_t i = 0; i < n; ) {
    size_t size = strnlen(cmd+i, n-i);
    if (size == (size_t)(n-i)) return 0;
    if (!strcmp(cmd+i, SF_MODDIR "/scripts/deep_sleep.sh")) {
      if (off_event.expiry >= 0 && !off_expiry_arm(stamp+91)) return 0;
      return 1;
    }
    i += size + 1;
  }
  return 0;
}

static void sleep_refresh(int changed) {
  g_sleep_idle = !changed && sleep_signal_live() && sleep_battery_state() == 1;
  g_sleep_trim = 0;
  if (!g_sleep_idle || !g_screen_off || !g_soff_keep || cfg.screen_policy != SCREEN_CAP ||
      !off_fast_ready() || g_sleep_watch < 0 || strcmp(g_state, "normal") || g_game[0] || g_cam_hold ||
      screen_sig_read() != 0 || g_cpu_reacquire_at > mono_ms()) return;
  long ma = batt_current_ma_now();
  if (ma < 0 || ma >= cfg.idle_current_ma) return;
  int psi = psi_cpu_pct();
  g_sleep_trim = psi >= 0 && psi < 3;
}

static long sleep_target(struct policy *p, long cur, long base) {
  /* 保留撤回标记直到基础帽回读成功，避免智能巡检把附加帽误判为平台低帽。 */
  if (!cpu_cap_owned(p, cur) || cur != p->sleep_opp) p->sleep_opp = p->sleep_base = 0;
  if (!g_sleep_trim || !g_screen_off || !g_soff_keep || cfg.screen_policy != SCREEN_CAP ||
      strcmp(g_state, "normal") || p->cap_explicit || p->be != CAP_BE_SYSFS ||
      !cpu_cap_owned(p, cur) || (cur != base && !p->sleep_opp) || !freq_sane(p, base)) return base;
  int valid = 0;
  long opp = snap_freq_chk(p, base-1, &valid);
  if (!valid || !freq_sane(p, opp) || opp < cap_floor_m_for(p)) return base;
  char node[256];
  snprintf(node, sizeof node, "%s/scaling_min_freq", p->dir);
  if (!sleep_opp_safe(base, opp, read_num(node), p->hw_max)) return base;
  snprintf(node, sizeof node, "%s/scaling_cur_freq", p->dir);
  long live = read_num(node);
  if (live <= 0 || live >= opp || (p->sleep_opp && opp != p->sleep_opp)) return base;
  p->sleep_opp = opp;
  p->sleep_base = base;
  return opp;
}

/* 不接管新节点。普通退出只还原附加档；亮屏还可直接放宽智能模式自己的熄屏空闲帽。
 * 统一账本复核设备身份、写前值和下限。低帽遮挡或离线留给常规巡检。 */
static void sleep_release_now(int waking) {
  g_sleep_trim=0;
  if (strcmp(g_state,"normal")) return;
  for (int i=0; i<g_npol; i++) {
    struct policy *p=&g_pol[i];
    int warm = waking && g_screen_off && g_soff_keep && cfg.strategy==1 && cfg.screen_policy==SCREEN_CAP &&
               !p->cap_explicit && !g_cam_hold && !g_game[0] && p->wake_cap>p->cap;
    if ((!p->sleep_opp && !warm) || p->be!=CAP_BE_SYSFS) continue;
    char path[256];
    snprintf(path,sizeof path,"%s/scaling_max_freq",p->dir);
    long cur=read_num(path);
    p->cap_check_at=0;
    if (cur<=0 || cpu_cap_sync(p,path,cur)!=CAP_READY) continue;
    if ((cur!=p->sleep_opp && !(warm && cur==p->cap)) || !cpu_cap_owned(p,cur)) {
      p->sleep_opp=p->sleep_base=0;
      continue;
    }
    long base=p->sleep_base;
    if (p->cap>0 && p->cap<base) base=p->cap;
    if (warm) base=p->wake_cap;
    if (base>cur && freq_sane(p,base) && cpu_cap_write(p,path,cur,base)==1)
      p->sleep_opp=p->sleep_base=0;
  }
}

static int off_event_dispatch(int events) {
  if (!events) return 0;
  set_timer_slack(50000UL);
  sleep_invalidate();
  if (events & OFF_LIT) off_event.lit=1;
  sleep_release_now(off_event.lit);
  off_notify(off_event.lit);
  return 1;
}

/* 不增加采样定时器。熄屏的自适应快照可能停留在插电前，直接确认电池状态。 */
static void sleep_stats_sample(int off, int handback, int charging, long mw) {
  int battery = sleep_battery_state();
  int discharge = battery == 1 && (off || !charging);
  long elapsed = sleep_elapsed_ms();
  g_stat_power = battery < 0 ? "unknown" : !discharge ? "plugged" :
                 off ? (g_sleep_idle ? "idle" : "off") : handback ? "handback" :
                 mw > 0 ? "on" : "sensor";
  energy_window_update(&g_energy_session, elapsed,
      discharge && !off && !handback && mw > 0 ? mw : -1);
  long uah = -1;
  int phase = DRAIN_NONE;
  if (off && discharge) {
    uah = sleep_charge_uah();
    g_stat_meter = uah > 0 ? 1 : -1;
    phase = g_sleep_idle ? DRAIN_IDLE : DRAIN_OFF;
  }
  standby_sample(&g_standby, elapsed, phase, uah);
}
#endif
