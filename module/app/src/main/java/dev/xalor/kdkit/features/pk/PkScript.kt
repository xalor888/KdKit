package dev.xalor.kdkit.features.pk

/**
 * Userscript injected into the host's WebViews.
 *
 * 口算/语文/单词/听力 PK lives in the `kd-pk` H5 app (pk-home.html -> pk-room.html). Its round
 * state keeps the correct answer for every question in the client, in **two different shapes**:
 *
 *     questions[ownerIndex].answer               // 口算 "<" ">" "="; 诗词/成语/单词 = 选项文本
 *     questions[ownerIndex].enListen.option[i].isRight   // 听力（题型 205–208）
 *
 * 口算/诗词/成语/单词 route through `checkResult(answer)`, which compares the argument itself.
 * 听力 does **not**: its `answer` is empty and the listening component (`WordGame`, the one with
 * `handleSelect`) only emits `checkResult()` — without an argument — after the right option is
 * clicked. The parent's `q.b` branch then advances the index without comparing anything. So for
 * listening the only correct way is to drive the component's own `handleSelect(rightIndex)`.
 *
 * The script is deliberately DOM-shape agnostic: it locates state by walking Vue's `$children`
 * and matches options by their visible text, instead of hard-coding component internals.
 */
object PkScript {

    fun build(mockMode: Boolean, autoAnswer: Boolean, answerDelayMs: Int = 180): String = """
(function () {
  if (window.__kdkit) {
    // 热开关：同一个页面里重新注入（关掉再打开）不该被这条 if 挡住 —— 只更新标志位。
    window.__kdkit.mockMode = $mockMode;
    window.__kdkit.autoAnswer = $autoAnswer;
    window.__kdkit.answerDelayMs = ${answerDelayMs.coerceIn(0, 5000)};
    return;
  }
  window.__kdkit = { version: '1.2', mockMode: $mockMode, autoAnswer: $autoAnswer, answerDelayMs: ${answerDelayMs.coerceIn(0, 5000)} };
  var LOG = function (m) { try { console.log('[KdKit] ' + m); } catch (e) {} };

  LOG('injected into ' + location.href);

  // ── optional: jump straight into the built-in practice match for verification ──
  if (window.__kdkit.mockMode && /\/kd-pk\//.test(location.href) && !/[?&]mock=/.test(location.href)) {
    var base = location.href.replace(/[?#].*$/, '').replace(/[^/]*$/, '');
    var u = base + 'pk-room.html?mock=1';
    LOG('entering mock match: ' + u);
    location.replace(u);
    return;
  }

  // ── locate the PK round state ──
  // Vue replaces #app on mount, so walk every element that carries a `__vue__` handle.
  function roots() {
    var out = [], seen = [];
    var all = document.querySelectorAll('*');
    for (var i = 0; i < all.length; i++) {
      var v = all[i].__vue__;
      if (!v) continue;
      var r = v.${'$'}root || v;
      if (seen.indexOf(r) >= 0) continue;
      seen.push(r);
      out.push(r);
    }
    return out;
  }

  function findState() {
    var rs = roots(), seen = 0;
    for (var r = 0; r < rs.length; r++) {
      var stack = [rs[r]];
      while (stack.length && seen < 800) {
        var c = stack.shift(); seen++;
        if (!c) continue;
        var q = c.questions, idx = c.ownerIndex;
        if (q && typeof q.length === 'number' && q.length > 0 && typeof idx === 'number') {
          return { q: q, idx: idx, state: c.pageStatue, comp: c };
        }
        var ch = c.${'$'}children || [];
        for (var i = 0; i < ch.length; i++) stack.push(ch[i]);
      }
    }
    return null;
  }

  // ── drive the round through the component's own answer handler ──
  // The PK room exposes `checkResult(answer)` which compares the argument with the current
  // question's answer and advances the index. Calling it directly is independent of what the
  // game happens to have rendered.
  function findGame() {
    var rs = roots(), seen = 0;
    for (var r = 0; r < rs.length; r++) {
      var stack = [rs[r]];
      while (stack.length && seen < 900) {
        var c = stack.shift(); seen++;
        if (!c) continue;
        var q = c.questions, idx = c.ownerIndex;
        if (q && typeof q.length === 'number' && q.length > 0 &&
            typeof idx === 'number' && typeof c.checkResult === 'function') {
          return c;
        }
        var ch = c.${'$'}children || [];
        for (var i = 0; i < ch.length; i++) stack.push(ch[i]);
      }
    }
    return null;
  }

  // ── listening questions: locate the audio WordGame ──
  // There are two components named `WordGame` in the bundle. The listening one is the only one
  // exposing `handleSelect` + an `option` array whose entries are `{content, isRight, cTitle}`.
  // Its `option` is the per-question slice (`h.value[ownerIndex]`), so we also require the
  // contents to match the current question — that keeps us from clicking during a transition.
  function findListenGame(want) {
    var rs = roots(), seen = 0, fallback = null;
    for (var r = 0; r < rs.length; r++) {
      var stack = [rs[r]];
      while (stack.length && seen < 900) {
        var c = stack.shift(); seen++;
        if (!c) continue;
        var opt = c.option;
        if (typeof c.handleSelect === 'function' && opt && typeof opt.length === 'number') {
          if (!fallback) fallback = c;
          if (want && want.length && opt.length === want.length) {
            var same = true;
            for (var i = 0; i < want.length; i++) {
              if (!opt[i] || opt[i].content !== want[i].content) { same = false; break; }
            }
            if (same) return c;
          }
        }
        var ch = c.${'$'}children || [];
        for (var j = 0; j < ch.length; j++) stack.push(ch[j]);
      }
    }
    // `option` 由组件的 onMounted 从 questions 构建：题面晚到时会短暂为空，精确匹配永远不中。
    // 同一时刻页面上只有一个带 handleSelect 的组件（单词题的 WordGame 没有这个方法），
    // 退回它仍然安全 —— 选中前还会再核对 `option[right].isRight`。
    return fallback;
  }

  function status(text) {
    try {
      var el = document.getElementById('kdkit-badge');
      if (!el) {
        el = document.createElement('div');
        el.id = 'kdkit-badge';
        el.style.cssText = 'position:fixed;left:8px;bottom:8px;z-index:2147483647;' +
          'background:rgba(0,0,0,.62);color:#ffd24a;font:11px/1.5 -apple-system,sans-serif;' +
          'padding:2px 8px;border-radius:10px;pointer-events:none';
        (document.body || document.documentElement).appendChild(el);
      }
      el.textContent = text;
    } catch (e) {}
  }

  // `isDisabled` 是 setup() 里返回的 ref（`y.value`）。直接 `g.isDisabled = false` 在
  // Vue 2.7 里只会写到实例上、改不到那个 ref，所以先走 `_setupState`，再退回直接赋值，
  // 最后**读回来确认**——没真的放开就不要点（点了也只会被组件的 `!y.value` 挡掉）。
  function releaseDisabled(g) {
    try {
      var st = g._setupState;
      var ref = st && st.isDisabled;
      if (ref && typeof ref === 'object' && 'value' in ref) ref.value = false;
    } catch (e) {}
    if (g.isDisabled === true) {
      try { g.isDisabled = false; } catch (e) {}
    }
    return g.isDisabled !== true;
  }

  var lastIdx = -1, speakTried = {}, listenWait = {}, clickAt = {};
  // 每题只允许有一个"已排队、还没落地"的提交。
  //
  // 为什么需要：轮询是 250ms、作答延迟可配到 5000ms。延迟 > 250 时，同一题在等待期间会被
  // 下一拍再次排进 setTimeout —— 两个回调都执行，第二个落地时 ownerIndex 已经前进，
  // 于是把**上一题的答案**提交给**下一题**（表现为"自动作答反而答错"）。
  // 旧实现只有一个 `_notBefore` 时间戳，它只拦"立即调用"，拦不住重复排队。
  var inflight = {};
  var timer = setInterval(function () {
    try {
      var c = findGame();
      if (!c) return;
      var q = c.questions, idx = c.ownerIndex;
      if (idx >= q.length) { status('KdKit · 已完成 ' + q.length + ' 题'); return; }
      var cur = q[idx];
      if (!cur) return;

      // ── 听力题：答案只在 enListen.option[i].isRight 里 ──
      var listen = cur.enListen && cur.enListen.option;
      if (listen && listen.length) {
        var right = -1;
        for (var li = 0; li < listen.length; li++) {
          if (listen[li] && listen[li].isRight === true) { right = li; break; }
        }
        var word = right >= 0 ? String(listen[right].content) : '?';
        if (idx !== lastIdx) {
          lastIdx = idx;
          LOG('Q' + idx + ': [listen] => ' + word);
        }
        status('KdKit · ' + idx + '/' + q.length + '  听力 ' + word);
        if (!window.__kdkit.autoAnswer || right < 0) return;
        var g = findListenGame(listen);
        if (!g) return;
        // 组件按 `enListen.option` 的顺序建自己的 option 数组，所以下标可以复用；
        // 但若拿到的是"上一题还没换下去"的组件、或 option 还没建好，就先等下一拍。
        // 这一条同时也是空数组的闸：没有 `option[right]` 时 `handleSelect` 会读到 undefined。
        if (!g.option || !g.option[right] || g.option[right].isRight !== true) return;
        // The component keeps options disabled until its audio actually starts (300 ms after
        // the `play` event). Normally the watch on `ownerIndex` autoplays it; if autoplay is
        // blocked we nudge it **once per question**, otherwise we would restart the audio on
        // every tick and it would never finish.
        if (g.isDisabled === true) {
          var since = listenWait[idx] || (listenWait[idx] = Date.now());
          if (!speakTried[idx]) {
            speakTried[idx] = 1;
            try { g.handleSpeaker(); } catch (e) {}
          }
          // 宿主把 `setMediaPlaybackRequiresUserGesture` 设成 true 时，程序化 play() 同样被拒，
          // `play` 事件不来、`isDisabled` 就永远不会自己变假 —— 旧实现到这里就卡死，
          // 表现为"听力题不自动作答"。等 1.2s 仍没起来就放开组件自己的禁用位
          // （它只是"音频是否开始"的 UI 闸，服务端不校验它）。
          if (Date.now() - since < 1200) return;
          if (!releaseDisabled(g)) return;
        }
        if (g.option[right] && g.option[right].status === 'right') return;  // already selected
        if (inflight['L' + idx]) return;
        // 同一题不要每拍都点：真实组件第一次点中会把 `status` 置 right（下一拍就被上一行拦住），
        // 但 2026-11-29 实机灌假组件时发现 —— 一旦 `handleSelect` 被静默忽略（宿主改了组件、
        // 或内部 `answered` 已经为真），这里会 250ms 一次持续打服务端。800ms 内不重复点。
        if (Date.now() - (clickAt['L' + idx] || 0) < 800) return;
        var due = Date.now() + (window.__kdkit.answerDelayMs || 0);
        if (due > (window.__kdkit._notBefore || 0)) {
          window.__kdkit._notBefore = due;
          inflight['L' + idx] = 1;
          setTimeout(function () {
            delete inflight['L' + idx];
            try {
              if (!window.__kdkit.autoAnswer) return;
              // 落地前重新取一次父级状态：题号已经前进就说明这拍过期了。
              // 只靠 `option[right].isRight` 不够 —— 下一题在同一位置也恰好是正确答案时，
              // 那个判断会放行，于是"上一题的延迟点击"落到下一题上。
              var c3 = findGame();
              if (!c3 || c3.ownerIndex !== idx) return;
              var g2 = findListenGame(listen);
              if (!g2 || g2.isDisabled === true) return;
              if (!g2.option || !g2.option[right] || g2.option[right].isRight !== true) return;
              if (g2.option[right] && g2.option[right].status === 'right') return;
              clickAt['L' + idx] = Date.now();
              g2.handleSelect(right);
            } catch (e) {}
          }, window.__kdkit.answerDelayMs || 0);
          return;
        }
        clickAt['L' + idx] = Date.now();
        g.handleSelect(right);
        return;
      }

      var answer = cur.answer;
      if (idx !== lastIdx) {
        lastIdx = idx;
        LOG('Q' + idx + ': ' + (cur.questionLeft || '') + ' ? ' + (cur.questionRight || '') + ' => ' + answer);
      }
      status('KdKit · ' + idx + '/' + q.length + '  答案 ' + answer);
      if (!window.__kdkit.autoAnswer) return;
      if (answer === undefined || answer === null || answer === '') return;
      if (inflight[idx]) return;
      // 作答节奏：太快（同一 tick 连续提交）容易被判异常，延迟由配置给（默认 180ms）。
      var due = Date.now() + (window.__kdkit.answerDelayMs || 0);
      if (due > (window.__kdkit._notBefore || 0)) {
        window.__kdkit._notBefore = due;
        inflight[idx] = 1;
        setTimeout(function () {
          delete inflight[idx];
          try {
            if (!window.__kdkit.autoAnswer) return;
            // 落地前重新取一次：题号变了、或答案换了，就说明这拍已经过期，不能提交。
            var c2 = findGame();
            if (!c2 || c2.ownerIndex !== idx) return;
            var cur2 = c2.questions[idx];
            if (!cur2 || String(cur2.answer) !== String(answer)) return;
            c2.checkResult(answer);
          } catch (e) {}
        }, window.__kdkit.answerDelayMs || 0);
        return;
      }
      c.checkResult(answer);
    } catch (err) {
      if (!window.__kdkit_err) { window.__kdkit_err = 1; LOG('pk drive error: ' + (err && err.message ? err.message : err)); }
    }
  }, 250);

  function isVisible(el) {
    return !!(el.offsetWidth || el.offsetHeight || el.getClientRects().length);
  }
  function isDisabled(el) {
    return el.disabled === true || el.getAttribute('aria-disabled') === 'true';
  }
})();
"""
}
