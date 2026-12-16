/* SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0 */
(function (global) {
  'use strict';
  const key = 'sf_ai_prompt_presets_v1';
  const limit = 8;
  const maxChars = 160;
  const maxBytes = 480;
  const forbidden = /[\p{Cc}\p{Cf}\p{Cs}]/u;
  const builtins = [
    {id:'balance', name:'日常均衡', preference:'balanced',
     smart:'日常聊天、刷视频和切换应用，希望点开就有响应，停下来能省电。结合当前负载与学习记录小幅调整省电偏向，不因一次空闲就加大限制。',
     cap:'聊天、视频和扫码交替使用。对照当前各簇上限与真实频点，优先保留启动、滑动和相机预览的余量，只微调有依据的瓶颈，避免同时压低所有簇。',
     app:'只看这个应用的前台样本。兼顾启动、列表滑动和短时相机调用，优先减少持续高频，不把主进程低占用当成整个应用空闲。'},
    {id:'battery', name:'省电优先', preference:'battery',
     smart:'阅读和聊天时间长，想降低轻载耗电，但扫码、键盘和消息不能拖慢。优先小幅提高省电倾向，避免一次采样改变长期学习权重，保留自动学习。',
     cap:'以阅读和聊天为主。按真实频点只收紧有余量的 CPU 簇或 GPU 一档，保留扫码与应用启动的突发性能。若已经很低，不要为省电继续压。',
     app:'只调整这个应用的额外上限。结合应用分类、前台负载和已有频点，优先限制持续浪费，保留视频解码、扫码和消息处理的余量。'},
    {id:'smooth', name:'流畅优先', preference:'smooth',
     smart:'切换应用、打开扫码或滑动时偶尔卡顿。先判断是否过度偏向省电，优先减轻偏向；已在最低偏向时，不要用提高学习速度代替性能提升。',
     cap:'打开扫码、相机预览和快速滑动时卡顿。按当前 CPU、GPU 负载和可用频点，为可能受限的部分留出一档余量，不要全局拉满或继续降低上限。',
     app:'这个应用需要快速启动、扫码和流畅滑动。单应用只能额外限频，已有上限偏低时不要继续收紧，也不要把降低上限说成提速。'},
    {id:'cool', name:'降温优先', preference:'battery',
     smart:'长时间刷视频或聊天后机身发热。结合温度与持续负载，温和调整省电倾向，保留短时响应；温度缺失时不要假定过热，不改系统温控。',
     cap:'连续使用后容易发热。结合温度、负载和真实频点，优先减少持续高频的部分，不压低所有簇，不以牺牲扫码、输入和滑动响应换降温。',
     app:'只针对这个应用的持续发热。区分整机与主进程负载，按真实频点温和限制可确认的高负载项，保留前台交互余量，不改全局设置。'}
  ];
  function inspect(raw) {
    if (typeof raw !== 'string' || raw.length>4096) return null;
    const normalized = raw.replace(/\r\n?/g, '\n');
    if (forbidden.test(normalized.replace(/\n/g,''))) return null;
    const text = normalized.trim();
    const length = Array.from(text).length;
    // TextEncoder is not required by older Android WebViews.
    const bytes = Array.from(text).reduce((n,ch)=>{
      const cp=ch.codePointAt(0); return n+(cp<=0x7f?1:cp<=0x7ff?2:cp<=0xffff?3:4);
    },0);
    return {text,length,valid:length<=maxChars && bytes<=maxBytes};
  }
  function title(raw) {
    if (typeof raw!=='string' || forbidden.test(raw)) return '';
    const value=raw.trim();
    return Array.from(value).length<=18?value:'';
  }
  function list() {
    try {
      const raw=global.localStorage.getItem(key);
      if (!raw || raw.length>15000) return [];
      const parsed=JSON.parse(raw);
      if (!Array.isArray(parsed)) return [];
      const seen=new Set();
      return parsed.slice(0,limit).flatMap(row=>{
        const name=row&&title(row.name), goal=row&&inspect(row.goal);
        if (!name || seen.has(name) || !goal?.valid || !goal.text || builtins.some(p=>p.name===name)) return [];
        seen.add(name); return [{name,goal:goal.text}];
      });
    } catch (_) { return []; }
  }
  function write(rows) {
    try { global.localStorage.setItem(key,JSON.stringify(rows)); return true; }
    catch (_) { return false; }
  }
  function save(rawName, rawGoal, existingName) {
    const name=title(rawName), goal=inspect(rawGoal);
    if (!name) return {error:'预设名称需为 1–18 个字。'};
    if (!goal?.valid || !goal.text) return {error:'请先填写有效的提示词。'};
    const rows=list();
    const at=rows.findIndex(p=>p.name===existingName);
    if (builtins.some(p=>p.name===name) || rows.some((p,i)=>p.name===name && i!==at)) return {error:'已有同名预设。'};
    if (at<0 && rows.length>=limit) return {error:'最多保存 8 条自定义预设，请先删除一条。'};
    const item={name,goal:goal.text};
    if (at<0) rows.push(item); else rows[at]=item;
    return write(rows)?{item}:{error:'未能写入本机预设。'};
  }
  function remove(name) {
    const rows=list();
    return write(rows.filter(p=>p.name!==name));
  }
  function text(preset, mode, app) { return preset[app?'app':mode==='cap'?'cap':'smart']; }
  global.SocAiPrompts={builtins,defaultPreset:builtins[0],list,save,remove,text,inspect,maxChars};
})(window);
