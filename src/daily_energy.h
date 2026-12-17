/* Pure helpers: confidence and caps, not a second frequency writer. */
#ifndef SF_DAILY_ENERGY_H
#define SF_DAILY_ENERGY_H

#define SF_SENSOR_MS 5000L
#define SF_SESSION_GAP_MS 8000L
#define SF_INTERACTIVE_MS 1500L

static uint64_t energy_hash_word(uint64_t h, uint64_t value) {
  for (int i = 0; i < 8; i++, value >>= 8) h = (h ^ (value & 255)) * UINT64_C(1099511628211);
  return h;
}

static int energy_demand(int avg, int weighted, int peak, int psi) {
  if (avg < 0) return -1;
  int demand = weighted > avg ? weighted : avg;
  /* A saturated UI thread must not disappear in the system average. */
  if (peak >= 85 && demand < 60) demand = 60;
  (void)psi; /* PSI uses independent thresholds, not the CPU-percent scale. */
  return demand;
}

static int energy_sample_gap(long previous, long now) {
  return previous > 0 && (now <= previous || now - previous > SF_SESSION_GAP_MS);
}

static int energy_learn_delta(int thermal, int pressure_pct, int trusted_cool) {
  /* Heat can justify caution, but not an automatic lower cap while work queues.
   * Current and discharge rate alone say nothing about energy per task. */
  if (pressure_pct >= 20) return thermal > 0 ? 0 : -24;
  if (thermal > 0) return thermal;
  return trusted_cool ? -12 : 0;
}

static int energy_allow_relief(int active, int smart, int screen_on, int charging,
                               int hot, int low, int pressure) {
  return active && smart && screen_on && !charging && !hot && !low && pressure;
}

static long energy_relief_target(long soft, long hard, int safe) {
  return safe && soft > 0 && hard > soft ? hard : soft;
}

/* 压力只放宽有证据的频率域。PSI 是全机信号，不能单独证明某簇忙。 */
static int energy_policy_pressure(int peak, int psi, int threshold) {
  return peak >= 90 || (peak >= 65 && threshold > 0 && psi >= threshold);
}

/* 短窗口用 PSI 累计等待量而非 avg10；计数回退、暂停或采样过密时不外推。 */
static int energy_wait_pct(long long before_us, long long after_us, long elapsed_ms) {
  if (before_us < 0 || after_us < before_us || elapsed_ms < 100 || elapsed_ms > 2500) return -1;
  long long delta = after_us - before_us;
  if (delta > elapsed_ms * 1100LL) return -1;
  return delta >= elapsed_ms * 1000LL ? 100 : (int)(delta * 100 / (elapsed_ms * 1000LL));
}

/* 只给连续、低压力且实际触顶的样本一次尝试机会。限时结束后回到基础帽
 * 重新观测，不能以「调低之后频率变低了」作为下一次收紧的依据。 */
struct lim_trial {
  long deadline, retry_at;
  int high_samples, baseline, setbacks;
};

static void lim_trial_begin(struct lim_trial *t, long now, int peak) {
  t->deadline = now + 6000;
  t->high_samples = 0;
  t->baseline = peak;
}

static int lim_trial_expired(const struct lim_trial *t, long now, int peak, int wait) {
  return !t->deadline || now >= t->deadline || wait < 0 || wait >= 5 || peak < 0 || peak >= 55 ||
         (peak >= 35 && peak >= t->baseline + 15);
}

static void lim_trial_stop(struct lim_trial *t, long now, int pressure) {
  if (pressure) {
    if (t->setbacks < 4) t->setbacks++;
  } else if (t->setbacks > 0) t->setbacks--;
  t->deadline = 0;
  t->high_samples = 0;
  t->retry_at = now + (3000L << t->setbacks);
}

static int lim_trial_candidate(struct lim_trial *t, long now, long cap, long live, int peak) {
  if (now < t->retry_at || cap <= 0 || live <= 0 || live > cap || live * 100LL < cap * 84LL ||
      peak < 0 || peak >= 35) {
    t->high_samples = 0;
    return 0;
  }
  if (t->high_samples < 2) t->high_samples++;
  return t->high_samples >= 2;
}

/* Integral of sampled battery discharge. mW * ms / 1000 = mJ.
 * Invalid samples break the integral; never fill gaps with zero or stale data. */
struct energy_window {
  long stamp, power, covered_ms, peak_sample_gap;
  uint64_t mj;
};
static void energy_window_update(struct energy_window *w, long now, long mw) {
  if (w->stamp > 0 && now > w->stamp && now - w->stamp <= 2 * SF_SENSOR_MS &&
      w->power >= 0 && mw >= 0) {
    long dt = now - w->stamp;
    w->mj += (uint64_t)(w->power + mw) * (uint64_t)dt / 2000;
    w->covered_ms += dt;
    if (dt > w->peak_sample_gap) w->peak_sample_gap = dt;
  }
  w->stamp = now;
  w->power = mw;
}

/* 电量计是累计量，待机时用包含挂起的 BOOTTIME，不能拿最后一次瞬时功率外推。 */
enum { DRAIN_NONE, DRAIN_OFF, DRAIN_IDLE };
struct standby_meter {
  long stamp, remaining, elapsed[3], used[3];
  int phase;
};

static int meter_sane(long uah, long full) {
  return full >= 300000 && full <= 30000000 && uah > 0 && uah <= full * 11 / 10;
}

static void standby_sample(struct standby_meter *m, long now, int phase, long uah) {
  if (now <= 0 || uah <= 0 || phase < DRAIN_OFF || phase > DRAIN_IDLE) {
    m->phase = DRAIN_NONE;
    return;
  }
  long dt = now - m->stamp, delta = m->remaining - uah;
  /* 跳变、回充、换阶段和跨超长缺口均只重置基线。电量计取整不动的区间也要计时。 */
  if (phase == m->phase && dt > 0 && dt <= 12L*3600000 && delta >= 0 &&
      delta <= 2000 + dt * 3000LL / 3600) {
    m->elapsed[phase] += dt;
    m->used[phase] += delta;
  }
  m->stamp = now; m->remaining = uah; m->phase = phase;
}

/* 降频才平滑，突发需求不等均值。周期采样看 8 次，系统统计看 5 次。 */
struct lim_history { long demand[8]; int n, next, width; };
static long lim_smoothed(struct lim_history *h, long demand, int perf) {
  int width = perf ? 8 : 5;
  if (h->width != width || demand <= 0) *h = (struct lim_history){.width=width};
  if (demand <= 0) return demand;
  h->demand[h->next] = demand;
  h->next = (h->next + 1) % width;
  if (h->n < width) h->n++;
  long sum = 0;
  for (int i=0; i<h->n; i++) sum += h->demand[i];
  long mean = sum / h->n;
  return mean > demand ? mean : demand;
}

static int sleep_opp_safe(long base, long opp, long floor, long hw_max) {
  /* 相邻档间隔较宽的平台也按比例保留余量。不得贴着下限运行，或压到峰值三分之一以下。 */
  return base > 0 && hw_max >= base && floor > 0 && opp > floor && opp < base &&
         opp * 100LL >= base * 85LL && base - opp <= 300000 && opp * 3LL >= hw_max &&
         (opp-floor) * 2LL >= base-opp;
}

#endif
