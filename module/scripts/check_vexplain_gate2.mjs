#!/usr/bin/env node
// ─────────────────────────────────────────────────────────────────────────────
// check_vexplain_gate2.mjs — 用 Node 沙箱跑 `VideoExplainUnlock` 注入的第二道 10% 门
// 脚本，证明它在 `videoTime*0.1` 处**跳过暂停**、让视频继续播，且不破坏 10% 之前的
// 正常暂停与"时长未知"的默认行为。
//
// 为什么需要它
// ──────────────
// 结果页悬浮/内联播放器（`kd-result-main/js/chunk-35f5fb81`）在
// `currentTime >= .1 * videoTime` 处自己调 `pause()`。只钩原生 `mask.d.n(int)`
// 不够，视频仍会在 10% 处停。本功能的补救是注入一段 JS，把 `<video>` 的 `pause()`
// 在 10% 处包一层跳过。
//
// 这段脚本是宿主 H5 里运行的字符串，JVM 单测加载不到，静态门禁也看不懂
// `querySelectorAll` 与 `pause` 的时序。所以像 ①c 的 PK 脚本一样：从 Kotlin 源里
// **原样提取** raw string，在 vm 里用假 DOM / 假 `<video>` 跑，模拟播放进度与暂停调用。
//
// 判据（任何一条不满足即判红）：
//   * 10% 之前调 `pause()` ⇒ 原 `pause` **被调用**（正常暂停，行为不变）；
//   * 恰好 10% 与 10% 之后调 `pause()` ⇒ 原 `pause` **不被调用**（跳过，视频继续）；
//   * `duration` 未知（0/NaN）时调 `pause()` ⇒ 原 `pause` 被调用（不误伤默认路径）；
//   * 脚本可重复注入：第二次不再重复包装（守卫标志生效）；
//   * 容器选择器能命中目标视频（`.video-explain-kuaidui video` 路径）。
//
// 用法：node module/scripts/check_vexplain_gate2.mjs [--verbose]
// 退出码：0 = 全部场景符合；1 = 有场景不符 / 提取失败。
// ─────────────────────────────────────────────────────────────────────────────
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.resolve(
  HERE, '../app/src/main/java/dev/xalor/kdkit/features/host/VideoExplainUnlock.kt');
const VERBOSE = process.argv.includes('--verbose');

/** 从 Kotlin 源里取出 GATE2_JS 的 raw string（原样可执行的 JS）。 */
function extractJs(kt) {
  const m = /GATE2_JS\s*=\s*"""([\s\S]*?)"""/.exec(kt);
  if (!m) throw new Error('找不到 VideoExplainUnlock.GATE2_JS 的 raw string 边界');
  return m[1];
}

/** 造一个假 `<video>`：`pause()` 被调就计数，`duration` / `currentTime` 可读写。 */
function makeVideo(duration) {
  const calls = { pause: 0 };
  const video = {
    duration,
    currentTime: 0,
    __kdkit_vexplain_pause_wrapped: false,
    pause() { calls.pause++; },
  };
  return { video, calls };
}

/** 造一个最小假 DOM，让 GATE2_JS 的 `run()` 同步执行并命中选择器。 */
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
    MutationObserver: class {
      observe() {}
      disconnect() {}
    },
  };
  return { document, window };
}

function runScript(js, env) {
  const sandbox = { window: env.window, document: env.document, console };
  sandbox.window.document = env.document;
  // 浏览器里 `MutationObserver` 同时是 `window.MutationObserver` 与裸全局，
  // 沙箱里要把两者都暴露，否则脚本引用裸 `MutationObserver` 会 ReferenceError。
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

// ── 场景 1：容器选择器命中，验证 10% 门三态 ──────────────────────────────────
{
  const { video, calls } = makeVideo(100);
  const env = buildEnv([video], []);
  runScript(js, env);
  check('脚本注入不抛异常', true);
  check('目标视频被包装', video.__kdkit_vexplain_pause_wrapped === true);

  // 10% 之前：正常暂停（原 pause 被调）
  video.currentTime = 5;
  video.pause();
  check('10% 之前 pause 生效（原 pause 被调）', calls.pause === 1,
    `calls=${calls.pause}`);

  // 恰好 10%：跳过暂停
  video.currentTime = 10;
  video.pause();
  check('恰好 10% 跳过暂停（原 pause 未被调）', calls.pause === 1,
    `calls=${calls.pause}`);

  // 10% 之后：跳过暂停
  video.currentTime = 42;
  video.pause();
  check('10% 之后跳过暂停（原 pause 未被调）', calls.pause === 1,
    `calls=${calls.pause}`);
}

// ── 场景 2：duration 未知（0）时不误伤默认暂停 ───────────────────────────────
{
  const { video, calls } = makeVideo(0);
  const env = buildEnv([video], []);
  runScript(js, env);
  video.currentTime = 99;
  video.pause();
  check('duration 未知时仍正常暂停（不误伤）', calls.pause === 1,
    `calls=${calls.pause}`);
}

// ── 场景 3：兜底路径（容器为空时包页面上所有 video）─────────────────────────
{
  const { video, calls } = makeVideo(100);
  const env = buildEnv([], [video]);
  runScript(js, env);
  check('容器为空时兜底包装页面 video', video.__kdkit_vexplain_pause_wrapped === true);
  video.currentTime = 30;
  video.pause();
  check('兜底路径 10% 之后跳过暂停', calls.pause === 0, `calls=${calls.pause}`);
}

// ── 场景 4：重复注入不重复包装 ──────────────────────────────────────────────
{
  const { video, calls } = makeVideo(100);
  const env = buildEnv([video], []);
  runScript(js, env);
  const first = video.pause;
  // 第二次注入：window 守卫应直接 return，pause 仍是第一次包装的函数
  runScript(js, env);
  check('重复注入不重复包装', video.pause === first);
  video.currentTime = 50;
  video.pause();
  check('重复注入后 10% 门仍生效', calls.pause === 0, `calls=${calls.pause}`);
}

if (failures === 0) {
  console.log('[vexplain-gate2] 全部场景符合 ✓');
  process.exit(0);
} else {
  console.log(`[vexplain-gate2] ${failures} 个场景不符 ✗`);
  process.exit(1);
}
