#ifndef SF_THREAD_OWNER_H
#define SF_THREAD_OWNER_H
#include <sched.h>
#include "thread_plan.h"

/* 同一启动周期、同一守护锁，写前记账。临时目录在内存中，不把应用活动写入闪存。 */
#define TA_JOURNAL TMP_RUN "/threads.saved"
#define TA_MAX 16
#ifdef SF_TEST
#define TA_PROC TMP_RUN "/ta-proc"
#define TA_CPU TMP_RUN "/ta-cpu"
#define TA_SET TMP_RUN "/ta-set"
#define TA_UNIFIED TMP_RUN "/ta-unified"
#else
#define TA_PROC "/proc"
#define TA_CPU CPUBASE
#define TA_SET "/dev/cpuset"
#define TA_UNIFIED "/sys/fs/cgroup"
#endif

struct ta_owner {
  int pid, tid;
  unsigned uid;
  unsigned long long process_start, task_start;
  ta_mask before, applied;
};
static struct ta_owner ta_owned[TA_MAX];
static int ta_count, ta_bad;
static char ta_boot[48];

static int ta_app_uid(unsigned uid) {
  return uid % 100000 >= 10000 && uid % 100000 <= 19999;
}

static int ta_record_valid(const struct ta_owner *r) {
  return r->pid > 1 && r->tid > 1 && r->tid != r->pid && ta_app_uid(r->uid) &&
         r->process_start && r->task_start >= r->process_start &&
         __builtin_popcountll(r->applied) >= 2 && r->applied != r->before &&
         !(r->applied & ~r->before);
}

static int ta_boot_id(void) {
  if (ta_boot[0]) return 1;
  char id[48];
  if (read_file("/proc/sys/kernel/random/boot_id", id, sizeof id) || strlen(id) != 36 ||
      strspn(id, "0123456789abcdefABCDEF-") != 36) return 0;
  snprintf(ta_boot, sizeof ta_boot, "%s", id);
  return 1;
}

static int ta_save(void) {
  if (!ta_count) return !unlink(TA_JOURNAL) || errno == ENOENT;
  if (!ta_boot_id()) return 0;
  int fd = open(TA_JOURNAL ".new", O_CREAT | O_TRUNC | O_WRONLY | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (fd < 0) return 0;
  FILE *f = fdopen(fd, "w");
  if (!f) { close(fd); return 0; }
  int ok = fprintf(f, "v1 %s %d\n", ta_boot, ta_count) > 0;
  for (int i = 0; ok && i < ta_count; i++) {
    const struct ta_owner *r = &ta_owned[i];
    ok = fprintf(f, "%d %d %u %llu %llu %llx %llx\n", r->pid, r->tid, r->uid,
                 r->process_start, r->task_start, r->before, r->applied) > 0;
  }
  if (fclose(f) || !ok || rename(TA_JOURNAL ".new", TA_JOURNAL)) {
    unlink(TA_JOURNAL ".new");
    return 0;
  }
  return 1;
}

/* 读完整本再认领，绝不执行半条记录，损坏时停用线程功能但不阻塞频率交权。 */
static int ta_load(void) {
  int fd = open(TA_JOURNAL, O_RDONLY | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return errno == ENOENT;
  struct stat st;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_uid != geteuid() || (st.st_mode & 022) ||
      st.st_size <= 0 || st.st_size > 4096 || !ta_boot_id()) { close(fd); return 0; }
  FILE *f = fdopen(fd, "r");
  if (!f) { close(fd); return 0; }
  struct ta_owner rows[TA_MAX] = {0};
  char id[48], extra;
  int n = 0;
  int ok = fscanf(f, "v1 %47s %d", id, &n) == 2 && n > 0 && n <= TA_MAX;
  for (int i = 0; ok && i < n; i++) {
    struct ta_owner *r = &rows[i];
    ok = fscanf(f, "%d %d %u %llu %llu %llx %llx", &r->pid, &r->tid, &r->uid,
                &r->process_start, &r->task_start, &r->before, &r->applied) == 7 && ta_record_valid(r);
    for (int j = 0; j < i; j++) if (rows[j].tid == r->tid) ok = 0;
  }
  ok = ok && fscanf(f, " %c", &extra) == EOF && !ferror(f);
  fclose(f);
  if (!ok) return 0;
  if (strcmp(id, ta_boot)) return !unlink(TA_JOURNAL);
  memcpy(ta_owned, rows, sizeof rows);
  ta_count = n;
  return 1;
}

static int ta_find(int tid) {
  for (int i = 0; i < ta_count; i++) if (ta_owned[i].tid == tid) return i;
  return -1;
}

static void ta_drop(int i) {
  ta_owned[i] = ta_owned[--ta_count];
  if (!ta_save()) ta_bad = 1;
}

static ta_mask ta_read_mask(const char *path) {
  char text[512];
  if (read_file(path, text, sizeof text) || strlen(text) >= sizeof text - 1) return 0;
  return ta_cpulist(text);
}

/* 内核可能支持的核数多于可见核。先取完整集合，不能只读低 64 位去覆盖高位。 */
static ta_mask ta_kernel_get(int tid) {
  cpu_set_t set;
  CPU_ZERO(&set);
  if (sched_getaffinity(tid, sizeof set, &set)) return 0;
  ta_mask m = 0;
  for (int i = 0; i < CPU_SETSIZE; i++) if (CPU_ISSET(i, &set)) {
    if (i >= TA_CPUS) return 0;
    m |= TA_BIT(i);
  }
  return m;
}

static int ta_kernel_set(int tid, ta_mask m) {
  cpu_set_t set;
  CPU_ZERO(&set);
  for (int i = 0; i < TA_CPUS; i++) if (m & TA_BIT(i)) CPU_SET(i, &set);
  return m && !sched_setaffinity(tid, sizeof set, &set);
}

#ifdef SF_TEST
/* 常规隔离测试只使用虚拟掩码，真实系统调用的测试只准操作测试进程自己。 */
static ta_mask (*ta_get)(int);
static int (*ta_set)(int, ta_mask);
#else
#define ta_get ta_kernel_get
#define ta_set ta_kernel_set
#endif

/* 返回 1 表示可核验，0 表示线程已消失/身份已变，-1 表示暂时无法读取。 */
static int ta_stat_read(int pid, int tid, struct ta_stat *s) {
  char path[128], text[1024];
  snprintf(path, sizeof path, TA_PROC "/%d/task/%d/stat", pid, tid);
  errno = 0;
  if (read_file(path, text, sizeof text)) return (errno == ESRCH || errno == ENOENT) ? 0 : -1;
  return ta_parse_stat(text, tid, s) ? 1 : -1;
}

static struct ta_runtime ta_runtime_read(int pid,int tid) {
  char path[160], text[128];
  snprintf(path,sizeof path,TA_PROC "/%d/task/%d/schedstat",pid,tid);
  if (read_file(path,text,sizeof text) || strlen(text)>=sizeof text-1) return (struct ta_runtime){0};
  return ta_parse_runtime(text);
}

static int ta_task_uid(int pid, int tid, unsigned *uid) {
  char path[128], text[2048];
  snprintf(path, sizeof path, TA_PROC "/%d/task/%d/status", pid, tid);
  if (read_file(path, text, sizeof text)) return -1;
  const char *g = strstr(text, "\nTgid:"), *u = strstr(text, "\nUid:");
  int tgid;
  unsigned real, eff, saved, fs;
  if (!g || !u || sscanf(g, " Tgid: %d", &tgid) != 1 ||
      sscanf(u, " Uid: %u %u %u %u", &real, &eff, &saved, &fs) != 4) return -1;
  *uid = real;
  return tgid == pid && real == eff && real == saved && real == fs && ta_app_uid(real);
}

static int ta_identity(const struct ta_owner *r, struct ta_stat *s) {
  struct ta_stat main_stat;
  int rc = ta_stat_read(r->pid, r->pid, &main_stat);
  if (rc != 1) return rc;
  if (main_stat.start != r->process_start) return 0;
  rc = ta_stat_read(r->pid, r->tid, s);
  if (rc != 1) return rc;
  if (s->start != r->task_start) return 0;
  unsigned uid;
  rc = ta_task_uid(r->pid, r->tid, &uid);
  if (rc != 1) return rc;
  return uid == r->uid;
}

/* 仅查询系统现有分组，绝不新建或迁移 cpuset。恢复时也允许线程已经移到后台。 */
static ta_mask ta_allowed(int pid, int tid, int foreground) {
  char path[320], group[160];
  snprintf(path, sizeof path, TA_PROC "/%d/task/%d/cpuset", pid, tid);
  int unified = 0;
  if (read_file(path, group, sizeof group)) {
    /* 未导出 cpuset 文件时，只接受明确的统一层级或 cpuset 控制器。 */
    char text[1024], *save = NULL;
    snprintf(path, sizeof path, TA_PROC "/%d/task/%d/cgroup", pid, tid);
    if (read_file(path, text, sizeof text) || strlen(text) >= sizeof text - 1) return 0;
    group[0] = 0;
    for (char *line = strtok_r(text, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
      char *controllers = strchr(line, ':');
      if (!controllers) continue;
      char *dir = strchr(++controllers, ':');
      if (!dir || strlen(dir + 1) >= sizeof group) continue;
      *dir++ = 0;
      /* v1 的 cpuset 可以与其他控制器合并挂载，只按完整控制器名匹配。 */
      const char *token=controllers;
      while (*token) {
        size_t len=strcspn(token,",");
        if (len==6 && !memcmp(token,"cpuset",6)) break;
        token+=len;
        if (*token) token++;
      }
      if (*token) {
        snprintf(group, sizeof group, "%s", dir); unified = 0; break;
      }
      if (!*controllers && !strncmp(line, "0:", 2)) {
        snprintf(group, sizeof group, "%s", dir); unified = 1;
      }
    }
  }
  if (strlen(group) >= sizeof group - 1 || group[0] != '/' || strstr(group, "..")) return 0;
  int subgroup=strchr(group+1,'/')!=NULL;
  if (foreground && strcmp(group,"/top-app") && strcmp(group,"/foreground") &&
      strncmp(group,"/top-app/",9) && strncmp(group,"/foreground/",12)) return 0;
  if (subgroup) {
    /* 包括撤回时也只读子组实际生效范围，不用父组或名义范围代替。 */
    if (strstr(group,"//") || group[strlen(group)-1]=='/' || strstr(group,"/./") ||
        !strcmp(group+strlen(group)-2,"/.")) return 0;
  }
  if (unified || (access(TA_SET "/top-app/cgroup.procs", F_OK) && errno == ENOENT &&
                  !access(TA_UNIFIED "/top-app/cpuset.cpus.effective", R_OK))) {
    snprintf(path, sizeof path, TA_UNIFIED "%s/cpuset.cpus.effective", group);
    return ta_read_mask(path);
  }
  const char *nodes[] = { "effective_cpus", "cpuset.cpus.effective", "cpus", "cpuset.cpus" };
  for (unsigned i = 0; i < sizeof nodes / sizeof *nodes; i++) {
    if (subgroup && i>=2) return 0; /* 不能用名义范围替代继承后的有效范围。 */
    snprintf(path, sizeof path, TA_SET "%s/%s", group, nodes[i]);
    errno = 0;
    ta_mask m = ta_read_mask(path);
    if (m || errno != ENOENT) return m;
  }
  return 0;
}

/* 当前值不再相同即让位，包括系统主动把它放回全核的情形。恢复前再次核验，
 * 改名不影响撤回，但新生或继承同一掩码的线程没有凭据，绝不扩核。 */
static int ta_restore(int i) {
  struct ta_owner r = ta_owned[i];
  struct ta_stat s;
  int same = ta_identity(&r, &s);
  if (same < 0) return 0;
  if (!same) { ta_drop(i); return 1; }
  ta_mask cur = ta_get(r.tid);
  if (!cur) return 0;
  ta_mask online = ta_read_mask(TA_CPU "/online");
  /* sched_getaffinity 只返回在线部分。离线遮挡时保留凭据而不扩核，等精确回读。 */
  if (!online || (cur != r.applied && cur == (r.applied & online))) return 0;
  if (cur != r.applied) { ta_drop(i); return 1; }
  ta_mask allowed = ta_allowed(r.pid, r.tid, 0) & online;
  ta_mask restore = r.before & allowed;
  if (!restore || (cur & ~restore)) return 0;
  /* 热插拔使原来可用的核暂时离线时不能把裁剪后的值当成完整恢复。
   * 此时只保留凭据，下一轮需从身份、现值重新核验，绝不向离线核写入。 */
  if (r.before & ~online) return 0;
  if (restore == cur) { ta_drop(i); return 1; }
  same = ta_identity(&r, &s);
  if (same < 0) return 0;
  if (!same) { ta_drop(i); return 1; }
  /* 身份核验期间可能发生热插拔或切组；不能沿用上一份范围扩核。 */
  if (ta_read_mask(TA_CPU "/online")!=online || (ta_allowed(r.pid,r.tid,0)&online)!=allowed) return 0;
  cur = ta_get(r.tid);
  if (!cur) return 0;
  if (cur == r.applied && (!ta_set(r.tid, restore) || ta_get(r.tid) != restore)) return 0;
  ta_drop(i);
  return 1;
}
#endif
