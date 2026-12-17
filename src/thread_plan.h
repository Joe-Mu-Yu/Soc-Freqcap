#ifndef SF_THREAD_PLAN_H
#define SF_THREAD_PLAN_H

/* 线程只选可运行的集合，不指定某个 CPU，更不改变频率或调度优先级。 */
typedef unsigned long long ta_mask;
#define TA_CPUS 64
#define TA_BIT(i) (1ULL << (i))
enum ta_role { TA_SYSTEM, TA_MAINT, TA_IO, TA_GAME_RENDER, TA_GAME_WORK };
struct ta_plan { ta_mask online, maint, io, game, low, mid, peak; };

/* 只接收内核 cpulist 格式。超界、截断、倒序区间和重复项不能降级成部分掩码。 */
static ta_mask ta_cpulist(const char *s) {
  ta_mask m = 0;
  while (s && *s) {
    char *end;
    if (!isdigit((unsigned char)*s)) return 0;
    unsigned long a = strtoul(s, &end, 10), b = a;
    if (*end == '-') {
      s = end + 1;
      if (!isdigit((unsigned char)*s)) return 0;
      b = strtoul(s, &end, 10);
    }
    if (a > b || b >= TA_CPUS) return 0;
    for (; a <= b; a++) {
      if (m & TA_BIT(a)) return 0;
      m |= TA_BIT(a);
    }
    if (!*end) return m;
    if (*end != ',' || !end[1]) return 0;
    s = end + 1;
  }
  return 0;
}

/* 同一轮只用一种量纲。算力最接近峰值的 5% 留给交互，避免把微小差异当成异构；
 * I/O 可在其余各档间迁移，维护任务优先用低端四分之一算力区间。永不绑单核。 */
static struct ta_plan ta_choose(ta_mask online, const long score[TA_CPUS]) {
  struct ta_plan p = { .online = online };
  long lo = 0, hi = 0;
  for (int i = 0; i < TA_CPUS; i++) if (online & TA_BIT(i)) {
    long v = score[i];
    if (v <= 0 || v > 10000000) return p;
    if (v > hi) hi = v;
    if (!lo || v < lo) lo = v;
  }
  /* 游戏图形提交可跨中、高算力簇迁移，不按核号选最后几核。微小差异不分档。 */
  if (!hi || lo * 100 >= hi * 95) return p;
  for (int i = 0; i < TA_CPUS; i++) if (online & TA_BIT(i)) {
    if ((score[i] - lo) * 5 >= (hi - lo) * 2) p.game |= TA_BIT(i);
    if (score[i] * 100 >= hi * 95) continue;
    p.io |= TA_BIT(i);
    if (score[i] <= lo + (hi - lo) / 4) p.maint |= TA_BIT(i);
  }
  /* 单个超大核与中簇差距过大时，跨度筛选可能只剩一核。按下一档
   * 实际算力补齐整个次高档；只有两档时不把所有小核当作中核。 */
  if (__builtin_popcountll(p.game) == 1) {
    long second = 0;
    for (int i = 0; i < TA_CPUS; i++) if ((online & TA_BIT(i)) && score[i] < hi && score[i] > second)
      second = score[i];
    if (second * 95 > lo * 100)
      for (int i = 0; i < TA_CPUS; i++) if ((online & TA_BIT(i)) && score[i] == second) p.game |= TA_BIT(i);
  }
  /* 手动分组保留真实可选范围，不能继承自动模式「低核不足就拓宽」的回退。 */
  p.low=p.maint;
  p.peak=online & ~p.io;
  p.mid=p.game & p.io;
  if (__builtin_popcountll(p.game) < 2) p.game = 0;
  if (__builtin_popcountll(p.io) < 2) p.io = 0;
  if (__builtin_popcountll(p.maint) < 2) p.maint = p.io;
  return p;
}

static int ta_numbered(const char *name, const char *stem) {
  size_t n = strlen(stem);
  if (strncmp(name, stem, n) || !name[n]) return 0;
  return strspn(name + n, "0123456789") == strlen(name + n);
}
/* Android comm 中常见的 `Job.Worker 2`、`RenderThread 1` 等形式；只接受
 * 一个可选分隔符后紧跟数字，拒绝模糊的任意后缀。 */
static int ta_numbered_sep(const char *name, const char *stem) {
  size_t n = strlen(stem);
  if (strncmp(name, stem, n) || !name[n]) return 0;
  const char *p = name + n;
  if (*p == ' ' || *p == '_' || *p == '-') p++;
  return *p && strspn(p, "0123456789") == strlen(p);
}

/* 正向白名单，精确名优先。包含 Android comm 的 15 字节截断形态；不猜通用池、
 * Binder、主线程、GC 停顿协调、音视频、渲染、动画或未知任务的职责。 */
static enum ta_role ta_role_of(const char *name, int leader, long nice, unsigned policy) {
  if (leader || nice < 0 || (policy != 0 && policy != 3)) return TA_SYSTEM;
  static const char *const maint[] = {
    "Profile Saver", "Jit thread pool", "FinalizerDaemon", "HeapTaskDaemon",
    "ReferenceQueueD", "CleanupReferenc", "FileObserver", "PerfettoHprof"
  };
  static const char *const io[] = {
    "queued-work-loo", "SharedPreferenc", "OkHttp DiskLruC", "DiskLruCache",
    "glide-disk-cach", "Chrome_FileThre", "Chrome_CacheThr", "CookieMonster",
    "RoomDatabase", "AsyncDiskWrite", "SQLiteLog"
  };
  for (size_t i = 0; i < sizeof maint / sizeof *maint; i++)
    if (!strcmp(name, maint[i])) return TA_MAINT;
  for (size_t i = 0; i < sizeof io / sizeof *io; i++)
    if (!strcmp(name, io[i])) return TA_IO;
  if (ta_numbered(name, "arch_disk_io_") || ta_numbered(name, "WM.task-") ||
      ta_numbered(name, "disk-cache-") || ta_numbered(name, "Room-IO-")) return TA_IO;
  return TA_SYSTEM;
}

/* 游戏线程只使用精确名称和 Android comm 的截断名称，不把 Thread-* 等泛池
 * 当成游戏线程。目标核心仍由本机 capacity/freq 拓扑动态计算。 */
static enum ta_role ta_game_role_of(const char *name, int leader, long nice, unsigned policy) {
  if (leader || nice < 0 || (policy != 0 && policy != 3)) return TA_SYSTEM;
  /* 主逻辑即使不是进程首线程也不接管。未知池、音视频、优先线程全部保留。 */
  if (!strcmp(name, "RenderThread") || !strcmp(name, "Render Thread") ||
      !strcmp(name, "UnityGfxDeviceW") || !strcmp(name, "RenderingThread") ||
      !strcmp(name, "UnityGfxRenderS") || !strcmp(name, "RHIThread") || ta_numbered_sep(name, "RenderThread") ||
      ta_numbered_sep(name, "Render Thread")) return TA_GAME_RENDER;
  if (!strcmp(name, "Job.Worker") || !strcmp(name, "Job.worker") || !strcmp(name, "TaskGraphNP") ||
      ta_numbered_sep(name, "Job.Worker") || ta_numbered_sep(name, "Job.worker") ||
      ta_numbered_sep(name, "TaskGraphNP")) return TA_GAME_WORK;
  return TA_SYSTEM;
}

static enum ta_role ta_role_for(const char *name, int leader, long nice, unsigned policy, int game) {
  return game ? ta_game_role_of(name, leader, nice, policy) :
                ta_role_of(name, leader, nice, policy);
}

/* 在真实分组中选角色范围，不凭核号或表格猜中核。备选组不存在时交还系统。 */
static ta_mask ta_zone(struct ta_plan p, enum ta_role role, int mode) {
  if (mode!=0 && mode!=1) return 0;
  ta_mask m=0;
  switch (role) {
    case TA_MAINT: m=mode ? p.io : p.maint; break;
    case TA_IO: m=mode ? p.low : p.io; break;
    case TA_GAME_RENDER: m=mode ? p.peak : p.game; break;
    case TA_GAME_WORK: m=mode ? p.mid : p.io; break;
    default: break;
  }
  return __builtin_popcountll(m)>=2 ? m : 0;
}

/* 系统已经另设亲和性就不二次分配。即使 cpuset 本身较窄也只取交集。 */
static ta_mask ta_target(struct ta_plan p, ta_mask zone, ta_mask allowed, ta_mask before) {
  if (!before || before != (allowed & p.online)) return 0;
  ta_mask m = before & zone;
  return m != before && __builtin_popcountll(m) >= 2 ? m : 0;
}

struct ta_stat {
  char name[32];
  unsigned long long start, ticks;
  long nice;
  unsigned policy;
};

/* /proc/<pid>/task/<tid>/stat：comm 内可以有空格或右括号，不能从行首按空格数列。 */
static int ta_parse_stat(const char *line, int tid, struct ta_stat *out) {
  const char *a = strchr(line, '('), *b = strrchr(line, ')');
  if (!a || !b || b <= a + 1 || (size_t)(b - a - 1) >= sizeof out->name ||
      strtol(line, NULL, 10) != tid || b[1] != ' ' || !b[2] || b[3] != ' ') return 0;
  memcpy(out->name, a + 1, b - a - 1);
  out->name[b - a - 1] = 0;
  const char *s = b + 4;
  unsigned long long user = 0, sys = 0;
  for (int col = 4; col <= 41; col++) {
    if (col == 14 || col == 15 || col == 19 || col == 22 || col == 41) {
      char *end;
      errno = 0;
      if (col == 19) out->nice = strtol(s, &end, 10);
      else {
        if (!isdigit((unsigned char)*s)) return 0;
        unsigned long long v = strtoull(s, &end, 10);
        if (col == 14) user = v;
        if (col == 15) sys = v;
        if (col == 22) out->start = v;
        if (col == 41) {
          if (v > 0xffffffffU) return 0;
          out->policy = (unsigned)v;
        }
      }
      if (errno || s == end || (*end != ' ' && *end)) return 0;
    }
    if (col == 41) break;
    s = strchr(s, ' ');
    if (!s || !*++s) return 0;
  }
  out->ticks = user + sys;
  return out->start && out->ticks >= user;
}

/* 负载限制用同比例整数比较，避免低 HZ 下先取整丢掉短时突发。
 * 图形线程的进入下限只认真实执行时间，等待 CPU 不能算作执行。 */
static int ta_load_ok(enum ta_role role, int owned, uint64_t run, uint64_t wait, uint64_t span) {
  if (!span || run > span || wait > span - run) return 0;
  unsigned high;
  switch (role) {
    case TA_MAINT: high=owned ? 9 : 4; break;
    case TA_IO: high=owned ? 15 : 7; break;
    case TA_GAME_WORK: high=owned ? 8 : 3; break;
    case TA_GAME_RENDER:
      if (run*100 < span*(owned ? 4 : 8)) return 0;
      high=owned ? 80 : 65; break;
    default: return 0;
  }
  return (run + wait)*100 <= span*high;
}

/* 内核不给 schedstat 时仍按同一线程的 utime+stime 差分，不以整簇空闲代替。 */
static int ta_light(enum ta_role role, int owned, unsigned long long old_ticks,
                    unsigned long long ticks, long dt_ms, long hz) {
  if (dt_ms < 800 || dt_ms > 15000 || hz <= 0 || hz > 100000 || ticks < old_ticks) return 0;
  uint64_t used = ticks-old_ticks, span = (uint64_t)dt_ms*hz;
  return used <= span/1000 && ta_load_ok(role,owned,used*1000,0,span);
}

struct ta_runtime { uint64_t run, wait; int valid; };
/* /proc/.../schedstat 为执行纳秒、可运行等待纳秒、调度次数。禁用统计时
 * 可能全为 0；严格三列，不把截断、负数或溢出当成空闲。 */
static struct ta_runtime ta_parse_runtime(const char *s) {
  uint64_t col[3];
  for (int i=0;i<3;i++) {
    s+=strspn(s," \t");
    char *end;
    if (!isdigit((unsigned char)*s)) return (struct ta_runtime){0};
    errno=0; col[i]=strtoull(s,&end,10);
    if (errno || (*end && *end!=' ' && *end!='\t')) return (struct ta_runtime){0};
    s=end;
  }
  if (s[strspn(s," \t")] || !col[0] || !col[2]) return (struct ta_runtime){0};
  return (struct ta_runtime){col[0],col[1],1};
}
static int ta_runtime_ok(enum ta_role role,int owned,struct ta_runtime old,struct ta_runtime cur,
                         unsigned long long ticks0,unsigned long long ticks1,long dt,long hz) {
  if (dt<800 || dt>15000 || ticks1<ticks0) return 0;
  if (!old.valid || !cur.valid) return ta_light(role,owned,ticks0,ticks1,dt,hz);
  if (cur.run<old.run || cur.wait<old.wait) return 0;
  if (cur.run==old.run && ticks1!=ticks0) return ta_light(role,owned,ticks0,ticks1,dt,hz);
  return ta_load_ok(role,owned,cur.run-old.run,cur.wait-old.wait,(uint64_t)dt*1000000);
}
#endif
