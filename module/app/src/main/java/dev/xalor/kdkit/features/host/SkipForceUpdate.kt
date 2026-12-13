package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.hook.Helpers
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 跳过强制更新弹窗（默认关闭，热开关）。
 *
 * ### 钩点是怎么定下来的（`module/NEW_TARGETS.md` §1）
 *
 * 线索文件 `HMSCheckUpdateWebAction` 其实是**华为 HMS JOS 的更新外壳**，钩它对 App 自己的
 * 强制升级弹窗无效。真正的闸门是：
 *
 * ```smali
 * ei/y.smali:2166  sget-object v1, CommonPreference;->FORCE_UPDATE
 *        :2170  invoke-static {v1}, PreferenceUtils;->getBoolean(...)Z
 *        :2181  if-eqz v1, :cond_1        # 不强制 → 走普通更新
 *        :2193  invoke-static {..}, Lxl/z2;->t(Activity;ZZLci/a;)V   # 强制更新流程
 * ```
 *
 * `ei.y.L()` 是**唯一**读 `FORCE_UPDATE` 并据此进入强制流程的地方（全 APK 该枚举只有
 * 3 处引用：写入 `z2$b`、读取 `ei.y`、定义 `CommonPreference`）。它在 `H(...)` 的
 * `pswitch_5` 分支被调用，而 `pswitch_5` 对应服务端下发的 `Popwindow` 类型 5 = 强制更新弹窗。
 *
 * ### 两档力度（`update_force_neutralise`）
 *
 *  * **关（默认）**：只让 `ei.y.L()` 直接 return ⇒ 弹窗不出现，**不写入任何偏好**，完全可逆；
 *  * **开**：另外把 `xl.z2.k(CheckAppUpdate)` 收到的 `forceUp` 抹成 0 ⇒ 连"是否强制"的判定
 *    都变成普通更新。代价是 `z2$b` 会把 0 写进 `CommonPreference.FORCE_UPDATE`（持久），
 *    下次冷启动就是普通更新提示 —— 想要"可逆"就保持关闭。
 *
 * 风险都写在 `NEW_TARGETS.md` §1.2/§1.3：`ei.y` / `xl.z2` 是混淆名，升级后必须重跑
 * `check_hook_targets.py`；稳定锚点是 `CommonPreference.FORCE_UPDATE` 与
 * `CheckAppUpdate` 模型类（语义名，不会被混淆）。
 */
object SkipForceUpdate : SwitchFeature(
    id = "skip_update",
    title = "跳过强制更新",
    summary = "服务端下发\"必须升级\"时不再弹强制更新窗（钩 ei.y.L，可逆；可选连判定一起改）",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    override val options: List<KdOption> = listOf(
        KdOption(
            key = "update_force_neutralise",
            title = "连\"是否强制\"的判定也改掉",
            summary = "把 CheckAppUpdate.forceUp 抹成 0（会写入偏好，持久；想要可逆就保持关闭）",
            kind = KdOption.Kind.BOOLEAN,
            default = "false",
        ),
    )

    override fun install() {
        var n = 0
        // ① 闸门 A：`qj/b.L()`（7.12.0，旧名 `hh.y.L()`）—— `H()` 的 winForceUpdate 分支。
        if (Xp.hook("hh.y", "L", gate = id, onBefore = {
                it.result = null
                KdLog.i("SkipForceUpdate: suppressed force-update popup (ei.y.L)")
                Capture.append("UPDATE suppressed force-update popup")
            })
        ) n++

        // ① 闸门 B（7.12.0 新增）：`no/p2.w(DialogUtil,Activity,CheckAppUpdate,File)`。
        //
        // 为什么不是 `no/p2.k(CheckAppUpdate)`：静态读完整个方法体才发现，`k()` 是在
        // `Dialog.show()` **之后**才被调用（`w()` :2698 `Dialog.show()` → :2704 `k()`），
        // 它只负责落"已提示过"的状态，拦它弹窗已经出来了。
        // 真正的构建 + show 全在 `w()` 里：`new Dialog(...)` → `inflate(...)` → `setContentView`
        // → `show()`（`w()` 是 `no/p2$d/$e/$f/$g` 四个内部类的唯一目标）。
        // 所以 `w()` 的 before 直接 return 才是"不弹"的正确闸门。
        val dialogUtil = Xp.clazzOrNull("com.baidu.homework.common.ui.dialog.DialogUtil")
        val activity = Xp.clazzOrNull("android.app.Activity")
        val model = Xp.clazzOrNull("com.kuaiduizuoye.scan.common.net.model.v1.CheckAppUpdate")
        val file = Xp.clazzOrNull("java.io.File")
        if (dialogUtil != null && activity != null && model != null && file != null &&
            Xp.hook("um.z2", "w", dialogUtil, activity, model, file, gate = id, onBefore = {
                it.result = null
                KdLog.i("SkipForceUpdate: suppressed update dialog (no/p2.w)")
                Capture.append("UPDATE suppressed update dialog")
            })
        ) n++
        // ② 可选：把判定输入改掉（走普通更新而不是完全不提示）
        if (model != null) {
            if (Xp.hook("um.z2", "k", model, gate = id, onBefore = { p ->
                    val arg = p.args.firstOrNull() ?: return@hook
                    // 无论是否修改判定，先把服务端下发的更新对象整条记下来 ——
                    // 它是"新版到底是哪个包、从哪下"的唯一凭据（apkUrl / md5 / vcname）。
                    val info = describeUpdate(arg)
                    KdLog.i("SkipForceUpdate: CheckAppUpdate $info")
                    Capture.append("UPDATE check $info")
                    if (!KdConfig.isOn("update_force_neutralise", false)) return@hook
                    runCatching {
                        val f = arg.javaClass.getField("forceUp")
                        val before = f.getInt(arg)
                        f.setInt(arg, 0)
                        KdLog.i("SkipForceUpdate: forceUp $before -> 0")
                        Capture.append("UPDATE forceUp $before -> 0")
                    }.onFailure { KdLog.w("SkipForceUpdate: forceUp patch failed: $it") }
                })
            ) n++
        }
        KdLog.i("SkipForceUpdate installed ($n hooks)")
    }


    /** 把 CheckAppUpdate 的更新来源字段读成一行；字段缺失时写 `<missing>` 而不是静默。 */
    private fun describeUpdate(obj: Any): String {
        fun f(name: String): String = runCatching {
            val v = obj.javaClass.getField(name).get(obj)
            if (v == null) "null" else v.toString()
        }.getOrElse { "<missing>" }
        return "vcname=${f("vcname")} updateType=${f("updateType")} forceUp=${f("forceUp")} " +
            "md5=${f("md5")} apkUrl=${f("apkUrl")} tipUrl=${f("tipUrl")} taskId=${f("taskId")}"
    }
    /** 诊断用：当前是否"强制更新"版本（读偏好，不写）。 */
    fun forceUpdateFlag(): String = try {
        val cls = Xp.clazzOrNull("com.kuaiduizuoye.scan.preference.CommonPreference")
        if (cls == null) "unavailable" else {
            val enumConst = java.lang.Enum.valueOf(cls as Class<out Enum<*>>, "FORCE_UPDATE")
            Helpers.callStaticMethod(
                Xp.clazz("com.baidu.homework.common.utils.PreferenceUtils"), "getBoolean", enumConst,
            ).toString()
        }
    } catch (t: Throwable) {
        "unavailable: ${t.message}"
    }
}
