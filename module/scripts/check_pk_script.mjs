#!/usr/bin/env node
// ─────────────────────────────────────────────────────────────────────────────
// check_pk_script.mjs — 用 Node 沙箱跑 PkScript 注入脚本，证明它对每一题都
// **只提交一次正确答案**，包括听力题（走 WordGame.handleSelect）与混合题型。
//
// 为什么需要它
// ────────────
// PK 脚本是宿主 H5 里运行的字符串，JVM 单测加载不到，静态门禁也看不懂
// `$children` 遍历与 `setTimeout` 的时序。2026-11-29 实测过的两个真实故障：
//
//   1. 轮询 250ms、作答延迟 180ms ⇒ 同一题排队两次，第二次落地时 index 已前进
//      ⇒ **把上一题的答案提交给下一题**（旧版口算 5 题错 5 次）。
//   2. 听力题的 `isDisabled` 要等音频 `play` 事件才翻假；宿主设了
//      `setMediaPlaybackRequiresUserGesture(true)` ⇒ 自动播放被拒 ⇒ 永远不点。
//
// 这个脚本从 Kotlin 源里**原样提取** raw string（替换 `${'$'}` 转义），在 vm 里
// 用假 Vue 实例跑；任何一次 WRONG 提交或题目没推进都判红。
//
// 用法：node module/scripts/check_pk_script.mjs [--verbose]
// 退出码：0 = 全部场景 0 错；1 = 有错答 / 不推进 / 提取失败。
// ─────────────────────────────────────────────────────────────────────────────
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.resolve(HERE, '../app/src/main/java/dev/xalor/kdkit/features/pk/PkScript.kt');
const VERBOSE = process.argv.includes('--verbose');

/** 从 Kotlin raw string 里取出可执行的 JS。 */
function extractJs(kt) {
  const m = /"""([\s\S]*?)"""/.exec(kt);
  if (!m) throw new Error('找不到 PkScript 的 raw string 边界');
  let js = m[1];
  js = js.replaceAll("${'$'}", '$');
  js = js.replaceAll('$mockMode', 'false').replaceAll('$autoAnswer', 'true');
  js = js.replace(/\$\{answerDelayMs\.coerceIn\(0, 5000\)\}/g, '180');
  return js;
}

function build(delayMs) {
  return extractJs(fs.readFileSync(SRC, 'utf8'))
    .replace(/answerDelayMs: 180/g, `answerDelayMs: ${delayMs}`);
}

function env(questions, delayMs, autoplayOk = false, ignoreSelect = false) {
  const log = [];
  const timers = [];
  const intervals = [];
  let now = 1000;
  const isListen = (q) => !!(q && q.enListen && q.enListen.option);
  // 真实组件的 isDisabled 只在音频真正 play 之后才翻假。宿主设了
  // `setMediaPlaybackRequiresUserGesture(true)`，自动播放被拒 ⇒ 初值 true 就一直保持。
  const disabledRef = { value: true };
  const root = {
    questions,
    ownerIndex: 0,
    pageStatue: 'start',
    checkResult(a) {
      const cur = this.questions[this.ownerIndex];
      const ok = cur && String(a) === String(cur.answer);
      log.push(['check', this.ownerIndex, String(a), ok ? 'RIGHT' : 'WRONG']);
      if (ok) {
        this.ownerIndex++;
        // 真实组件在 ownerIndex 变化时把 isDisabled 重新置真，等音频 play。
        if (isListen(this.questions[this.ownerIndex])) disabledRef.value = true;
      }
    },
    $children: [],
  };
  const listen = {
    // 真实组件：`option` 在 onMounted / watch 之后才由 questions 构建，
    // 题面晚到时先是一段空数组。这里用 250ms 的构建延迟模拟它。
    get option() {
      const q = root.questions[root.ownerIndex];
      if (!isListen(q)) return [];
      if (this._for !== root.ownerIndex) {
        this._for = root.ownerIndex;
        this._cache = [];
        this._readyAt = now + 250;
        return this._cache;
      }
      if (now < this._readyAt) return this._cache;
      if (!this._cache || !this._cache.length) {
        this._cache = q.enListen.option.map((o) => ({
          content: o.content, isRight: o.isRight, cTitle: o.cTitle || '', status: '',
        }));
      }
      return this._cache;
    },
    _setupState: { isDisabled: disabledRef },
    handleSelect(i) {
      if (disabledRef.value) return log.push(['blocked']);
      const q = root.questions[root.ownerIndex];
      if (!isListen(q)) return;
      const ok = q.enListen.option[i] && q.enListen.option[i].isRight === true;
      log.push(['pick', root.ownerIndex, i, ok ? 'RIGHT' : 'WRONG']);
      // 宿主把点击吞掉（组件内部 `answered` 已为真 / 改了组件）：`status` 不变、题号不前进。
      if (ignoreSelect) return;
      if (ok) {
        root.ownerIndex++;
        if (isListen(root.questions[root.ownerIndex])) disabledRef.value = true;
      }
    },
    // 宿主禁止自动播放（默认）时 handleSpeaker 不会带来 play 事件；
    // 允许自动播放时 300ms 后组件自己解除禁用（真实组件的正常路径）。
    handleSpeaker() {
      if (!autoplayOk) return;
      timers.push({ fn: () => { disabledRef.value = false; }, at: now + 300 });
    },
    $children: [],
  };
  Object.defineProperty(listen, 'isDisabled', { get: () => disabledRef.value });
  root.$children.push(listen);
  listen.$root = root;
  root.$root = root;
  const els = [{ __vue__: root }, { __vue__: listen }];
  const ctx = {
    window: {},
    document: {
      querySelectorAll: () => els,
      getElementById: () => null,
      createElement: () => ({ style: {} }),
      body: { appendChild() {} },
      documentElement: { appendChild() {} },
    },
    console: { log() {}, warn() {} },
    location: { href: 'https://cdn.kuaiduizuoye.com/static/hy/kd-pk/pk-room.html' },
    setTimeout(fn, ms) { timers.push({ fn, at: now + (ms || 0) }); return timers.length; },
    setInterval(fn) { intervals.push(fn); return intervals.length; },
    clearInterval() {}, clearTimeout() {},
    Date: { now: () => now },
    Math, JSON, String, Number, Object, Array, RegExp, Error,
  };
  ctx.globalThis = ctx;
  vm.createContext(ctx);
  vm.runInContext(build(delayMs), ctx);
  return {
    log, timers, intervals, root, disabledRef,
    tick(gap = 250) {
      now += gap;
      intervals.forEach((f) => f());
      timers.filter((t) => t.at <= now)
        .forEach((t) => { timers.splice(timers.indexOf(t), 1); t.fn(); });
    },
  };
}

const scenarios = [
  ['口算 5', [
    { answer: '>', questionLeft: '3', questionRight: '2' },
    { answer: '<', questionLeft: '2', questionRight: '5' },
    { answer: '=', questionLeft: '4', questionRight: '4' },
    { answer: '<', questionLeft: '1', questionRight: '9' },
    { answer: '>', questionLeft: '8', questionRight: '3' },
  ], [0, 180, 500, 1200]],
  ['听力 3', [
    { enListen: { audio: 'a.mp3', option: [
      { content: 'apple', isRight: false, cTitle: '苹果' },
      { content: 'banana', isRight: true, cTitle: '香蕉' }] }, answer: '' },
    { enListen: { audio: 'b.mp3', option: [
      { content: 'cat', isRight: true, cTitle: '猫' },
      { content: 'dog', isRight: false, cTitle: '狗' }] }, answer: '' },
    { enListen: { audio: 'c.mp3', option: [
      { content: 'egg', isRight: false, cTitle: '蛋' },
      { content: 'fish', isRight: false, cTitle: '鱼' },
      { content: 'grape', isRight: true, cTitle: '葡萄' }] }, answer: '' },
  ], [0, 180, 500]],
  ['混合 3', [
    { answer: '>' },
    { enListen: { audio: 'a.mp3', option: [
      { content: 'x', isRight: false }, { content: 'y', isRight: true }] }, answer: '' },
    { answer: '=' },
  ], [180, 500]],
  // 宿主允许自动播放（正常路径）：`isDisabled` 会自己翻假，不该依赖 releaseDisabled。
  ['听力(可播) 2', [
    { enListen: { audio: 'a.mp3', option: [
      { content: 'apple', isRight: false }, { content: 'banana', isRight: true }] }, answer: '' },
    { enListen: { audio: 'b.mp3', option: [
      { content: 'cat', isRight: true }, { content: 'dog', isRight: false }] }, answer: '' },
  ], [0, 180, 500], true],
];

let failed = 0;
for (const [name, questions, delays, autoplayOk = false] of scenarios) {
  for (const delay of delays) {
    const e = env(questions, delay, autoplayOk);
    for (let i = 0; i < 40; i++) e.tick(250);
    const wrong = e.log.filter((x) => x[3] === 'WRONG').length;
    const right = e.log.filter((x) => x[3] === 'RIGHT').length;
    const done = e.root.ownerIndex;
    // 每题只许提交一次：同一 index 出现两条 RIGHT 说明排队去重失效
    // （第二次通常落在下一题上，是真机"自动作答反而答错"的根因）。
    const perIdx = {};
    for (const x of e.log) if (x[3] === 'RIGHT') perIdx[x[1]] = (perIdx[x[1]] || 0) + 1;
    const dup = Object.entries(perIdx).filter(([, n]) => n > 1).map(([i]) => i);
    const ok = wrong === 0 && done === questions.length && dup.length === 0;
    if (!ok) failed++;
    console.log(`  ${ok ? '✓' : '✗'} ${name.padEnd(8)} delay=${String(delay).padEnd(4)} ` +
      `right=${right} wrong=${wrong} progressed=${done}/${questions.length}` +
      (dup.length ? ` dup=${dup.join(',')}` : ''));
    if (VERBOSE || !ok) console.log('    ' + JSON.stringify(e.log));
  }
}

// 反向场景：点击被静默忽略时，不能在 250ms 轮询下反复打同一个答案。
// 2026-11-29 在真机灌假组件时观察到 17 次重复点击；修复是每题 800ms 的点击节流。
{
  const qs = [{ enListen: { audio: 'a.mp3', option: [
    { content: 'apple', isRight: false }, { content: 'banana', isRight: true }] }, answer: '' }];
  const e = env(qs, 0, true, true);
  for (let i = 0; i < 40; i++) e.tick(250);
  const picks = e.log.filter((x) => x[3] === 'RIGHT').length;
  // 40 拍（10s）不节流就是 40 次；800ms 节流理论上限 13 次，留一点余量取 15。
  const ok = picks <= 15;
  if (!ok) failed++;
  console.log(`  ${ok ? '✓' : '✗'} ${'点击被忽略'.padEnd(6)} 10s 内点击 ${picks} 次（不节流 40，上限 15）`);
}

if (failed) {
  console.log(`[pk-script] **${failed} 个场景错答或没推进** —— 不要发布`);
  process.exit(1);
}
console.log('[pk-script] 全部场景 0 错答、全部推进 ✓');
