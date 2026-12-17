/* 启动期账本：记录写前值、原值、请求值和有界的回读确认期。
 * 已确认的记录只认最后一次写入值，不能把旧频点当作模块所有。 */
#define CAPS_JOURNAL TMP_RUN "/caps.saved"
#define CAP_TRACK_MAX (4 * MAX_POLICY + 5)
#define CAP_SETTLE_MS 3000
enum cap_result { CAP_REJECTED = -2, CAP_ERROR = -1, CAP_READY = 0, CAP_SETTLING = 1 };
struct cap_record {
  char path[320];
  long before, previous, wanted;
  int cpu, preparing; /* 写前意图不是已提交的 CPU 请求。 */
  long settle_until;
  unsigned long long dev, ino;  /* 启动期内识别同路径下重建的驱动节点 */
};
static struct cap_record g_cap_records[CAP_TRACK_MAX];
static int g_cap_records_n, g_cap_records_bad;

static int cap_record_parse(const char *line, struct cap_record *r) {
  int end = 0;
  r->preparing = 0;
  r->settle_until = 0;
  r->dev = r->ino = 0;
  if (sscanf(line, "%319s %ld %ld %ld %d%n", r->path, &r->before, &r->previous,
             &r->wanted, &r->cpu, &end) != 5) return 0;
  if (line[end] == ' ') {
    int extra = 0;
    if (sscanf(line + end, " %ld%n", &r->settle_until, &extra) != 1) return 0;
    end += extra;
    if (line[end] == ' ') {
      if (sscanf(line + end, " %llu %llu%n", &r->dev, &r->ino, &extra) != 2 || (!r->ino && r->dev)) return 0;
      end += extra;
      if (!strcmp(line+end," P\n")) {
        if (r->cpu!=1 || !r->ino || !r->settle_until) return 0;
        r->preparing=1;
        end+=2;
      }
    }
  }
  return line[end] == '\n' && !line[end + 1] &&
         r->before >= 0 && r->previous >= 0 && r->wanted >= 0 &&
         r->settle_until >= 0 && (r->cpu == 0 || r->cpu == 1) &&
         (!r->cpu || (r->before && r->previous && r->wanted));
}

static int cap_records_save(const struct cap_record *rows, int n) {
  if (!n) return unlink(CAPS_JOURNAL) && errno != ENOENT ? -1 : 0;
  FILE *f = fopen(CAPS_JOURNAL ".tmp", "w");
  if (!f) return -1;
  int failed = 0;
  for (int i = 0; i < n; i++)
    if (fprintf(f, "%s %ld %ld %ld %d %ld %llu %llu%s\n", rows[i].path, rows[i].before,
                rows[i].previous, rows[i].wanted, rows[i].cpu, rows[i].settle_until,
                rows[i].dev, rows[i].ino, rows[i].preparing ? " P" : "") < 0) failed = 1;
  if (fclose(f)) failed = 1;
  if (failed || rename(CAPS_JOURNAL ".tmp", CAPS_JOURNAL)) {
    unlink(CAPS_JOURNAL ".tmp");
    return -1;
  }
  return 0;
}

static int cap_record_set(const char *path, const struct cap_record *r) {
  if (g_cap_records_bad) return -1;
  struct cap_record rows[CAP_TRACK_MAX];
  int n = g_cap_records_n, idx = 0;
  memcpy(rows, g_cap_records, n * sizeof *rows);
  while (idx < n && strcmp(rows[idx].path, path)) idx++;
  if (r) {
    if (idx == n && n == CAP_TRACK_MAX) return -1;
    rows[idx] = *r;
    if (idx == n) n++;
  } else {
    if (idx == n) return 0;
    rows[idx] = rows[--n];
  }
  if (cap_records_save(rows, n)) return -1;
  memcpy(g_cap_records, rows, n * sizeof *rows);
  g_cap_records_n = n;
  return 0;
}

static int cpu_floor_allows(const char *path, long want) {
  const char *last = strrchr(path, '/');
  char p[320];
  if (!last || (size_t)(last - path) >= sizeof p - sizeof "/scaling_min_freq") return 0;
  snprintf(p, sizeof p, "%.*s/scaling_min_freq", (int)(last - path), path);
  long min = read_num(p);
  if (min > 0 && min < want) return 1;
  static long last_log = -300;
  long now = mono_sec();
  if (now - last_log >= 300) {
    last_log = now;
    log("CPU_FLOOR：下限 %ld 不允许目标 %ld，保留平台值 (%s)", min, want, path);
  }
  return 0;
}

static const struct cap_record *cap_record_find(const char *path) {
  for (int i = 0; i < g_cap_records_n; i++)
    if (!strcmp(path, g_cap_records[i].path)) return &g_cap_records[i];
  return NULL;
}

static int cap_in_window(long deadline) {
  long now = mono_ms();
  return deadline > now && deadline - now <= CAP_SETTLE_MS;
}

/* 旧账本没有身份字段，继续按原规则比值；缺读或离线不算换设备。 */
static int cap_identity(const struct cap_record *r) {
  struct stat st;
  if (!r->ino) return 1;
  if (stat(r->path, &st)) return -1;
  return r->ino == st.st_ino && r->dev == st.st_dev;
}

#ifdef SF_TEST
/* 隔离夹具模拟写入被拒的同时，另一写手刚好提交了相同值。 */
static int (*cap_test_write)(const char *, long);
#endif
/* 先打开写描述符再核对节点和值。换设备时绝不把旧授权带到新节点。 */
static int cap_write_checked(const struct cap_record *r, long current, long want) {
  int fd = open(r->path, O_WRONLY | O_CLOEXEC);
  if (fd < 0) return CAP_REJECTED;
  struct stat st;
  if (fstat(fd, &st) || (r->ino && (r->ino != st.st_ino || r->dev != st.st_dev)) ||
      cap_identity(r) != 1 || read_num(r->path) != current ||
      (r->cpu && !cpu_floor_allows(r->path, want))) {
    close(fd); return CAP_ERROR;
  }
#ifdef SF_TEST
  if (cap_test_write) { close(fd); return cap_test_write(r->path, want); }
  if (!strncmp(r->path, TMP_RUN "/", sizeof(TMP_RUN "/") - 1) && ftruncate(fd, 0)) {
    close(fd); return CAP_ERROR;
  }
#endif
  char text[32];
  int n = snprintf(text, sizeof text, "%ld\n", want);
  ssize_t count = write(fd, text, n);
  close(fd);
  return count == n ? CAP_READY : CAP_REJECTED;
}

/* scaling_max_freq 读到的是多个 QoS 请求的最小值。更低的回读只说明当前
 * 不能写，不代表模块请求消失；高于目标才可证明原限频已失效。 */
static int cap_cpu_masked(const struct cap_record *r, long cur) {
  return r->cpu && cur > 0 && cur < r->wanted && r->wanted < r->before;
}

/* 外部低帽只留证观察，不阻塞游戏退出；离线、未确认和写失败仍要重试。 */
static int cap_only_masked(void) {
  if (!g_cap_records_n || g_cap_records_bad) return 0;
  for (int i = 0; i < g_cap_records_n; i++) {
    const struct cap_record *r = &g_cap_records[i];
    if (!r->cpu || !cap_cpu_masked(r, read_num(r->path))) return 0;
  }
  return 1;
}
static int cap_request_unresolved(const struct cap_record *r, long cur) {
  return r->settle_until && cur == r->previous && cur != r->wanted &&
         (r->cpu || cap_in_window(r->settle_until));
}

/* A missing read never proves that a submitted write was lost. */
static int cap_observe_record(const char *path, long got) {
  const struct cap_record *r = cap_record_find(path);
  if (g_cap_records_bad) return CAP_ERROR;
  if (!r) return CAP_READY;
  if (got < 0) return CAP_SETTLING;
  int same = cap_identity(r);
  if (same < 0) return CAP_SETTLING;
  if (!same) {
    log("频率节点已重建，撤销旧归属，不写新节点：%s", path);
    return cap_record_set(path, NULL) ? CAP_ERROR : CAP_READY;
  }
  if (got == r->wanted && !r->settle_until) return CAP_READY;
  if (cap_cpu_masked(r, got)) return CAP_SETTLING;
  if (cap_request_unresolved(r, got)) return CAP_SETTLING;
  struct cap_record next = *r;
  const struct cap_record *keep = NULL;
  if (got != r->before && (got == r->wanted || (r->settle_until && got == r->previous))) {
    next.previous = next.wanted = got;
    next.settle_until = 0;
    keep = &next;
  }
  return cap_record_set(path, keep) ? CAP_ERROR : CAP_READY;
}

/* 可选 expected 是控制器建立基线时的节点；防止同路径重新挂载后误写新域。 */
static int cap_apply_checked(const char *path, long before, long current, long want, int cpu,
                             const struct stat *expected) {
  if (strlen(path) >= sizeof g_cap_records[0].path || strpbrk(path, " \r\n\t")) return CAP_ERROR;
  if (read_num(path) != current || (cpu && !cpu_floor_allows(path, want))) return CAP_ERROR;
  int had_record = cap_record_find(path) != NULL;
  int observed = cap_observe_record(path, current);
  if (observed != CAP_READY) return observed;
  const struct cap_record *r = cap_record_find(path);
  /* 上层采样后节点可能重建。二次核对已撤账时，旧 before 和放宽授权一并失效。 */
  if (!r && (had_record || before != current)) return CAP_ERROR;
  struct cap_record prior;
  if (r) { prior = *r; before = r->before; }
  struct stat st;
  if (stat(path, &st) || !st.st_ino || (r && r->ino && (st.st_dev != r->dev || st.st_ino != r->ino))) return CAP_ERROR;
  if (expected && (expected->st_dev != st.st_dev || expected->st_ino != st.st_ino)) return CAP_ERROR;
  struct cap_record next = {.before = before, .previous = current, .wanted = want, .cpu = cpu, .preparing = cpu,
                            .settle_until = mono_ms() + CAP_SETTLE_MS, .dev = st.st_dev, .ino = st.st_ino};
  snprintf(next.path, sizeof next.path, "%s", path);
  if (cap_record_set(path, &next)) { log("WARN 封顶账本写入失败：%s", path); return CAP_ERROR; }
  int rc = cap_write_checked(&next, current, want);
  if (rc != CAP_READY) {
    /* 未完整提交就不能认领回读，即使厂商刚好写了相同目标。已有归属原样保留。 */
    if (cap_record_set(path, r ? &prior : NULL)) { g_cap_records_bad = 1; return CAP_ERROR; }
    return rc;
  }
  /* 完整 write 才能把意图升级为请求。常见的同步回读直接合并到确认记录，
   * 只有异步回读才需要单独持久化提交状态。 */
  if (cpu) {
    for (int i=0;i<g_cap_records_n;i++)
      if (!strcmp(g_cap_records[i].path,path)) g_cap_records[i].preparing=0;
  }
  long got = read_num(path);
  /* 异步 QoS 回执只短暂补读，绝不补写；不同的有效上限立即让位。 */
  if (cpu) for (int i = 0; i < 2 && (got < 0 || got == current); i++) {
    usleep(1000);
    got = read_num(path);
  }
  observed = cap_observe_record(path, got);
  if (cpu && observed!=CAP_READY && cap_records_save(g_cap_records,g_cap_records_n)) return CAP_ERROR;
  return observed == CAP_READY && got != want ? CAP_ERROR : observed;
}

static int cap_apply_tracked(const char *path, long before, long current, long want, int cpu) {
  return cap_apply_checked(path, before, current, want, cpu, NULL);
}

static int cap_record_is_floor(const struct cap_record *r) {
  const char *leaf = strrchr(r->path, '/');
  return leaf && !strcmp(leaf, "/scaling_min_freq");
}

static int cap_record_is_walt(const struct cap_record *r) {
  const char *leaf = strrchr(r->path, '/');
  return leaf && (!strcmp(leaf, "/rtg_boost_freq") || !strcmp(leaf, "/hispeed_cond_freq"));
}

static int cap_restore_stage(const struct cap_record *r) {
  return cap_record_is_walt(r) ? 0 : cap_record_is_floor(r) ? 2 : 1;
}

static int cap_restore_one(const struct cap_record *r) {
  if (r->preparing) return -1;
  long cur = read_num(r->path);
  if (cur < 0) return -1;
  int same = cap_identity(r);
  if (same <= 0) return same;
  if (cap_cpu_masked(r, cur)) return -1;
  /* In particular, a first pending write may still read the original value. */
  if (cap_request_unresolved(r, cur)) return -1;
  /* CPU 只认已提交的目标，旧频点和高水位不能作为交权凭据。 */
  if (cur == r->before || (cur != r->wanted && (r->cpu || cur != r->previous))) return 0;
  if (cap_record_is_floor(r)) {
    char max_path[320];
    snprintf(max_path, sizeof max_path, "%.*s/scaling_max_freq", (int)(strrchr(r->path, '/') - r->path), r->path);
    long max = read_num(max_path);
    if (max <= 0 || r->before > max) return -1;
  }
  if (cap_write_checked(r, cur, r->before) != CAP_READY) return -1;
  long got = read_num(r->path);
  /* 对齐上游的 35ms 回读窗口：cpufreq 工作线程尚未执行时只读，不重复写。 */
  if (r->cpu) {
    for (int i = 0; i < 7 && got == cur; i++) {
      usleep(5000);
      got = read_num(r->path);
    }
    if (cap_cpu_masked(r, got)) return -1;
    if (got > 0 && got != cur && got != r->before) {
      log("CPU 交还后系统另设上限 %ld，保留平台值 (%s)", got, r->path);
      return 0;
    }
  }
  return got == r->before ? 0 : -1;
}

static void cap_restore_saved(void) {
  FILE *f = fopen(CAPS_JOURNAL, "r");
  if (!f) return;
  char line[544];
  struct cap_record rows[CAP_TRACK_MAX];
  int n = 0;
  while (fgets(line, sizeof line, f)) {
    if (n == CAP_TRACK_MAX || !cap_record_parse(line, &rows[n])) { g_cap_records_bad = 1; break; }
    /* 写前崩溃或拒写后撤账失败：只可能延续此前已确认的旧请求。
     * 首写没有旧归属；即使当前读数等于新目标也不写回原值。 */
    if (rows[n].preparing) {
      if (rows[n].previous==rows[n].before) continue;
      rows[n].wanted=rows[n].previous;
      rows[n].settle_until=0;
      rows[n].preparing=0;
    }
    n++;
  }
  if (ferror(f)) g_cap_records_bad = 1;
  fclose(f);
  if (g_cap_records_bad) { log("WARN 封顶账本格式不完整，保留且不写频率帽"); return; }
  int keep = 0;
  /* Remove dependent WALT settings before CPU/GPU ceilings, then restore floors. */
  for (int stage = 0; stage <= 2; stage++)
    for (int i = 0; i < n; i++) if (cap_restore_stage(&rows[i]) == stage && cap_restore_one(&rows[i])) {
      /* Keep the array intact through both passes. */
      rows[i].cpu |= 2;
    }
  for (int i = 0; i < n; i++) if (rows[i].cpu & 2) { rows[i].cpu &= 1; rows[keep++] = rows[i]; }
  if (cap_records_save(rows, keep)) { g_cap_records_bad = 1; log("WARN 无法更新封顶账本"); return; }
  memcpy(g_cap_records, rows, keep * sizeof *rows);
  g_cap_records_n = keep;
  if (keep) log("频率帽暂未恢复 %d 项，保留账本%s", keep, cap_only_masked() ? "（外部低帽遮挡）" : "");
}

static int cap_restore_pending(const char *path) {
  for (int i = 0; i < g_cap_records_n; i++) {
    struct cap_record r = g_cap_records[i];
    if (strcmp(path, r.path)) continue;
    if (cap_restore_one(&r) || cap_record_set(path, NULL)) return 1;
    break;
  }
  return 0;
}

static void cap_release_walt(void) {
  for (int i = 0; i < g_cap_records_n;) {
    char path[sizeof g_cap_records[0].path];
    snprintf(path, sizeof path, "%s", g_cap_records[i].path);
    if (!cap_record_is_walt(&g_cap_records[i]) || cap_restore_pending(path)) i++;
  }
}

/* Min nodes use the same compare-before-restore record, but no min-vs-max guard
 * on application. Release caps first, then restore the recorded min. */
static int floor_apply_tracked(const char *path, long cur, long want) {
  if (cur <= 0 || want <= 0 || cur == want) return -1;
  return cap_apply_tracked(path, cur, cur, want, 0) == CAP_READY ? 0 : -1;
}

static void cap_release_remaining(int floors) {
  for (int i = 0; i < g_cap_records_n;) {
    char path[sizeof g_cap_records[0].path];
    snprintf(path, sizeof path, "%s", g_cap_records[i].path);
    if (cap_record_is_walt(&g_cap_records[i]) || cap_record_is_floor(&g_cap_records[i]) != floors ||
        cap_restore_pending(path)) i++;
  }
}
