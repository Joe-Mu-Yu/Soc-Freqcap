/* 首次接管才能建立恢复值。平台请求和监控记录只用于否决采样，
 * 不用它们推算、抬高或覆盖 sysfs 上限，持有期间仍沿用统一账本。 */
#ifdef SF_TEST
#define SNAP_CPU TMP_RUN "/ta-cpu"
#define SNAP_FQM TMP_RUN "/fqm"
#else
#define SNAP_CPU CPUBASE
#define SNAP_FQM "/proc/oplus_freqreq_monitor"
#endif

/* 环形记录按时间而非行号排序；只看写 scaling_max_freq 的独立 max，
 * 不拿 smallest_max、进程名或别的请求当作 sysfs 写前值。 */
static int cpu_fqm_matches(FILE *f, long cluster, long current, long now) {
  char line[512];
  long req = -1, latest = -1, value = 0;
  int conflict = 0, rows = 0;
  if (!fgets(line, sizeof line, f) || strncmp(line, "cnt, ", 5) ||
      !fgets(line, sizeof line, f) || strcmp(line, "req, index, timestamp, cluster, pid, larget_min, smallest_max, min, max, max_cluster, comm, utc, stack\n")) return 0;
  while (fgets(line, sizeof line, f)) {
    if (++rows > 2048 || !strchr(line, '\n')) return 0;
    if (!strstr(line, "store_scaling_max_freq")) continue;
    long id, stamp, domain, limit;
    int end = 0;
    if (sscanf(line, "%ld, %*d, %ld, %ld, %*d, %*d, %*d, %*d, %ld, %*d, %*[^,], %*[^,], %n",
               &id, &stamp, &domain, &limit, &end) != 4 || !end ||
        strstr(line + end, "freq_qos_update_request<-store_scaling_max_freq<-") != line + end) return 0;
    if (domain != cluster) continue;
    if (id < 0 || stamp <= 0 || stamp > now || limit <= 0 || (req >= 0 && id != req)) return 0;
    req = id;
    if (stamp > latest) { latest = stamp; value = limit; conflict = 0; }
    else if (stamp == latest && value != limit) conflict = 1;
  }
  return !ferror(f) && !conflict && latest > 0 && now - latest <= 60000 && value == current;
}

static int cpu_snapshot_busy(const struct policy *p, long current, long now) {
  if (now < g_cpu_reacquire_at || current <= 0 || current > p->hw_max) return 1;
  if (current == p->hw_max) return 0;
  int monitor = !access(SNAP_FQM, F_OK) || errno != ENOENT;
  if (!monitor && !g_msm_ok) return 0;
  char path[256], text[1024];
  unsigned char members[MAX_CORES];
  snprintf(path, sizeof path, "%s/related_cpus", p->dir);
  if (!p->dir[0]) {
    if (p->pol_no < 0 || p->pol_no >= MAX_CORES) return 1;
    memset(members, 0, sizeof members);
    members[p->pol_no] = 1;
  } else if (read_file(path, text, sizeof text) || !cpulist_parse(text, members, MAX_CORES)) return 1;

  if (g_msm_ok) {
    long values[MAX_CORES]; unsigned char seen[MAX_CORES];
    if (msm_read_table(text, values, seen)) return 1;
    for (int c = 0; c < MAX_CORES; c++) if (members[c]) {
      if (!seen[c]) return 1;
      /* 非整档的请求也可能向下取整后恰好遮住当前档。 */
      if (values[c] > 0 && values[c] < p->hw_max) {
        int ok = 0;
        if (values[c] <= current || snap_freq_chk(p, values[c], &ok) <= current || !ok) return 1;
      }
    }
  }
  if (!monitor) return 0;
  long cluster = -1;
  for (int c = 0; c < MAX_CORES; c++) if (members[c]) {
    snprintf(path, sizeof path, SNAP_CPU "/cpu%d/topology/cluster_id", c);
    long id = read_num(path);
    if (id < 0 || (cluster >= 0 && cluster != id)) return 1;
    cluster = id;
  }
  char enabled[32];
  if (cluster < 0 || read_file(SNAP_FQM "/fqm_enable", enabled, sizeof enabled) ||
      strcmp(enabled, "enabled=1") || read_num(SNAP_FQM "/fqm_dump_enable") != 1) return 1;
  FILE *f = fopen(SNAP_FQM "/fqm_dump", "r");
  if (!f) return 1;
  int match = cpu_fqm_matches(f, cluster, current, mono_ms());
  fclose(f);
  return !match;
}
