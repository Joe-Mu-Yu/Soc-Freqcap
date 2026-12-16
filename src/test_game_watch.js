// node src/test_game_watch.js：校验推送契约，并在模拟桥接中运行实际页面的授权提示。
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const read = p => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const app = 'app/app/src/main/java/com/mess1on/socfreqcap/';
const service = read(app + 'GameWatchService.kt');
const bridge = read(app + 'Bridge.kt');
const activity = read(app + 'MainActivity.kt');
const manifest = read('app/app/src/main/AndroidManifest.xml');
const html = read('webroot/index.html');
const daemon = read('src/socfreqd.c');

// 事件只能发单行提示，窗口复核后才能带 window；原子替换而不是截断正式文件。
assert.match(service, /FILE_NAME = "fg_acc"/);
assert.match(service, /HEARTBEAT_MS = 2_000L/);
assert.match(service, /scanPackage\(pkg\)[\s\S]*event\.className[\s\S]*cameraHint\(pkg, "scan"\)/);
assert.match(service, /onCameraUnavailable[\s\S]*cameraHint\(next, "probe"\)/);
assert.match(service, /watchCamera\(cur\)[\s\S]*hint.delete\(\)\s*watchCamera\(null\)/);
assert.doesNotMatch(service, /event\.text|openCamera\(|event\.contentDescription/);
assert.doesNotMatch(manifest, /android\.permission\.CAMERA/);
assert.match(daemon, /e->wd == g_acc_watch[\s\S]*"fg_camera"/);
assert.match(service, /TYPE_WINDOW_STATE_CHANGED &&[\s\S]*?event\.packageName[\s\S]*?push\(pkg, window = false\)/);
assert.match(service, /val cur = mainAppFromWindows\(\)[\s\S]*?cur != eventPkg[\s\S]*?return forgetHint\(\)[\s\S]*?push\(cur, window = true\)/);
assert.ok(service.includes('tmp.writeText(if (window) "$pkg\\nwindow\\n" else "$pkg\\n")'));
assert.match(service, /tmp\.renameTo\(hint\)/);
assert.match(service, /ACTION_SCREEN_OFF -> stopScreenWork\(\)/);
assert.match(service, /fun stopScreenWork\(\)[\s\S]*?removeCallbacks\(heartbeat\)[\s\S]*?removeCallbacks\(trailing\)[\s\S]*?forgetHint\(\)/);
assert.match(service, /onUnbind\(.*\).*\{\s*disconnect\(\)/);
assert.match(service, /ComponentName\.unflattenFromString\(it\) == target/);
assert.doesNotMatch(service + bridge + html, /Settings\.Secure\.put|settings\s+put\s+secure\s+(enabled_accessibility_services|accessibility_enabled)/i);
// 同包仍要真实读窗；文件的修改时间只能由核验过内容的窗口快照续期。
const beat = Number(service.match(/HEARTBEAT_MS = ([\d_]+)L/)[1].replaceAll('_', ''));
const refresh = Number(service.match(/REFRESH_MS = (\d+) \* HEARTBEAT_MS/)[1]) * beat;
const ttl = Number(service.match(/\bFRESH_MS = (\d+) \* HEARTBEAT_MS/)[1]) * beat;
assert.equal(ttl, Number(daemon.match(/#define FG_ACC_TTL_S (\d+)/)[1]) * 1000);
assert.ok(refresh > beat && refresh + beat <= ttl);
assert.match(service, /evaluate\(heartbeatOnly = true\)[\s\S]*?postDelayed\(this, HEARTBEAT_MS\)/);
assert.match(service, /val cur = mainAppFromWindows\(\)[\s\S]*?if \(!power\.isInteractive\) return stopScreenWork\(\)[\s\S]*?if \(cur != lastPkg \|\| !verified\) push\(cur, window = true\)\s*else if \(heartbeatOnly\) refreshWindow\(cur\)/);
assert.equal((service.match(/hint\.setLastModified\(/g) || []).length, 1);
const renewal = service.slice(service.indexOf('private fun refreshWindow'), service.indexOf('private fun forgetHint'));
assert.match(renewal, /age in 0L until REFRESH_MS\) return/);
assert.ok(renewal.includes('age in REFRESH_MS..FRESH_MS') &&
          renewal.includes('hint.readText() == "$pkg\\nwindow\\n" && hint.setLastModified(now)'));
assert.match(renewal, /if \(!renewed\) push\(pkg, window = true\)/);
assert.match(service, /fun startScreenWork\(\) \{\s*stopScreenWork\(\)\s*if \(!connected \|\| !power\.isInteractive\) return/);
assert.match(service, /fun disconnect\(\)[\s\S]*?stopScreenWork\(\)[\s\S]*?unregisterReceiver\(screenEvents\)/);
assert.match(service, /fun forgetHint\(\) \{\s*lastPkg = null\s*verified = false\s*hint.delete\(\)/);
assert.match(service, /imm.inputMethodList[\s\S]*?w.displayId != Display.DEFAULT_DISPLAY[\s\S]*?w.isInPictureInPictureMode[\s\S]*?if \(shouldIgnore\(pkg\)\) continue/);

// 慢探测只有一个入口；同包属性变化不唤醒，单行升级、切换和目录重挂不能漏掉。
const probe = daemon.slice(daemon.indexOf('static int foreground_pkg_throttled_ex('), daemon.indexOf('static int foreground_pkg_throttled('));
assert.equal((probe.match(/\bforeground_pkg\(/g) || []).length, 1);
assert.match(probe, /fg_probe_cached\([\s\S]*?if \(cached < 0\) return -1;[\s\S]*?foreground_pkg\(chk\)/);
assert.match(probe, /fg_verified_switch\([\s\S]*?fg_from_app\(fresh,[\s\S]*?fg_top_app_fast\(fast,[\s\S]*?g_game_exit_evidence = 1/);
const watch = daemon.slice(daemon.indexOf('static void daily_watch_acc('), daemon.indexOf('static void publish_status(void) {'));
assert.doesNotMatch(watch, /IN_ATTRIB/);
assert.match(watch, /IN_MOVED_TO[\s\S]*?topapp_pids\([\s\S]*?IN_Q_OVERFLOW[\s\S]*?fg_push_changed\(kind, pkg\)[\s\S]*?fg_invalidate\(\)/);

// 只随本组件的系统授权切换卡片，不关任务、不隐藏桌面入口、不另外启动保活服务。
assert.match(service, /fun syncPanelRecents\(c: Context\)[\s\S]*?val hide = authorization\(c\) \?: return/);
assert.match(service, /ComponentName\(c, MainActivity::class.java\)[\s\S]*?base.component != panel[\s\S]*?if \(hidden != hide\) task.setExcludeFromRecents\(hide\)/);
assert.match(service, /connected = true\s+syncPanelRecents\(this\)/);
assert.match(service, /connected = false\s+syncPanelRecents\(this\)/);
assert.match(activity, /override fun onResume\(\)[\s\S]*?GameWatchService.syncPanelRecents\(this\)/);
assert.match(manifest, /android.intent.category.LAUNCHER/);
assert.doesNotMatch(manifest, /android:excludeFromRecents="true"|RECEIVE_BOOT_COMPLETED/);
assert.doesNotMatch(service + activity, /finishAndRemoveTask\(|startForegroundService\(|setComponentEnabledSetting\(/);
assert.match(html, /保存成功后可以划掉后台卡片/);
assert.match(html, /自动隐藏最近任务卡片/);

const code = html.match(/function foregroundSource\(src\)[\s\S]*?(?=function renderPolicy\(\))/)[0];
let actions, opened = 0;
const page = {
  nativeBridge: null, DEMO: false,
  el: () => ({ appendChild() {} }),
  openSheet: (_, body, buttons) => { actions = buttons; }
};
vm.runInNewContext(code, page);
assert.deepEqual(['acc','top','input','sys','none'].map(page.foregroundSource), ['无障碍','top-app','输入焦点','系统探测','']);
assert.match(page.gameWatchStatus(), /配套 App/);
page.showGameWatch();
assert.equal(actions.length, 1);
page.nativeBridge = { accEnabled: () => false, openAccSettings: () => opened++ };
assert.match(page.gameWatchStatus(), /未启用/);
for (const [state, expected] of [['off', /未授权/], ['granted', /已授权.*未连接/], ['connected', /已授权.*已连接/], ['unknown', /无法确认/]]) {
  page.nativeBridge.accStatus = () => state;
  assert.match(page.gameWatchStatus(), expected);
}
page.nativeBridge.accStatus = () => { throw new Error('不可读'); };
assert.match(page.gameWatchStatus(), /无法确认/);
page.showGameWatch();
assert.equal(opened, 0);
actions.find(a => a.label === '打开无障碍设置').run();
assert.equal(opened, 1);
page.DEMO = true;
page.showGameWatch();
assert.equal(actions.length, 1);
console.log('游戏识别：同包续期、事件失效、慢探测、授权状态与手动引导检查通过');
