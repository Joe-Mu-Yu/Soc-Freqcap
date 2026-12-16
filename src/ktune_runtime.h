/* Included by socfreqd.c after policy, topology and config helpers. */
#include "ktune_plan.h"

/* Boot-local journal; reuse Beta9's three-column format. */
#define KTUNE_JOURNAL TMP_RUN "/ktune.saved"
struct ktune_node { char path[KT_PATH_LEN]; long before, want; };
static int g_ktune_style = -1, g_ktune_written;
static long g_kt_check_at;
static char g_kt_yielded[MAX_POLICY * KT_COUNT][KT_PATH_LEN];
static int g_kt_restore_pending, g_kt_deferred;
enum { KT_DEFERRED = -2 };

/* ColorOS 进游戏可能从 walt 切到 scx。只有原目录消失且确实换了
   调速器，才视作原参数不再生效；离线、权限不足仍按恢复失败处理。 */
static int kt_governor_inactive(const char *path) {
  const char *leaf = strrchr(path, '/');
  if (!leaf || access(path, F_OK) == 0 || errno != ENOENT) return 0;
  const char *gov = leaf;
  while (gov > path && gov[-1] != '/') gov--;
  if (gov == path || leaf - gov >= 32) return 0;
  char old[32], current[32], node[KT_PATH_LEN];
  snprintf(old, sizeof old, "%.*s", (int)(leaf - gov), gov);
  if (!kt_allowed_gov(old)) return 0;
  int len = snprintf(node, sizeof node, "%.*sscaling_governor", (int)(gov - path), path);
  return len > 0 && len < (int)sizeof node && !read_file(node, current, sizeof current) &&
         current[0] && strcmp(current, old);
}
static int g_kt_nyielded;

static int kt_yielded(const char *path) {
  for (int i = 0; i < g_kt_nyielded; i++)
    if (!strcmp(g_kt_yielded[i], path)) return 1;
  return 0;
}

static void kt_mark_yielded(const char *path) {
  if (g_kt_nyielded < MAX_POLICY * KT_COUNT && !kt_yielded(path)) {
    snprintf(g_kt_yielded[g_kt_nyielded++], KT_PATH_LEN, "%s", path);
    log("内核调优：节点值已变或写入未确认，本场景让位 %s", path);
  }
}

static int ktune_save(const char *journal, const struct ktune_node *nodes, int n);

/* 每条记录独立结算：只撤回仍等于模块写入值的节点。已归还的节点不能
   因另一簇离线而留在重试清单里，否则会覆盖系统后来设置的同值。 */
static int ktune_restore_at(const char *journal) {
  FILE *f = fopen(journal, "r");
  if (!f) return errno == ENOENT ? 0 : -1;
  char line[400];
  struct ktune_node rows[MAX_POLICY * KT_COUNT];
  int n = 0, bad = 0;
  while (fgets(line, sizeof line, f)) {
    int end = 0;
    if (n >= MAX_POLICY * KT_COUNT ||
        sscanf(line, "%319s %ld %ld%n", rows[n].path, &rows[n].before, &rows[n].want, &end) != 3 ||
        line[end] != '\n' || rows[n].before < 0 || rows[n].want < 0) { bad = 1; break; }
    n++;
  }
  if (ferror(f)) bad = 1;
  if (fclose(f) || bad) return -1;
  int left = 0, inactive = 0;
  for (int i = 0; i < n; i++) {
    struct ktune_node *r = &rows[i];
    long cur = kt_read(r->path);
    if (cur == r->want && cur != r->before) {
      /* 写前复核，期间厂商已接管则不再写入。 */
      cur = kt_read(r->path);
      if (cur == r->want) {
        if (write_num(r->path, r->before)) { rows[left++] = *r; continue; }
        cur = kt_read(r->path);
        if (cur == r->before) log("内核调优已还原 %s：%ld -> %ld", r->path, r->want, cur);
      }
    }
    if (cur < 0 || (cur == r->want && cur != r->before)) {
      if (cur < 0 && kt_governor_inactive(r->path)) inactive++;
      rows[left++] = *r;
    }
    else if (cur != r->before) log("内核调优交还：保留系统值 %s = %ld", r->path, cur);
  }
  if ((!left || left < n) && ktune_save(journal, rows, left)) return -1;
  if (left && left == inactive) return KT_DEFERRED;
  return left ? -1 : 0;
}

static void ktune_restore(void) {
  g_ktune_style = -1;
  g_ktune_written = 0;
  g_kt_check_at = 0;
  g_kt_nyielded = 0;
  int result = ktune_restore_at(KTUNE_JOURNAL);
  if (result == KT_DEFERRED && !g_kt_deferred)
    log("内核调优：系统已切换调速器，原参数不生效，待原调速器返回后复核");
  if (result == -1 && !g_kt_restore_pending)
    log("WARN 内核调优尚未完全还原，保留本次开机账本");
  g_kt_deferred = result == KT_DEFERRED;
  g_kt_restore_pending = result == -1;
}

static int ktune_save(const char *journal, const struct ktune_node *nodes, int n) {
  if (!n) return unlink(journal) && errno != ENOENT ? -1 : 0;
  char tmp[sizeof KTUNE_JOURNAL + KT_PATH_LEN];
  int m = snprintf(tmp, sizeof tmp, "%s.tmp", journal);
  if (m < 0 || (size_t)m >= sizeof tmp) return -1;
  FILE *f = fopen(tmp, "w");
  if (!f) return -1;
  int saved = 1;
  for (int i = 0; i < n; i++)
    if (fprintf(f, "%s %ld %ld\n", nodes[i].path, nodes[i].before, nodes[i].want) < 0) saved = 0;
  if (fclose(f)) saved = 0;
  if (!saved || rename(tmp, journal)) { unlink(tmp); return -1; }
  return 0;
}

static int ktune_commit(const char *journal, struct ktune_node *nodes, int n) {
  if (!n) return 0;
  if (ktune_save(journal, nodes, n)) return -1;
  int wrote = 0, keep = 0;
  for (int i = 0; i < n; i++) {
    struct ktune_node *node = &nodes[i];
    if (kt_read(node->path) == node->before && !write_num(node->path, node->want)) {
      long got = kt_read(node->path);
      if (got == node->want) {
        if (strstr(node->path, "/hispeed_load"))
          log("内核调优已写入 %s：写前 %ld -> 回读 %ld", node->path, node->before, got);
        wrote++;
        nodes[keep++] = *node;
        continue;
      }
      /* 写成功后可能立即被厂商临时覆盖；交权时按实际值复核。 */
      nodes[keep++] = *node;
    }
    kt_mark_yielded(node->path);
  }
  /* 只移除未提交的写入。 */
  if (keep != n) ktune_save(journal, nodes, keep);
  return wrote;
}

/* 厂商可能临时覆盖调速器参数，随后自行放回覆盖前的模块值。
   巡检只让位，不删除写前快照；交权时再逐节点核对，避免把回弹值当原值。 */
static int kt_check_ownership_at(const char *journal) {
  FILE *f = fopen(journal, "r");
  if (!f) return errno == ENOENT ? 0 : -1;
  char line[400];
  int owned = 0, bad = 0;
  while (fgets(line, sizeof line, f)) {
    struct ktune_node row;
    int end = 0;
    if (sscanf(line, "%319s %ld %ld%n", row.path, &row.before, &row.want, &end) != 3 ||
        line[end] != '\n' || row.before < 0 || row.want < 0) { bad = 1; break; }
    long cur = kt_read(row.path);
    if (cur >= 0 && cur != row.want) kt_mark_yielded(row.path);
    if (cur == row.want) owned++;
  }
  if (ferror(f)) bad = 1;
  if (fclose(f) || bad) return -1;
  return owned;
}

static int kt_target_style(void) {
  return cfg.strategy || !system_tuning_allowed() ? 0 : cfg.kernel_tune;
}

static void ktune_apply(int style) {
  if (!system_tuning_allowed()) style = 0;
  long now = mono_sec();
  int changed = style != g_ktune_style;
  if (!changed && !g_kt_deferred && (now < g_kt_check_at || (!style && !g_kt_restore_pending))) return;
  g_kt_check_at = now + KT_RETRY_SEC;
  if (!changed && style && !g_kt_restore_pending && !g_kt_deferred && !access(KTUNE_JOURNAL, F_OK)) {
    int active = kt_check_ownership_at(KTUNE_JOURNAL);
    if (active >= 0) g_ktune_written = active;
    return;  /* 全部暂时被覆盖也不能重建账本。 */
  }
  g_ktune_style = style;
  int result = ktune_restore_at(KTUNE_JOURNAL);
  g_kt_deferred = result == KT_DEFERRED;
  if (result) {
    g_ktune_written = 0;
    g_kt_restore_pending = result == -1;
    return;
  }
  g_kt_restore_pending = 0;
  g_ktune_written = 0;
  if (!style) return;

  struct kt_plan plan;
  kt_build_plan(&plan, g_pol, g_npol, CPUFREQ, style, NULL);
  struct ktune_node nodes[MAX_POLICY * KT_COUNT];
  int n = 0;
  for (int i = 0; i < plan.n; i++) {
    const struct kt_node *p = &plan.nodes[i];
    if (kt_yielded(p->path)) continue;
    if (p->base == p->want) {
      if (changed && p->param == KT_HS && p->writable)
        log("内核调优：%s 实测 %ld 已等于目标，未写入、不接管", p->path, p->live);
      continue;
    }
    snprintf(nodes[n].path, sizeof nodes[n].path, "%s", p->path);
    nodes[n].before = p->base;
    nodes[n++].want = p->want;
  }
  int wrote = ktune_commit(KTUNE_JOURNAL, nodes, n);
  if (wrote < 0) log("WARN 内核调优账本无法建立，未写节点");
  else if (wrote) {
    g_ktune_written = wrote;
    log("内核调优：%s，已确认 %d 个节点", style == 1 ? "均衡" : style == 2 ? "省电" : "自定义", wrote);
  }
}

#ifndef SF_TEST
static void kt_info_report(void) {
  load_cfg();
  struct policy pol[MAX_POLICY] = {{0}};
  int n = detect_policies(pol);
  char soc[48];
  read_soc_name(soc, sizeof soc);
  struct kt_plan plan;
  kt_build_plan(&plan, pol, n, CPUFREQ, cfg.kernel_tune, KTUNE_JOURNAL);
  printf("ktinfo=2\nsoc=%s\nstyle=%d\nsupported=%d\n", soc, cfg.kernel_tune, plan.supported > 0);
  for (int i = 0; i < n; i++) {
    const struct kt_row *r = &plan.rows[i];
    printf("policy=%s\t%s", pol[i].name, r->gov[0] ? r->gov : "-");
    for (int k = 0; k < KT_COUNT; k++) {
      int j = r->node[k];
      if (j < 0) { fputs("\t-", stdout); continue; }
      struct kt_node *p = &plan.nodes[j];
      printf("\t%ld,%ld,%ld,%d,%d", p->live, p->base, p->want,
             p->global || p->refs > 1, p->writable && !p->conflict);
    }
    putchar('\n');
  }
  /* 不改旧版 policy 行；独立标记写前证据，未接管时不虚构原值。 */
  for (int i = 0; i < n; i++) {
    int j = plan.rows[i].node[KT_HS];
    if (j < 0) continue;
    const struct kt_node *hs = &plan.nodes[j];
    printf("hispeed_load=%s live=%ld target=%ld source=%s", pol[i].name,
           hs->live, hs->want, kt_base_source(hs));
    if (hs->base != hs->live) printf(" before=%ld", hs->base);
    putchar('\n');
  }
}
#endif
