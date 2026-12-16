/* 仅使用调用方传入的设备临时目录，不接管真实节点。 */
static int sf_kt_fixture(const char *dir, const char *name, const char *value) {
  char path[384];
  snprintf(path, sizeof path, "%s/%s", dir, name);
  return write_text_file(path, value);
}

static int sf_ktune_checks(const char *dir) {
  struct policy pol[2] = {{0}};
  if (strlen(dir) + sizeof "/policy6" > sizeof pol[0].dir) return 2;
  snprintf(pol[0].dir, sizeof pol[0].dir, "%s/policy0", dir);
  snprintf(pol[1].dir, sizeof pol[1].dir, "%s/policy6", dir);
  pol[0].hw_max = 3532800;
  pol[1].hw_max = 4320000;
  char priv[2][220], global[220], up0[260], journal[260];
  snprintf(priv[0], sizeof priv[0], "%s/walt", pol[0].dir);
  snprintf(priv[1], sizeof priv[1], "%s/walt", pol[1].dir);
  snprintf(global, sizeof global, "%s/walt", dir);
  snprintf(up0, sizeof up0, "%s/up_rate_limit_us", priv[0]);
  snprintf(journal, sizeof journal, "%s/tune.saved", dir);
  if (mkdir(pol[0].dir, 0700) || mkdir(pol[1].dir, 0700) || mkdir(priv[0], 0700) ||
      mkdir(priv[1], 0700) || mkdir(global, 0700)) return 2;
  for (int i = 0; i < 2; i++)
    if (sf_kt_fixture(pol[i].dir, "scaling_governor", "walt\n")) return 2;
  if (sf_kt_fixture(priv[0], "up_rate_limit_us", "000\n") ||
      sf_kt_fixture(priv[1], "up_rate_limit_us", "1000\n") ||
      sf_kt_fixture(global, "down_rate_limit_us", "2000\n")) return 2;

  struct kt_plan plan;
  kt_build_plan(&plan, pol, 2, dir, 2, NULL);
  int lo = plan.rows[0].node[KT_UP], hi = plan.rows[1].node[KT_UP];
  int down = plan.rows[0].node[KT_DOWN];
  if (lo < 0 || hi < 0 || down < 0) return 2;
  sf_check(kt_mode(0) == 0 && kt_mode(1) == 1 && kt_mode(2) == 2 && kt_mode(3) == 3 && kt_mode(-1) == 0,
           "保留四档内核调优选择", NULL);
  sf_check(plan.supported == 3 && plan.nodes[lo].want == 750 && plan.nodes[hi].want == 1000,
           "WALT 按簇设升频间隔，低簇更快响应", NULL);
  sf_check(down == plan.rows[1].node[KT_DOWN] && plan.nodes[down].want == 2000 &&
           plan.nodes[down].refs == 2, "共享降频节点只规划一次，保留系统值", NULL);
  kt_build_plan(&plan, pol, 2, dir, 0, NULL);
  lo = plan.rows[0].node[KT_UP];
  sf_check(plan.supported == 3 && plan.nodes[lo].base == plan.nodes[lo].want,
           "关闭时仍能识别节点，不生成新的调优写入", NULL);
  if (chmod(up0, 0444)) return 2;
  kt_build_plan(&plan, pol, 2, dir, 2, NULL);
  lo = plan.rows[0].node[KT_UP];
  sf_check(lo >= 0 && !plan.nodes[lo].writable && plan.nodes[lo].want == plan.nodes[lo].base,
           "只读节点不上单", NULL);
  if (chmod(up0, 0644) || sf_kt_fixture(pol[1].dir, "scaling_governor", "scx\n")) return 2;
  kt_build_plan(&plan, pol, 2, dir, 2, NULL);
  down = plan.rows[0].node[KT_DOWN];
  sf_check(plan.rows[1].node[KT_UP] == -1 && down >= 0 && !plan.nodes[down].writable,
           "跳过厂商 governor，不接管使用者未确认的共享节点", NULL);

  if (sf_kt_fixture(pol[1].dir, "scaling_governor", "walt\n") ||
      sf_kt_fixture(priv[0], "hispeed_load", "90\n")) return 2;
  cfg.kt_hispeed = 82;
  for (int i = 0; i < 4; i++) cfg.kt_up[i] = cfg.kt_dn[i] = -1;
  cfg.kt_up[0] = 900;
  kt_build_plan(&plan, pol, 2, dir, 3, NULL);
  lo = plan.rows[0].node[KT_UP]; hi = plan.rows[1].node[KT_UP];
  int hs = plan.rows[0].node[KT_HS];
  sf_check(lo >= 0 && hi >= 0 && hs >= 0 && plan.nodes[lo].want == 500 &&
           plan.nodes[hi].want == 900 && plan.nodes[hs].want == 82,
           "自定义升频和 hispeed 按簇规划，未指定项用预设", NULL);
  cfg.kt_up[1] = 720;
  kt_build_plan(&plan, pol, 2, dir, 3, NULL);
  lo = plan.rows[0].node[KT_UP];
  sf_check(lo >= 0 && plan.nodes[lo].want == 720,
           "双簇机小核读取界面第二个自定义键", NULL);

  if (sf_kt_fixture(priv[0], "up_rate_limit_us", "100\n")) return 2;
  struct ktune_node own = {.before = 100, .want = 250};
  snprintf(own.path, sizeof own.path, "%s", up0);
  sf_check(ktune_commit(journal, &own, 1) == 1 && kt_read(up0) == 250 &&
           kt_original(journal, up0, 250) == 100, "写前记账，按真实回读确认", NULL);
  if (unlink(up0)) return 2;
  int kept = ktune_restore_at(journal) < 0 && access(journal, F_OK) == 0;
  if (sf_kt_fixture(priv[0], "up_rate_limit_us", "250\n")) return 2;
  sf_check(kept && !ktune_restore_at(journal) && kt_read(up0) == 100,
           "节点暂时消失保留记录，重新出现后归还原值", NULL);
  /* 游戏入口会读取多本账；仅在测试构建显式隔离运行目录后执行。 */
  if (strncmp(TMP_RUN, "/data/local/tmp/", 16) || strncmp(SF_DATADIR, "/data/local/tmp/", 16)) {
    printf("KTune: 通过 %d，失败 %d（未隔离运行目录，跳过交权联测）\n", sf_passes, sf_fails);
    return sf_fails ? 1 : 0;
  }
  /* 模拟日用写入后厂商临时覆盖，交权前回弹；另一簇交权时离线。 */
  char up6[260], hs0[260], dn[260];
  snprintf(up6, sizeof up6, "%s/up_rate_limit_us", priv[1]);
  snprintf(hs0, sizeof hs0, "%s/hispeed_load", priv[0]);
  snprintf(dn, sizeof dn, "%s/down_rate_limit_us", global);
  struct ktune_node rows[4] = {{.before=0,.want=1500}, {.before=0,.want=1000},
                              {.before=85,.want=90}, {.before=2000,.want=0}};
  const char *paths[] = {up0, up6, hs0, dn};
  for (int i = 0; i < 4; i++) {
    snprintf(rows[i].path, sizeof rows[i].path, "%s", paths[i]);
    if (write_num(paths[i], rows[i].before)) return 2;
  }
  if (ktune_commit(KTUNE_JOURNAL, rows, 4) != 4) return 2;
  if (write_num(up6, 400) || write_num(hs0, 93)) return 2;
  sf_check(kt_check_ownership_at(KTUNE_JOURNAL) == 2 && kt_read(up6) == 400 &&
           kt_original(KTUNE_JOURNAL, up6, 1000) == 0, "巡检临时让位但保留写前值", NULL);
  if (write_num(up6, 1000) || unlink(up0)) return 2;
  cfg.kernel_tune = 2;
  snprintf(g_game, PKG_LEN, "com.tencent.tmgp.sgame");
  unlock_game();
  sf_check(game_release_pending() && kt_target_style() == 0 && kt_read(up6) == 0 &&
           kt_read(hs0) == 93 && kt_read(dn) == 2000, "游戏撤回升降频，保留厂商最新 hispeed，离线项待重试", NULL);
  if (write_num(dn, 0) || sf_kt_fixture(priv[0], "up_rate_limit_us", "1500\n")) return 2;
  g_game_release_next = 0;
  retry_game_release();
  sf_check(!game_release_pending() && kt_read(up0) == 0 && kt_read(dn) == 0 &&
           access(KTUNE_JOURNAL, F_OK), "重试只归还缺失项，已交还的同值节点不再写", NULL);
  /* 真机 SCX 游戏态卸载 WALT，回切后内核会重新显示此前的参数。 */
  if (ktune_commit(KTUNE_JOURNAL, &rows[1], 1) != 1 || unlink(up6) ||
      sf_kt_fixture(pol[1].dir, "scaling_governor", "scx\n")) return 2;
  ktune_restore();
  sf_check(g_kt_deferred && !game_release_pending() && !access(KTUNE_JOURNAL, F_OK),
           "SCX 已接管时保留 WALT 快照，不阻塞游戏交权", NULL);
  if (sf_kt_fixture(pol[1].dir, "scaling_governor", "walt\n") ||
      sf_kt_fixture(priv[1], "up_rate_limit_us", "1000\n")) return 2;
  ktune_restore();
  sf_check(!g_kt_deferred && !game_release_pending() && kt_read(up6) == 0,
           "原调速器回挂时撤销上轮的模块值", NULL);
  g_npol = 2; memcpy(g_pol, pol, sizeof pol);
  ktune_apply(2);
  sf_check(!g_ktune_written && kt_read(up6) == 0 && kt_read(up0) == 0 && kt_read(hs0) == 93,
           "游戏内误触调优入口也不会重新接管", NULL);
  /* 两簇使用同一预设，一簇原本就是 90，另一簇由 85 调到 90。 */
  strcpy(g_state, "normal"); strcpy(g_reason, "-");
  cfg.kt_hispeed = -1;
  if (sf_kt_fixture(priv[0], "hispeed_load", "90\n") ||
      sf_kt_fixture(priv[1], "hispeed_load", "85\n")) return 2;
  char hs6[260];
  snprintf(hs6, sizeof hs6, "%s/hispeed_load", priv[1]);
  ktune_apply(2);
  sf_check(kt_read(hs0) == 90 && kt_read(hs6) == 85 && kt_read(dn) == 0,
           "预设不把不同簇的原厂 hispeed 或降频间隔强行改成同值", NULL);
  ktune_restore();
  cfg.kt_hispeed = 90;
  ktune_apply(3);
  kt_build_plan(&plan, pol, 2, dir, 3, KTUNE_JOURNAL);
  int a = plan.rows[0].node[KT_HS], b = plan.rows[1].node[KT_HS];
  if (a < 0 || b < 0) return 2;
  char records[2048];
  if (read_file(KTUNE_JOURNAL, records, sizeof records)) return 2;
  sf_check(kt_read(hs0) == 90 && !strcmp(kt_base_source(&plan.nodes[a]), "live") &&
           !strstr(records, hs0) && strstr(records, hs6), "原本为 90 不写入、不记为模块接管", NULL);
  sf_check(kt_read(hs6) == 90 && plan.nodes[b].base == 85 &&
           !strcmp(kt_base_source(&plan.nodes[b]), "journal"), "同为 90 能区分写前值和现场值", NULL);
  unlock_game();
  sf_check(kt_read(hs0) == 90 && kt_read(hs6) == 85 && !game_release_pending(),
           "进游戏按簇保留 90、还原 85，不用预设猜测原值", NULL);
  printf("KTune: 通过 %d，失败 %d\n", sf_passes, sf_fails);
  return sf_fails ? 1 : 0;
}
