#!/usr/bin/env node
// ─────────────────────────────────────────────────────────────────────────────
// check_vexplain_gate2.mjs — 用 Node 沙箱跑 `VideoExplainUnlock` 注入的第二道 10% 门脚本。
//
// 2.0.7 修正的契约（修旧脚本把「关不掉/暂停不了」写进断言的 bug）：
//   * 10% 门点窄带（`0.1*d <= currentTime < 0.1*d + 1.2`）且元素可见时调 pause() ⇒ 跳过暂停；
//   * 10% 之前调 pause() ⇒ 原 pause 被调用（正常暂停）；
//   * 越过窄带之后（例如 currentTime=42，用户手动暂停/播完）调 pause() ⇒ 原 pause **被调用**
//     （旧实现全拦掉导致悬浮窗永远关不掉）；
//   * 元素隐藏（getBoundingClientRect 宽高为 0，例如关闭悬浮窗时 display:none）时调 pause()
//     ⇒ 原 pause **被调用**；
//   * duration 未知（0）时调 pause() ⇒ 原 pause 被调用；
//   * 脚本可重复注入：第二次不重复包装；兜底选择器路径同样符合窄带规则。
// ─────────────────────────────────────────────────────────────────────────────
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.resolve(
  HERE, '../app/src/main/java/dev/xalor/kdkit/features/host/VideoExplainUnlock.kt');
const VERBOSE = process.argv.includes('--verbose');

function extractJs(kt) {
  const m = /GATE2_JS\s*=\s*"""([\s\S]*?)"""/.exec(kt);
  if (!m) throw new Error('找不到 VideoExplainUnlock.GATE2_JS 的 raw string 边界');
  return m[1];
}

function makeVideo(duration, visible = true) {
  const state = { width: visible ? 100 : 0, height: visible ? 100 : 0 };
  const calls = { pause: 0 };
  const video = {
    duration,
    currentTime: 0,
    __kdkit_vexplain_pause_wrapped: false,
    pause() { calls.pause++; },
    getBoundingClientRect() {
      return { width: state.width, height: state.height, top: 0, left: 0, right: state.width, bottom: state.height };
    },
    __setVisible(v) {
      state.width = v ? 100 : 0;
      state.height = v ? 100 : 0;
    },
  };
  return { video, calls };
}

function buildEnv(containerVideos, fallbackVideos) {
  const listeners = {};
  const document = {
    readyState: 'complete',
    documentElement: {},
    addEventListener(type, cb) { (listeners[type] ||= []).push(cb); },
    querySelectorAll(sel) {
      if (sel === '.video-explain-kuaidui video') return containerVideos;
      if (sel === '.zyb-vip-video-explain-kd video') return [];
      if (sel === 'video') return fallbackVideos;
      return [];
    },
  };
  const window = {
    __kdkit_vexplain_gate2: undefined,
    MutationObserver: class { observe() {} disconnect() {} },
  };
  return { document, window };
}

function runScript(js, env) {
  const sandbox = { window: env.window, document: env.document, console };
  sandbox.window.document = env.document;
  sandbox.MutationObserver = env.window.MutationObserver;
  vm.createContext(sandbox);
  vm.runInContext(js, sandbox, { filename: 'gate2.js' });
  return sandbox;
}

let failures = 0;
function check(name, cond, detail = '') {
  if (cond) {
    if (VERBOSE) console.log(`  ✓ ${name}`);
  } else {
    failures++;
    console.log(`  ✗ ${name}${detail ? ' —— ' + detail : ''}`);
  }
}

const js = extractJs(fs.readFileSync(SRC, 'utf8'));

// 场景 1：窄带内跳过一次 10% 暂停，但手动暂停照常生效
{
  const { video, calls } = makeVideo(100, true);
  runScript(js, buildEnv([video], []));
  check('目标视频被包装', video.__kdkit_vexplain_pause_wrapped === true);

  video.currentTime = 5;
  video.pause();
  check('10% 之前 pause 生效', calls.pause === 1, `calls=${calls.pause}`);

  video.currentTime = 10.2;
  video.pause();
  check('10% 门点窄带内跳过暂停', calls.pause === 1, `calls=${calls.pause}`);

  video.currentTime = 10.8;
  video.pause();
  check('窄带内第二次仍跳过（宿主重试 pause）', calls.pause === 1, `calls=${calls.pause}`);

  video.currentTime = 15;
  video.pause();
  check('越过窄带后用户手动 pause 生效（修 bug）', calls.pause === 2, `calls=${calls.pause}`);

  video.currentTime = 42;
  video.pause();
  check('42s（远离 10%）手动 pause 生效（修 bug）', calls.pause === 3, `calls=${calls.pause}`);
}

// 场景 2：隐藏/关闭悬浮窗时必须允许 pause
{
  const { video, calls } = makeVideo(50, true);
  runScript(js, buildEnv([video], []));
  video.currentTime = 5.1; // 正在窄带内
  video.pause();
  check('隐藏前窄带内暂停被跳过', calls.pause === 0, `calls=${calls.pause}`);
  video.__setVisible(false); // 关闭 → display:none
  video.pause();
  check('隐藏（display:none）时 pause 立即执行', calls.pause === 1, `calls=${calls.pause}`);
}

// 场景 3：duration 未知时正常暂停
{
  const { video, calls } = makeVideo(0, true);
  runScript(js, buildEnv([video], []));
  video.currentTime = 99;
  video.pause();
  check('duration 未知时正常 pause', calls.pause === 1, `calls=${calls.pause}`);
}

// 场景 4：兜底选择器路径符合同一规则 + 重复注入幂等
{
  const { video, calls } = makeVideo(100, true);
  const env = buildEnv([], [video]);
  runScript(js, env);
  check('容器为空时兜底包装页面 video', video.__kdkit_vexplain_pause_wrapped === true);
  video.currentTime = 10.5;
  video.pause();
  check('兜底路径窄带内跳过暂停', calls.pause === 0, `calls=${calls.pause}`);
  const first = video.pause;
  runScript(js, env);
  check('重复注入不重复包装', video.pause === first);
  video.currentTime = 30;
  video.pause();
  check('重复注入后正常 pause 不被误拦', calls.pause === 1, `calls=${calls.pause}`);
}

if (failures === 0) {
  console.log('[vexplain-gate2] 全部场景符合 ✓');
  process.exit(0);
} else {
  console.log(`[vexplain-gate2] ${failures} 个场景不符 ✗`);
  process.exit(1);
}
