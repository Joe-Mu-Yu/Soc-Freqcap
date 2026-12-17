/* 熄屏期间共用一个事件源。只读系统屏幕/供电/空闲事件，不轮询前台或读取应用日志。 */
#ifndef SF_SCREEN_EVENTS_H
#define SF_SCREEN_EVENTS_H
#include <sys/timerfd.h>
#include <sys/wait.h>

#define DS_EVENT_FIFO RUN_DIR "/ds_event.fifo"
enum { OFF_LIT = 1, OFF_CHECK = 2, OFF_DARK = 4 };
static struct {
  int fd, panel, expiry, verified, lit;
  pid_t child;
  long start_ms, reject_through;
  uint64_t rejected_file;
  size_t used;
  char line[384];
} off_event = {.fd=-1, .panel=-1, .expiry=-1};

static long off_wall_ms(void) {
  struct timespec ts;
  return clock_gettime(CLOCK_REALTIME, &ts) ? 0 : ts.tv_sec*1000L + ts.tv_nsec/1000000;
}

/* -v epoch：时间、PID、TID、等级、事件名、值。历史记录只用于确认此 ROM 确实
 * 报告了本轮灭屏。解锁事件 2 和息屏显示不能冒充亮屏；时间跳变只能要求复核。 */
static int off_event_parse(const char *line, long start, long now) {
  long sec, ms;
  int pid, tid, end=0;
  char level, name[32];
  if (sscanf(line, "%ld.%3ld %d %d %c %31[^:]: %n", &sec, &ms, &pid, &tid, &level, name, &end) != 6 ||
      !end || pid <= 0 || tid <= 0 || sec <= 0 || sec > 10000000000L || start <= 0) return 0;
  long at = sec*1000L + ms;
  const char *v = line + end;
  int state = -1;
  if (!strcmp(name,"screen_toggled")) {
    if (!strcmp(v,"1")) state=1;
    else if (!strcmp(v,"0")) state=0;
  } else if (!strcmp(name,"power_screen_state")) {
    if (!strncmp(v,"[1,",3)) state=1;
    else if (!strncmp(v,"[0,",3)) state=0;
  } else if (!strcmp(name,"device_idle") || !strcmp(name,"battery_status")) {
    return at >= start && v[0]=='[' ? OFF_CHECK : 0;
  }
  if (state < 0 || at < start-20000) return 0;
  if (at > now+1000 || now < start) return OFF_CHECK;
  if (!state) return OFF_DARK;
  return at >= start && now-at <= 5000 ? OFF_LIT : 0;
}

/* 管道只传一个提示字符，不把事件当成降频许可。开读写两端避免对方退出时 SIGPIPE。 */
static void off_notify(int lit) {
#ifdef SF_TEST
  (void)lit; /* 隔离台架不能通知真实深睡进程。 */
#else
  int fd = open(DS_EVENT_FIFO, O_RDWR | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return;
  struct stat s;
  if (!fstat(fd, &s) && S_ISFIFO(s.st_mode)) (void)write(fd, lit ? "1\n" : "?\n", 2);
  close(fd);
#endif
}

static void off_events_close(void) {
  if (off_event.fd >= 0) close(off_event.fd);
  if (off_event.panel >= 0) close(off_event.panel);
  if (off_event.expiry >= 0) close(off_event.expiry);
  off_event.fd = off_event.panel = off_event.expiry = -1;
  if (off_event.child > 0) {
    kill(off_event.child, SIGKILL);
    while (waitpid(off_event.child, NULL, 0) < 0 && errno == EINTR) {}
    off_event.child = 0;
  }
  off_event.verified = off_event.lit = 0;
  off_event.used = 0;
}

static void off_events_open(void) {
  off_events_close();
  off_event.start_ms = off_wall_ms();
  /* 普通 BOOTTIME 定时器不唤醒挂起中的设备，过期后恢复运行的第一拍就撤帽。 */
  off_event.expiry = timerfd_create(CLOCK_BOOTTIME, TFD_CLOEXEC | TFD_NONBLOCK);
  if (g_scr_path[0]) {
    off_event.panel = open(g_scr_path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    char buf[32];
    if (off_event.panel >= 0 && pread(off_event.panel, buf, sizeof buf, 0) <= 0) {
      close(off_event.panel); off_event.panel=-1;
    }
  }
  int pipefd[2];
  if (off_event.start_ms < 21000 || pipe2(pipefd, O_CLOEXEC)) return;
  char since[48];
  snprintf(since, sizeof since, "%ld.000", off_event.start_ms/1000-20);
  pid_t owner=getpid(), child=fork();
  if (!child) {
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid()!=owner) _exit(1);
    if (g_lock_fd>=0) close(g_lock_fd);
    if (g_core_lock_fd>=0) close(g_core_lock_fd);
    if (g_logfd>=0) close(g_logfd);
    close(pipefd[0]);
    if (dup2(pipefd[1], STDOUT_FILENO)<0) _exit(1);
    int devnull=open("/dev/null", O_RDWR);
    if (devnull>=0) { dup2(devnull, STDIN_FILENO); dup2(devnull, STDERR_FILENO); }
    execl("/system/bin/logcat", "logcat", "-b", "events", "-v", "epoch", "-T", since, "-s",
          "screen_toggled:I", "power_screen_state:I", "device_idle:I", "battery_status:I", (char *)NULL);
    _exit(127);
  }
  close(pipefd[1]);
  if (child<0) { close(pipefd[0]); return; }
  off_event.child=child;
  off_event.fd=pipefd[0];
  if (fcntl(off_event.fd, F_SETFL, O_NONBLOCK)) off_events_close();
}

/* 每次只消费已到达的数据，半行留到下一次。丢失事件源时本轮不再附加降频。 */
static int off_events_read(void) {
  char buf[2048];
  int events=0;
  for (int batch=0; batch<4; batch++) {
    ssize_t n=read(off_event.fd, buf, sizeof buf);
    if (n<0 && (errno==EAGAIN || errno==EINTR)) break;
    if (n<=0) { off_events_close(); return events | OFF_CHECK; }
    for (ssize_t i=0; i<n; i++) {
      if (buf[i]!='\n') {
        if (off_event.used < sizeof off_event.line-1) off_event.line[off_event.used++]=buf[i];
        continue;
      }
      off_event.line[off_event.used]=0;
      int e=off_event_parse(off_event.line, off_event.start_ms, off_wall_ms());
#ifndef SF_TEST
      /* 不把普通进程自定义的同名事件当成系统的屏幕或电源状态。 */
      if (e) {
        char path[64], comm[64];
        int pid=0;
        if (sscanf(off_event.line," %*s %d",&pid)!=1 || pid<=1) e=0;
        snprintf(path,sizeof path,"/proc/%d/comm",pid);
        if (read_file(path,comm,sizeof comm) || strcmp(comm,"system_server")) e=0;
      }
#endif
      off_event.used=0;
      if (e==OFF_DARK) { off_event.verified=1; events &= ~OFF_LIT; }
      else events |= e;
    }
  }
  return events;
}

static int off_fast_ready(void) {
  return off_event.fd >= 0 && off_event.verified && off_event.expiry >= 0 && !off_event.lit;
}

static int off_expiry_arm(long until) {
  if (off_event.expiry < 0 || until<=0) return 0;
  struct itimerspec timer = {.it_value={.tv_sec=until}};
  if (timerfd_settime(off_event.expiry, TFD_TIMER_ABSTIME, &timer, NULL)) return 0;
  return 1;
}
#endif
