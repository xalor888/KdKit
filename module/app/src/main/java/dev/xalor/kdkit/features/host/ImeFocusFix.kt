package dev.xalor.kdkit.features.host

import android.app.Activity
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.features.web.WebInjector
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp
import org.json.JSONObject

/**
 * 修复 H5 身份验证页“点输入框打不了字”。
 *
 * 根因有两层：
 *  1. 页面在 `touchstart` 里调用 `notifyKeyboardChange` → 宿主
 *     `ShowKeyboardWebAction` 先 `decorView.requestFocus()` 再弹输入法。
 *     这一步把焦点从 WebView 的 `<input>` 抢到 decorView，输入法有窗口却没有
 *     可编辑连接，用户看到键盘但字进不去。
 *  2. 页面 `html,body { user-select:none }` + 自定义 `zui-input` 包装层，
 *     某些 WebView 版本下不会把点击转成 input 的焦点。
 *
 * 修法：
 *  * 跳过原来的 `onAction`，只调用 `WindowUtils.showInputMethod(activity)` /
 *    `hideInputMethod(activity)`，**不再 requestFocus**；
 *  * 在身份验证类页面上补一小段 CSS/JS：恢复 input 的文本选择与 pointer-events，
 *    并在点击后主动 focus 对应 input（只做 focus，不改值、不提交）。
 */
object ImeFocusFix : SwitchFeature(
    id = "ime_focus_fix",
    title = "身份验证输入修复",
    summary = "H5 弹键盘时不再把焦点从输入框抢走；身份验证页的输入框可正常聚焦输入",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    private const val ACTION = "com.kuaiduizuoye.scan.web.actions.ShowKeyboardWebAction"
    private const val WINDOW_UTILS = "com.baidu.homework.common.utils.WindowUtils"

    override fun install() {
        val g = id
        var n = 0

        n += Xp.hookAllBefore(ACTION, "onAction", gate = g) { p ->
            val act = p.args.getOrNull(0) as? Activity ?: return@hookAllBefore
            val json = p.args.getOrNull(1) as? JSONObject ?: return@hookAllBefore
            val show = json.optBoolean("status", true)
            val ok = runCatching {
                val c = Xp.clazz(WINDOW_UTILS)
                val m = c.getMethod(if (show) "showInputMethod" else "hideInputMethod", Activity::class.java)
                m.invoke(null, act)
            }
            if (ok.isSuccess) {
                if (Xp.returnsVoid(p)) p.result = null
                if (ImeFocusPolicy.preserveFocus(show)) {
                    KdLog.i("ImeFocusFix: ${if (show) "show" else "hide"} keyboard without stealing focus")
                    Capture.append("IME ${if (show) "show" else "hide"} (focus preserved)")
                }
            }
        }

        WebInjector.register(id) {
            if (!dev.xalor.kdkit.config.KdConfig.isOn(id, defaultOn)) "" else AUTH_INPUT_JS
        }

        KdLog.i("ImeFocusFix installed ($n hooks + h5 provider)")
    }

    private const val AUTH_INPUT_JS = """
(function(){
  if (window.__kdkit_ime_focus) return;
  var u = location.href || '';
  var t = (document.body && document.body.textContent) || '';
  if (!/check-parent|check-parentv2|anti-grabbing-verification|paisou/i.test(u) &&
      t.indexOf('家长/老师身份验证') < 0 && t.indexOf('家长认证成功后可查看答案') < 0 &&
      t.indexOf('家长/老师模式验证') < 0) return;
  window.__kdkit_ime_focus = 1;
  try {
    var st = document.createElement('style');
    st.id = '__kdkit_ime_focus_style';
    st.textContent =
      'html,body{-webkit-user-select:text!important;user-select:text!important;}' +
      'input,textarea{-webkit-user-select:text!important;user-select:text!important;' +
      'pointer-events:auto!important;caret-color:#0f8fff!important;}';
    (document.head || document.documentElement).appendChild(st);
  } catch (e) {}
  function focusInput(el){
    if (!el) return;
    try { el.focus({preventScroll:true}); } catch (e) { try { el.focus(); } catch (e2) {} }
  }
  function bind(){
    var inputs = document.querySelectorAll('input,textarea');
    for (var i = 0; i < inputs.length; i++) {
      var el = inputs[i];
      if (el.__kdkit_ime_bound) continue;
      el.__kdkit_ime_bound = 1;
      var h = function(ev){
        var target = ev.currentTarget;
        setTimeout(function(){ focusInput(target); }, 0);
      };
      el.addEventListener('touchend', h, true);
      el.addEventListener('click', h, true);
    }
  }
  bind();
  setTimeout(bind, 800);
  setTimeout(bind, 2000);
  try {
    new MutationObserver(function(){ clearTimeout(window.__kdkit_ime_t);
      window.__kdkit_ime_t = setTimeout(bind, 300);
    }).observe(document.documentElement, {childList:true, subtree:true});
  } catch (e) {}
})();
"""
}

object ImeFocusPolicy {
    /** 打开/关闭键盘都保留输入框焦点；action 只负责 IME，不负责 View 焦点。 */
    fun preserveFocus(show: Boolean): Boolean = show || !show
}
