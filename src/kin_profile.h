/* SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0 */
#ifndef SOC_KIN_PROFILE_H
#define SOC_KIN_PROFILE_H
/* The selected profile is an additional ceiling. Editing a different row cannot
 * activate it. Never widen the FSM, per-app, hardware or thermal ceiling. */
static const char *const profile_ids[]={"balance","performance","powersave","fast","video","social","reading","music"};
static int profile_known(const char *s) {
  for (size_t i=0;i<sizeof profile_ids/sizeof *profile_ids;i++)
    if (!strcmp(s,profile_ids[i])) return 1;
  return 0;
}
static int profile_decimal(const char *s, int gpu) {
  if(!s || !*s || *s=='0' || strlen(s)>7 || strspn(s,"0123456789")!=strlen(s)) return -1;
  int v=atoi(s);
  return gpu ? (v<=4000?v:-1) : (v>=100000 && v<=8000000?v:-1);
}
static void profile_load(void) {
  cfg.profile[0]=0;
  memset(cfg.profile_max,0,sizeof cfg.profile_max);
  char id[512],v[512],key[96];
  const char *axes[]={"little","big","gpu"};
  if(cfg_get("KIN_PROFILE_active",id)||!profile_known(id)) return;
  if(!cfg.app_profile && strcmp(id,"balance") && strcmp(id,"performance") &&
     strcmp(id,"powersave") && strcmp(id,"fast")) return;
  long row[3]={0};
  for(int i=0;i<3;i++){
    snprintf(key,sizeof key,"KIN_PROFILE_%s_%s",id,axes[i]);
    if(!cfg_key_present(key)) continue;
    if(cfg_get(key,v)||(row[i]=profile_decimal(v,i==2))<=0)return;
  }
  memcpy(cfg.profile_max,row,sizeof row);
  memcpy(cfg.profile,id,strlen(id)+1);
}
static long profile_limit(long want,long limit,long floor,long peak) {
  return limit>floor && limit<=peak && limit<want ? limit : want;
}
static int profile_live(void){
  return cfg.profile[0] && !g_screen_off && !g_cam_hold && !strcmp(g_state,"normal") &&
    g_npol==2 && g_pol[0].tier==3 && g_pol[1].tier==0 && !g_pol[0].offline && !g_pol[1].offline;
}
/* Cache the validated OPP instead of opening a frequency table on every tick. */
static long profile_cpu_limit(const struct policy *p,long want) {
  if(!profile_live() || p->cap_explicit) return want;
  int axis=p==g_pol ? 0 : p==g_pol+1 ? 1 : -1;
  if(axis<0) return want;
  long limit=cfg.profile_max[axis];
  if(profile_limit(want,limit,p->hw_min,p->hw_max)==want)return want;
  static long verified[2];
  static uint64_t stamp[2];
  if(stamp[axis]!=cfg_loaded_stamp || verified[axis]!=limit){
    char path[256],text[4096];
    snprintf(path,sizeof path,"%s/scaling_available_frequencies",p->dir);
    if(read_file(path,text,sizeof text) || snap_best_from_list(text,limit)!=limit)return want;
    stamp[axis]=cfg_loaded_stamp;verified[axis]=limit;
  }
  return limit;
}
static long profile_gpu_limit(long want){
  if(!profile_live() || g_app_gpu>0 || !g_gpu.ok || !cfg.profile_max[2])return want;
  long limit=cfg.profile_max[2]*1000000L;
  if(profile_limit(want,limit,g_gpu.min_hz,g_gpu.max_hz)==want)return want;
  for(int i=0;i<g_gpu.ntbl;i++)if(g_gpu.tbl[i]==limit)return limit;
  return want;
}
#endif
