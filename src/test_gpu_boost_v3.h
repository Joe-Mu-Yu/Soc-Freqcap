/* 在 test_real.c 定义 sf_check 后引入，原有 GPU Boost 夹具清理后调用。 */
#pragma once
#ifdef SF_TEST
static int sf_test_gpu_boost_v3(void) {
  const char *level=boost_paths[GB_MIN_LEVEL], *mhz=boost_paths[GB_MHZ];
  const char *clock=boost_paths[GB_CLOCK], *df=boost_paths[GB_HZ], *opp=boost_paths[GB_OPP];
  const char *old=GB_ROOT "/previous", *mirror=GB_GED "gpu_cust_boost_freq";
  const char *mali=GB_DF "180a0000.mali/min_freq", *bus=GB_DF "180a0000.mali-bus/min_freq";
  int enabled=cfg.gpu_boost_off, lock=cfg.gpu_min_lock, interval=cfg.interval;
  char fg[PKG_LEN],min_node[sizeof g_gpu.min_node];
  memcpy(fg,g_fg,sizeof fg); memcpy(min_node,g_gpu.min_node,sizeof min_node);
  long resume=g_cpu_reacquire_at;
  cfg.gpu_boost_off=1; cfg.gpu_min_lock=0; cfg.interval=10;
  snprintf(g_fg,sizeof g_fg,"test.daily");
  mkdir_p(GB_ROOT "/sys/kernel/gpu"); mkdir_p(GB_KGSL "devfreq");
  mkdir_p(GB_HAL); mkdir_p(GB_GED); mkdir_p(GB_ROOT "/proc/gpufreqv2");
  mkdir_p(GB_DF "180a0000.mali"); mkdir_p(GB_DF "180a0000.mali-bus");
  if (write_text_file(GB_KGSL "num_pwrlevels","14\n") || write_text_file(GB_KGSL "freq_table_mhz","900 222 160\n") ||
      write_text_file(boost_paths[GB_DCVS],"0\n") || write_text_file(boost_paths[GB_DEFAULT_LEVEL],"13\n") ||
      write_text_file(level,"10\n") || write_text_file(mhz,"222\n") || write_text_file(clock,"222\n") ||
      write_text_file(df,"222000000\n")) return 2;
  g_cpu_reacquire_at=mono_ms()+5000;
  boost_off_apply();
  sf_check(!g_boost_owned && read_num(level)==10,"刚退游戏不保存临时地板",boost_detail());
  g_cpu_reacquire_at=0; boost_off_restore(); boost_off_apply();
  sf_check(read_num(level)==13 && read_num(mhz)==222 && read_num(clock)==222 && read_num(df)==160000000 &&
           g_boost_owned==((1u<<GB_MIN_LEVEL)|(1u<<GB_HZ)),"KGSL 别名只选一个，devfreq 独立控制",boost_detail());
  if (write_num(level,12)) return 2;
  boost_off_apply(); boost_scan_at=0; boost_off_apply();
  const char *detail=boost_detail();
  sf_check(strstr(detail,"min,watch,12,13,level,") && strstr(detail,"df,ok,160000000,160000000,hz,") &&
           !strpbrk(detail,"= /\n") && !strcmp(g_boost_status,"partial") && read_num(clock)==222,
           "PJZ110 下限让位可见，不因新一轮探测改写别名",detail);
  struct boost_control *g=&boost_groups[BG_MIN];
  long t=mono_sec()+10;
  boost_load=3; boost_apply_one(GB_MIN_LEVEL,t);
  boost_load=90; boost_apply_one(GB_MIN_LEVEL,t+10);
  boost_load=-1; boost_apply_one(GB_MIN_LEVEL,t+20);
  snprintf(g_fg,sizeof g_fg,"com.oplus.camera"); boost_load=3; boost_apply_one(GB_MIN_LEVEL,t+30);
  sf_check(!g->samples && !g->tries && read_num(level)==12,"高负载、未知或切换前台中断观察",NULL);
  snprintf(g_fg,sizeof g_fg,"test.daily");
  for (int j=4;j<=6;j++) boost_apply_one(GB_MIN_LEVEL,t+j*10);
  sf_check(g->tries==1 && read_num(level)==13 && boost_slots[GB_MIN_LEVEL].before==12,
           "连续三次低载才重试，记录最新厂商值而非最初值",NULL);
  if (write_num(level,11)) return 2;
  for (int j=7;j<=10;j++) boost_apply_one(GB_MIN_LEVEL,t+j*10);
  if (write_num(level,12)) return 2;
  for (int j=11;j<=16;j++) g->state=boost_apply_one(GB_MIN_LEVEL,t+j*10);
  sf_check(g->tries==2 && read_num(level)==12 && strstr(boost_detail(),"min,backoff,12,13,level,-1"),
           "反复覆盖最多补写两次，之后只观察",boost_detail());
  boost_off_restore();
  cfg.gpu_min_lock=1; snprintf(g_gpu.min_node,sizeof g_gpu.min_node,"%s",clock);
  boost_off_apply();
  sf_check(read_num(level)==12 && read_num(df)==160000000 && strstr(boost_detail(),"min,lock,"),
           "GPU_MIN_LOCK 同源互斥不阻碍独立请求",boost_detail());
  cfg.gpu_min_lock=0; memcpy(g_gpu.min_node,min_node,sizeof min_node);
  if (rename(df,old) || write_text_file(df,"160000000\n")) return 2;
  boost_off_restore();
  sf_check(read_num(df)==160000000 && !g_boost_owned && access(GPU_BOOST_SNAP,F_OK),
           "同路径同值的替换实例不回放、不阻塞退出",NULL);
  unlink(old); unlink(GB_KGSL "num_pwrlevels"); unlink(GB_KGSL "freq_table_mhz");
  for (int i=0;i<GB_ENABLE;i++) unlink(boost_paths[i]);

  if (write_text_file(GB_ROOT MTK_OPP,"[00] freq: 900000\n[10] freq: 350000\n[12] freq: 200000\n") ||
      write_text_file(GB_HAL "eb_dvfs_policy","OPP-- Real min: 10  Virtual min: 12\n") ||
      write_text_file(GB_HAL "total_gpu_freq_level_count","11\n") || write_text_file(mirror,"900000\n") ||
      write_text_file(opp,"0\nunknown\n") || write_text_file(boost_paths[GB_BOTTOM],"900000\n")) return 2;
  long v;
  sf_check(boost_read(GB_OPP,&v)>0,"GED 未知调试尾部不可当作有效回读",NULL);
  if (write_text_file(opp,"0\npid:1 comm:test value:0\n")) return 2;
  boost_off_apply();
  sf_check(read_num(opp)==10 && read_num(boost_paths[GB_BOTTOM])==900000 && strstr(boost_detail(),"opp,pending,") &&
           g_boost_owned==(1u<<GB_OPP),"GED 真实档优先于虚拟档，镜像未变不报成功",boost_detail());
  if (write_num(mirror,350000)) return 2;
  boost_off_apply();
  sf_check(!strcmp(g_boost_status,"floor") && !boost_slots[GB_OPP].until,"异步确认后保留可恢复账本",boost_detail());
  boost_off_restore();
  sf_check(read_num(opp)==0,"GED 还原原始 OPP 0",NULL);
  unlink(opp); unlink(mirror); unlink(boost_paths[GB_BOTTOM]); unlink(GB_ROOT MTK_OPP);
  unlink(GB_HAL "eb_dvfs_policy"); unlink(GB_HAL "total_gpu_freq_level_count");

  if (write_text_file(mali,"500000000\n") || write_text_file(bus,"600000000\n") ||
      write_text_file(GB_DF "180a0000.mali-bus/available_frequencies","100000000 600000000\n")) return 2;
  boost_off_apply();
  sf_check(!g_boost_owned && !strcmp(g_boost_status,"no-table"),"Mali 不借用总线或其他实例频表",boost_detail());
  if (write_text_file(GB_DF "180a0000.mali/available_frequencies","500000000 200000000\n")) return 2;
  boost_scan_at=0; boost_off_apply();
  sf_check(read_num(mali)==200000000 && read_num(bus)==600000000,"动态匹配 Mali 实例而非总线",boost_detail());
  g_boost_owned=0; boost_dynamic[0]=0; boost_off_restore();
  sf_check(read_num(mali)==500000000 && access(GPU_BOOST_SNAP,F_OK),"动态路径可独立从磁盘恢复",NULL);
  unlink(mali); unlink(bus); unlink(GB_DF "180a0000.mali/available_frequencies");
  unlink(GB_DF "180a0000.mali-bus/available_frequencies");
  cfg.gpu_boost_off=enabled; cfg.gpu_min_lock=lock; cfg.interval=interval; g_cpu_reacquire_at=resume;
  memcpy(g_fg,fg,sizeof fg); boost_off_restore();
  return 0;
}
#endif
