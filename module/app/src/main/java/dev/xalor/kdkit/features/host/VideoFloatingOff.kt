package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.features.web.WebInjector
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog

/**
 * 禁用解答页视频讲解悬浮窗（默认开，热开关）。
 *
 * 目标组件：快对解答页 H5（`kd-result-main` 的 `paisou` / `paisou-single`）里的
 * `<video-floating>`（Vue 组件名 `VideoFloating`，定义在 `chunk-35f5fb81`）。
 * 它的根节点 class 是 CSS Module 的 `index-module_video-floating-container_<hash>`，
 * 最后一个子节点是关闭按钮（`ref=closeRef` → `handleCloseClick`：置 `showFloating=false`）。
 *
 * 用户反馈「解答页视频讲解悬浮窗有个禁用的呀」：之前只有 `rm_popup` 管原生 `FloatAdView`
 * （播放器退出后右下角的广告小图），**没有任何开关管解答页这个浮动视频讲解小窗**；
 * 而且 `video_explain_unlock` 注入的第二道门脚本还会把它的 `pause()` 吞掉，导致它关不干净。
 *
 * 本功能只做两件事（纯 H5 注入，不加原生钩子）：
 *  1. CSS 把 `[class*="video-floating-container"]` 隐藏并去掉点击拦截；
 *  2. JS 定时扫到它时：先 pause 它里面的 `<video>`（停解码与网络缓冲），再 click 它自带的
 *     关闭节点把 Vue 的 `showFloating` 置回 false —— 让页面自己的状态机也认为它已关闭，
 *     不会过一会儿又因为滚动/AB 试验重新浮出来。
 */
object VideoFloatingOff : SwitchFeature(
    id = "video_floating_off",
    title = "禁用视频讲解悬浮窗",
    summary = "隐藏并收起解答页浮动的视频讲解小窗（VideoFloating），不遮挡解析内容",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    override fun install() {
        WebInjector.register(id) {
            if (KdConfig.isOn(id, defaultOn)) SCRIPT else ""
        }
        KdLog.i("VideoFloatingOff registered (H5 provider, hot=$hot)")
    }

    private const val SCRIPT = """
(function () {
  if (window.__kdkit_video_floating_off) { return; }
  window.__kdkit_video_floating_off = 1;
  try {
    var st = document.createElement('style');
    st.id = '__kdkit_video_floating_off_css';
    st.textContent = '[class*="video-floating-container"]{display:none !important;visibility:hidden !important;pointer-events:none !important;}';
    (document.head || document.documentElement).appendChild(st);
  } catch (e) {}
  var sweeping = false;
  function sweep() {
    if (sweeping) { return; }
    sweeping = true;
    try {
      var els = document.querySelectorAll('[class*="video-floating-container"]');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        try {
          var vs = el.querySelectorAll('video');
          for (var j = 0; j < vs.length; j++) { try { vs[j].pause(); } catch (e1) {} }
          // 点最后一个子节点（closeRef）让 Vue 把 showFloating 置 false。
          var last = el.lastElementChild;
          if (last && last.tagName === 'DIV') { last.click(); }
        } catch (e2) {}
      }
    } finally {
      sweeping = false;
    }
  }
  setTimeout(sweep, 200);
  setInterval(sweep, 2000);
  try {
    var timer = null;
    new MutationObserver(function () {
      if (timer) { return; }
      timer = setTimeout(function () { timer = null; sweep(); }, 250);
    }).observe(document.documentElement || document.body, { childList: true, subtree: true });
  } catch (e) {}
})();
    
    """
}
