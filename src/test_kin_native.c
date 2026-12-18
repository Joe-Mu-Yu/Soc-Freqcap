// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#define SF_TEST 1
#define main upstream_main
#include "socfreqd.c"
#undef main
#include <assert.h>
#define CHECK(a) do{if(!(a)){fprintf(stderr,"FAIL %d: %s\n",__LINE__,#a);return 1;}}while(0)
int main(void){
  CHECK(!access("/tmp",W_OK));
  CHECK(!mkdir(TMP_RUN,0700));
  CHECK(!write_text_file(TMP_RUN "/scaling_available_frequencies","384000 768000 960000 1324800 1632000 1996800 2112000 3628800 4396800\n"));
  cfg_text=strdup("STRATEGY=smart\nAPP_PROFILE=1\nFSM_LEARN=0\nFSM_BOUNDS=1\nFSM_CPU_MOD_OTHER=39\nFSM_CPU_MOD_BIG=48\nCPU_PCT_BIG=90\nCPU_PCT_LITTLE=90\nGPU_PCT=90\nKIN_PROFILE_active=music\nKIN_PROFILE_music_gpu=382\nKIN_PROFILE_music_little=960000\nKIN_PROFILE_music_big=1632000\n");
  load_cfg();CHECK(!strcmp(cfg.profile,"music"));CHECK(cfg.profile_max[0]==960000&&cfg.profile_max[1]==1632000&&cfg.profile_max[2]==382);
  g_sm.fsm=SMART_MODERATE;g_prime_state=-1;g_npol=2;
  for(int i=0;i<2;i++){
    struct policy *p=g_pol+i;
    long top=i?4608000:3628800;
    *p=(struct policy){.hw_min=i?768000:384000,.hw_max=top,.vendor_max=top,.pol_no=i?6:0,.tier=i?0:3,.be=CAP_BE_SYSFS};
    strcpy(p->dir,TMP_RUN);
  }
  assign_pct(g_pol,2);
  printf("dual bounds CPU %ld %ld\n",g_pol[0].cap,g_pol[1].cap);
  CHECK(g_pol[0].cap==1324800 && g_pol[1].cap==2112000);
  CHECK(cap_with_cat(g_pol,g_pol[0].cap)==960000);
  CHECK(cap_with_cat(g_pol+1,g_pol[1].cap)==1632000);
  CHECK(cap_with_cat(g_pol,768000)==768000);
  g_pol[0].cap_explicit=1;CHECK(cap_with_cat(g_pol,1324800)==1324800);g_pol[0].cap_explicit=0;
  g_pol[1].cat_cap=1324800;CHECK(cap_with_cat(g_pol+1,2112000)==1324800);
  g_gpu=(struct gpu){.ok=1,.min_hz=160000000,.max_hz=1200000000,.ntbl=5,.tbl={1200000000,578000000,422000000,382000000,160000000}};
  CHECK(profile_gpu_limit(578000000)==382000000);CHECK(profile_gpu_limit(160000000)==160000000);
  CHECK(gpu_target()==382000000);CHECK(gpu_snap(35)==382000000);
  strcpy(g_state,"game");CHECK(profile_gpu_limit(578000000)==578000000);CHECK(cap_with_cat(g_pol,1324800)==1324800);
  strcpy(g_state,"normal");cfg.profile_max[2]=421;CHECK(profile_gpu_limit(578000000)==578000000);
  CHECK(!strcmp(kin_gpu_result(1,0,0,0,382000000,1200000000),"unconfirmed"));
  CHECK(!strcmp(kin_gpu_result(1,0,1,-2,382000000,1200000000),"locked"));
  CHECK(!strcmp(kin_gpu_result(1,0,0,-2,382000000,1200000000),"rejected"));
  CHECK(!strcmp(kin_gpu_result(1,0,0,0,382000000,382000000),"matched"));
  CHECK(!strcmp(kin_gpu_result(1,0,0,0,382000000,342000000),"limited"));
  CHECK(cat_id("news")==CAT_NEWS && cat_id("reading")==CAT_READING && cat_id("audio")==CAT_AUDIO);
  cfg_text=strdup("KIN_PROFILE_active=fast\nKIN_PROFILE_fast_big=1000000\nKIN_PROFILE_fast_big=2112000\n");load_cfg();CHECK(!cfg.profile[0]);
  puts("PASS native: FSM per-cluster, merged profile, thermal precedence, game handoff, KGSL rejection, category identity");return 0;
}
