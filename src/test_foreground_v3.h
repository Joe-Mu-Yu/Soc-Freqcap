#ifndef SF_TEST_FOREGROUND_V3_H
#define SF_TEST_FOREGROUND_V3_H

/* 在 test_real.c 的 sf_check、sf_stream 定义之后包含；从自检入口调用
 * sf_foreground_v3_checks()。只喂快照和模拟时刻，不执行系统前台查询。 */
static int sf_foreground_v3_checks(void) {
  int before = sf_fails, old_off = g_screen_off, old_cadence = cfg.probe_cadence;
  int old_count = g_npkg, old_kind = g_acc_kind, old_ready = g_fast_ready;
  long old_at = g_fg_probed_at, old_home = g_home_verified_ms, old_good = g_last_good_ms;
  char old_state[sizeof g_state], old_fg[PKG_LEN], old_game[PKG_LEN], old_hint[PKG_LEN];
  memcpy(old_state, g_state, sizeof old_state);
  memcpy(old_fg, g_fg, sizeof old_fg);
  memcpy(old_game, g_pkgs[0], sizeof old_game);
  memcpy(old_hint, g_acc_seen, sizeof old_hint);
  size_t old_ai_count = g_ai_apps.count;
  struct ai_app_row old_ai = g_ai_apps.rows[0];
  struct fg_top_key old_fast = g_fast_key;
  unsigned char old_probe[sizeof g_fg_probe];
  memcpy(old_probe, &g_fg_probe, sizeof old_probe);

  cfg.probe_cadence = 1;
  g_screen_off = 0;
  strcpy(g_state, "normal");
  strcpy(g_fg, "com.test.chat");
  strcpy(g_pkgs[0], "com.test.game");
  g_npkg = 1;
  g_ai_apps.count = 0;
  g_fast_key = (struct fg_top_key){ .ids = {105, 210}, .count = 2, .ambiguous = 1,
                                   .names = 87, .games_stamp = 19 };
  g_fg_probe.top = g_fast_key;
  strcpy(g_fg_probe.pkg, g_fg);
  g_fg_probe.failed = 0;
  g_fg_probed_at = 1000;
  sf_check(fg_probe_cached(6000, 0, 0, -1, "") == 1 &&
           fg_probe_cached(11000, 0, 0, 1, g_fg) == 1 &&
           !fg_probe_cached(16000, 0, 0, 1, g_fg) && g_fg_probed_at == 1000,
           "多候选社交：5 秒巡检复用两次，15 秒绝对到期，命中不续期", NULL);
  sf_check(!fg_probe_cached(999, 0, 0, -1, "") && !fg_probe_cached(6000, 1, 0, -1, "") &&
           !fg_probe_cached(6000, 0, 1, 1, g_fg) && !fg_probe_cached(6000, 0, 0, 0, g_fg) &&
           !fg_probe_cached(6000, 0, 0, 1, "com.test.other"),
           "时钟回退、强制、持有游戏、单行或冲突推送必须重新取证", NULL);
  g_fast_key.ids[0]++;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "多候选中仅一个 PID 改变也失效", NULL);
  g_fast_key = g_fg_probe.top;
  g_fast_key.names++;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "原 PID 进程身份变化不能沿用旧焦点", NULL);
  g_fast_key = g_fg_probe.top;
  g_fast_key.games_stamp++;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "游戏表变更不能沿用旧裁决", NULL);
  g_fast_key = g_fg_probe.top;
  g_fast_key.incomplete = g_fg_probe.top.incomplete = 1;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "截断或跨 ROM 缺测不能作为稳定集合", NULL);
  g_fast_key.incomplete = g_fg_probe.top.incomplete = 0;
  g_fast_key.game = g_fg_probe.top.game = 1;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "多候选夹有游戏必须实探", NULL);
  g_fast_key.game = g_fg_probe.top.game = 0;
  g_screen_off = 1;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "熄屏不复用亮屏包名", NULL);
  g_screen_off = 0;
  cfg.probe_cadence = 0;
  sf_check(!fg_probe_cached(6000, 0, 0, -1, ""), "关闭探测节流后不再复用", NULL);
  cfg.probe_cadence = 1;
  g_ai_apps.count = 1;
  strcpy(g_ai_apps.rows[0].pkg, g_fg);
  g_ai_apps.rows[0].cap = (struct ai_app_cap){65, 0, 0};
  sf_check(!fg_probe_cached(6000, 0, 0, 1, g_fg), "非零 AI 上限不得借普通缓存确认焦点", NULL);
  g_ai_apps.count = 0;

  g_fg_probe.failed = 1;
  g_fg_probe.pkg[0] = 0;
  sf_check(fg_probe_cached(6000, 0, 0, -1, "") == -1 &&
           !fg_probe_cached(9000, 0, 0, -1, "") && !fg_probe_cached(6000, 0, 1, -1, "") &&
           !fg_probe_cached(6000, 0, 0, 1, g_pkgs[0]),
           "缺测仅短暂退避，达到期限、进入或退出游戏不能退避", NULL);
  g_acc_kind = 1;
  strcpy(g_acc_seen, g_fg);
  sf_check(!fg_push_changed(1, g_fg) && fg_push_changed(0, g_fg) && fg_push_changed(-1, "") &&
           fg_push_changed(1, g_pkgs[0]), "同包心跳不唤醒，降级、断连、切包立即失效", NULL);
  g_acc_kind = 0;
  sf_check(fg_push_changed(1, g_fg), "同包单行升级窗口证据也触发唤醒", NULL);
  g_acc_kind = -1;
  sf_check(fg_push_changed(1, g_fg), "断连后同包重连仍要重新裁决", NULL);
  g_last_good_ms = g_home_verified_ms = 1000;
  g_fast_ready = 1;
  fg_invalidate();
  sf_check(!g_fast_ready && !g_home_verified_ms && !g_last_good_ms &&
           !fg_probe_cached(6000, 0, 0, -1, ""), "事件同时清除快照、桌面、短缓存和退避", NULL);

  char pkg[PKG_LEN] = {0};
  int ev = FG_WIN_UNKNOWN;
  FILE *f = sf_stream("mCurrentFocus=Window{abc u0 com.tencent.wetype/.Keyboard}\n"
                      "* Task{a #1 A=10001:com.test.game visible=true visibleRequested=true mode=fullscreen }\n");
  sf_check(f && !fg_from_stream_ex(f, pkg, &ev) && !strcmp(pkg, g_pkgs[0]) &&
           ev == FG_WIN_VISIBLE && !fg_window_confirms_exit(ev, pkg),
           "输入法遮挡时保留下层游戏，不升级为直接焦点", NULL);
  if (f) fclose(f);

  memcpy(&g_fg_probe, old_probe, sizeof old_probe);
  g_fast_key = old_fast;
  g_ai_apps.count = old_ai_count;
  g_ai_apps.rows[0] = old_ai;
  memcpy(g_state, old_state, sizeof old_state);
  memcpy(g_fg, old_fg, sizeof old_fg);
  memcpy(g_pkgs[0], old_game, sizeof old_game);
  memcpy(g_acc_seen, old_hint, sizeof old_hint);
  g_npkg = old_count;
  g_acc_kind = old_kind;
  g_fast_ready = old_ready;
  g_fg_probed_at = old_at;
  g_home_verified_ms = old_home;
  g_last_good_ms = old_good;
  g_screen_off = old_off;
  cfg.probe_cadence = old_cadence;
  return sf_fails != before;
}
#endif
