#!/bin/sh
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
# Reuse only fixture definitions and no system state.
seed=$(mktemp "${TMPDIR:-/tmp}/kin-seed.XXXXXX")
sed '/^config cap; frame 0/,$d' "$ROOT/src/test_kin_protocol.sh" > "$seed"
. "$seed";rm -f "$seed"
config cap;frame 0
# The profile overlay is a module-owned file and must remain separate from the global cap.
printf "" > "$D/socfreq_profiles.conf"
readp(){
  out=$(A kin_prepare kind=profile "target=$1") || fail "prepare $1"
  line protocol=3;line kind=profile;line profile_ready=1;line "target=$1"
  token=$(get config_stamp); [ "${#token}" = 64 ] || fail stamp
}
for n in balance performance powersave fast video social reading music;do
  frame 0;readp "$n"; line active_profile=off
  line current_little=3628800;line current_big=4396800;line current_gpu=1200
  line min_big=768000;line min_gpu=160
done
reject BAD_KEY kin_prepare kind=profile target=gaming
readp balance
set -- kin_apply kind=profile target=balance generation=7 "config_stamp=$token"
reject RANGE "$@" big=4396800:4608000
reject RANGE "$@" gpu=1200:0
reject RANGE "$@" little=3628800:384000
reject BAD_KEY "$@" gpu_mhz=1200:382
reject BAD_ARGS "$@" activate=1 gpu=1200:382
reject KIN_STALE "$@" little=3628800:1996800 gpu=1100:382
reject KIN_STALE kin_apply kind=profile target=fast generation=7 "config_stamp=$token" little=3628800:1996800
echo "PASS: profile boundaries"
out=$(A "$@" little=3628800:1324800 big=4396800:2112000 gpu=1200:382)
echo "PASS: profile sparse commit"
line verified=1;line changed=3;line active_profile=off;line saved_big=2112000;line saved_gpu=382
reject KIN_STALE "$@" gpu=1200:422
frame 0;readp balance;line current_little=1324800;line current_gpu=382
out=$(A kin_apply kind=profile target=balance generation=7 "config_stamp=$token" activate=1)
line active_profile=balance;line saved_gpu=382;line changed=1
readp music;line current_big=4396800;line active_profile=balance
readp balance;out=$(A kin_apply kind=profile target=balance generation=7 "config_stamp=$token" activate=0);line active_profile=off
grep -Fxq GPU_PCT=35 "$C" && grep -Fxq STRATEGY=cap "$C" || fail 'global replaced'
config smart;frame 1
for n in news audio;do
  out=$(A kin_prepare kind=category "target=$n");line current_big=100;line current_gpu=0
  token=$(get config_stamp)
  out=$(A kin_apply kind=category "target=$n" generation=7 "config_stamp=$token" big=100:95 gpu=0:50)
  line changed=2;line saved_big=95;line saved_gpu=50
done
frame 1;chmod 0444 "$K/devfreq/max_freq" "$K/max_gpuclk" "$K/max_clock_mhz" "$K/max_pwrlevel";out=$(A kin_context);line gpu_locked=1;line gpu_tunable=0;line gpu_readback_fresh=0;line strategy_ready=1
readp music;line current_gpu=;line current_little=3628800
reject KIN_UNSAFE kin_apply kind=profile target=music generation=7 "config_stamp=$token" gpu=1200:422
chmod 0644 "$K/devfreq/max_freq";frame 1;echo 'gpu_result=unconfirmed' >>"$S"
out=$(A kin_context);line fresh=0;line write_capable=0
frame 1;sed -i 's/^gpu_result=.*/gpu_result=unconfirmed/' "$S"
out=$(A kin_context);line gpu_readback_fresh=0;line strategy_ready=1
printf 'PASS profiles: 8 ids, explicit OPP, wrong generation/domain, independent activation, 2 extra classes, KGSL lock and failed readback\n'
if [ -f "$ROOT/src/test_classes.sh" ]; then sh "$ROOT/src/test_classes.sh";fi
