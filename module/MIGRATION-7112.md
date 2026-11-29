# MIGRATION-7112 — 去掉 LSPosed 的 legacy 警告，并把基线升到 7.11.2 / 1880

> 2026-11-29 · 模块从**经典 Xposed** 迁到**现代 libxposed 102**；宿主基线从 7.11.0 / 1870
> 升到 7.11.2 / 1880（应用宝 arm64，证书同 `9268a770…`）。

## 1. 一句话结论

两件事互相独立，但一起做最省事：

1. **legacy 横幅的根因不是配置通道，而是 APK 里那条 `xposedminversion` meta-data。**
   LSPosed 的 `ModuleUtil.isLegacyModule(info)` 就是
   `info.metaData.containsKey("xposedminversion")`；现代模块的判据是
   `META-INF/xposed/java_init.list` 存在且入口实现 `XposedModule`。
   留着 meta-data ⇒ 管理器无条件显示「此模块使用了已废弃且即将移除的功能」。
2. **1880 与 1870 是同一份代码。** 两棵解包树 61,393 个 smali **逐字节相同**，
   只有 `assets/channel`（`xiaomi` → `yingyongbao`）与签名块不同。
   所以宿主适配只是"把版本号纳入新侧判定"，14 对类映射一个字都不用改。

## 2. legacy 警告：改了哪些东西

| 位置 | 改动 | 为什么 |
|---|---|---|
| `AndroidManifest.xml` | 删 `<meta-data android:name="xposedminversion">` | `isLegacyModule()` 的唯一判据 |
| `AndroidManifest.xml` | 删 `xposedsharedprefs` | 只影响经典 `XSharedPreferences` 的发布文件通道；现代模块不需要，留着还会让人以为配置靠文件 |
| `AndroidManifest.xml` | 加 `android:description="@string/module_description"` | 现代路径用 `ApplicationInfo.loadDescription()` 取模块描述，不再读 `xposeddescription` |
| `res/values/strings.xml` | 新增 `module_description` | 上面那条的文案来源 |
| `META-INF/xposed/module.prop` | `minApiVersion=102` / `targetApiVersion=102` / `staticScope=true` / `autoHotReload=true` / `exceptionMode=protective` | 框架判现代模块要 `targetApi >= 101`；管理器另用 `XposedApi.brokenSince(apiVersion, api)` 判"API 落后"，102 与两个框架的 `LIB_API` 相等，不触发 |
| `META-INF/xposed/java_init.list` | `dev.xalor.kdkit.KdEntry` | 现代入口清单 |
| `META-INF/xposed/scope.list` | `com.kuaiduizuoye.scan` | 静态作用域 |
| `assets/xposed_init` | **删除** | 框架只在 `targetApiVersion < 101` 时读它；留着是自相矛盾的第二个入口 |
| `xposedmodule` / `xposeddescription` / `xposedscope` | **一并删除** | 现代路径只认 `META-INF/xposed/*` 与 `android:description`；留着会让同一个模块有两套自述，改了一处另一处不生效 |

结论：manifest 里**一条 classic Xposed meta-data 都不留**。`xposedminversion` 是 legacy 判据，
而另外三条虽不触发横幅，却是"第二身份"——管理器的描述/作用域到底读哪一份取决于版本，
排障时看到的就是"改了没生效"。现代元数据的唯一来源是 `META-INF/xposed/` 三件套加
`android:description`，产物断言见 `module/scripts/check_modern_apk.sh`。

## 3. 配置通道：从发布文件改成远程 prefs

旧实现（`xposedsharedprefs` 时代）靠 `/data/misc/<uuid>/prefs/dev.xalor.kdkit/kdkit.xml`：
设置应用写、`chmod 644`、后台线程按 mtime 轮询、还有看门狗修权限。三个失败面都在这一层
（SELinux `search` 被拒、AtomicFile 重建把权限打回 `0660`、主线程 `reload()` 卡死）。

现代实现只有两条调用：

| 进程 | 调用 | 说明 |
|---|---|---|
| 快对（宿主） | `Hooks.iface.getRemotePreferences("kdkit")` | 框架用 Binder 从守护进程取，**只读**（`edit()` 会抛 `UnsupportedOperationException`） |
| 本模块（设置） | `XposedServiceHelper.registerListener` → `XposedService.getRemotePreferences("kdkit").edit()` | 唯一可写的一侧 |

方向**单向**：本地 → 远程。`syncNow()` 强制推一次，并删除远端多余键；
`isReady()` / `remoteSize()` / `frameworkLine()` / `lastError` 给诊断页。
设置应用侧的发布器**不再靠注入自己进程**启动 —— 旧实现 hook 自己的
`Application.onCreate` 是发布文件时代的产物，已删除。

`io.github.libxposed:service:102.0.0` 必须**打进 APK**（不是 `compileOnly`）：
`XposedServiceHelper` / `RemotePreferences` / `XposedProvider` 都在里面，provider 的
authority `io.github.xalor888.kdkit.XposedService`（由 AAR 按 `applicationId` 生成）由 AAR 的 manifest merge 注入，
守护进程靠它把 `IXposedService` binder 推进来。

## 4. 1880 适配：只动了版本判定

| 文件 | 改动 |
|---|---|
| `HostMap.kt` | 新增 `VERSION_CODE_7112 = 1880L`；`is1865()` 对 1865 / 1870 / 1880 都返回 true；`describe()` 的 side 支持 `7112` |
| `HostVersion.kt` | 基线改 `7.11.2 / 1880`；`COMPATIBLE_VERSIONS` 加 `"7.11.2/1880"`（1870 / 1865 / 1860 等继续保留） |
| `kit/scripts/hook_vocab.py` | 加 `VERSION_CODE_7112` 并纳入 `NEW_SIDE_VERSION_CODES`，`resolve_target()` 才能在 1880 树上把基线字面量解析到新侧 |

**14 对类的方法描述符 diff 为空**（`work/apktool_out_7110` ↔ `work/apktool_out_7112`，
去掉 `.line` / `.local` / `.param` / `.prologue` / `.source` 后逐行比对）：

| id | 类 | 方法数 | 结果 |
|---|---|---|---|
| `ads.splash` | `bj.a` | 12 | IDENTICAL |
| `ads.slot` | `bi.a` | 12 | IDENTICAL |
| `ads.popup.showArg` | `dh.a` | 3 | IDENTICAL |
| `crypto` | `tm.g` | 28 | IDENTICAL |
| `host.popwin` | `fh.y` | 39 | IDENTICAL |
| `host.updateModel` | `sm.z2` | 24 | IDENTICAL |
| `host.parentmode` | `sl.b` | 17 | IDENTICAL |
| `host.pagehelper` | `ns.f` | 19 | IDENTICAL |
| `host.pagehelper.cb` | `ns.f$e` | 2 | IDENTICAL |
| `host.bodyClass` | `il.a` | 19 | IDENTICAL |
| `host.antidetect` | `bj.f` | 4 | IDENTICAL |
| `host.vipGate` | `yi.a` | 17 | IDENTICAL |
| `host.scanPage` | `mv.l` | 102 | IDENTICAL |
| `fastad.initArg` | `wc.a` | 2 | IDENTICAL |

名字回收的坑仍在：1880 里 `dj.a` / `di.a` / `fh.a` / `ul.b` / `kl.a` / `aj.a` / `ov.l` /
`yc.a` 这些**基线短名依然存在，但指向别的类**；`vm.g` / `hh.y` / `um.z2` / `ps.f` /
`dj.f` 则不存在。所以 `HostMap.candidates()` 必须继续"当前宿主那一侧排第一"，
不能因为"名字找得到"就当成钩上了。

## 5. 门禁结果（可复现）

```bash
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7112
# -> 162/162 resolved

python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7112
# -> 130 hooks: 130 签名吻合 / 0 不符 / 0 无法静态判定

python3 module/scripts/check_feature_parity.py
# -> 注册表 / 代码 / README 一致 ✓

cd module && ./gradlew :app:assembleRelease
# -> BUILD SUCCESSFUL（1.5.2 / 15）
```

产物断言（一条命令，`module/scripts/check_modern_apk.sh`，也是 `verify.sh` 的门禁 `㉴`）：

```text
manifest 无 xposedminversion
manifest 无 xposedsharedprefs
含 META-INF/xposed/{java_init.list,module.prop,scope.list}
无 assets/xposed_init
targetApiVersion=102 / minApiVersion=102
XposedProvider 存在且 exported=true, authorities="io.github.xalor888.kdkit.XposedService"
```

反证也要跑：`bash module/scripts/check_modern_apk.sh work/KdKit-1.5.0.apk` 必须退 1
（旧包有 `xposedminversion` + `xposedsharedprefs`，且没有 provider）。门禁只会"全绿"而不会
"判红"的话，它挡不住任何回归。

本轮还补了一个真实缺口：`push_guard` 在 `FeatureRegistry` 里但 `capture_schema.FEATURE_IDS`
漏登记，导致 `module/ACTIVITY.md` 只能手改、生成器无法复现。已补进 schema 并重新生成
`module/ACTIVITY.md` / `work/MODULE_ACTIVITY.md`。

## 5.1 双渠道复核（小米包 vs 应用宝包，2026-11-29）

用户提供的 `快对AI_7.11.2.apk`（小米渠道）与本仓库原有的
`com.kuaiduizuoye.scan-7.11.2-arm64-v8a.apk`（应用宝渠道）**版本号相同、签名证书相同**
（`9268a770…`），但整包 SHA-256 不同。逐层比对结论：

| 层 | 结果 |
|---|---|
| `classes.dex` … `classes7.dex` | **7/7 逐字节相同**（同一组 SHA-256） |
| 61,393 个 smali | `diff -rq` 只有 5 个文件不同，**没有一个是 smali** |
| `res/`、`lib/` | 0 处差异 |
| `assets/` | 只有 `assets/channel` 不同 |
| 其余 4 处 | `apktool.yml`（记录源 APK 名）与 `original/META-INF/{MANIFEST.MF,KUAIWENZ.SF,KUAIWENZ.RSA}`（签名块） |

⇒ 两个渠道包**代码完全一致**，只差渠道标记与签名块。渠道值只进埋点/更新源选择
（`yo/d.smali` 读 `UMENG_CHANNEL` 塞进统计 JSON，`AppMarketUtil` 选应用市场），
不进任何钩子路径。所以 `HostMap` / `HostVersion` 的 1880 适配对小米包同样成立。

复现命令：

```bash
unzip -o -q reference/apks/kuaiduizuoye-7.11.2-user.apk 'classes*.dex' -d /tmp/dexnew
unzip -o -q com.kuaiduizuoye.scan-7.11.2-arm64-v8a.apk 'classes*.dex' -d /tmp/dexold
for f in /tmp/dexnew/*.dex; do shasum -a 256 "$f" "/tmp/dexold/$(basename "$f")"; done
# -> 每个文件名出现两次、哈希相同

diff -rq work/apktool_out_7112 reference/reverse/7112-xiaomi
# -> 只有 apktool.yml / assets/channel / original/META-INF 三个签名文件
```

用新树独立复核门禁（不信任旧树的结论）：

```bash
python3 kit/scripts/check_hook_targets.py --smali reference/reverse/7112-xiaomi
# -> 162/162 resolved
python3 kit/scripts/check_hook_signatures.py --smali reference/reverse/7112-xiaomi
# -> 130 hooks: 130 签名吻合 / 0 不符
```

**没验证到的一层**：PK 的 H5 页面（`pk-room`）**不在 APK 里**，是宿主运行时从服务端下发到
`files/hybrid/` 的资源包（`work/device_pull/h5/activities-vue.tar`，2026-10-15 拉取）。
所以"新版快对"的 H5 是否有变化，只能用设备/抓包确认，静态逆向 APK 看不到。见 §6.1。

## 6. 真机步骤

```bash
adb install -r com.kuaiduizuoye.scan-7.11.2-arm64-v8a.apk
adb install -r module/app/build/outputs/apk/release/app-release.apk
adb shell 'sh /data/adb/lspd/cli modules enable io.github.xalor888.kdkit'
adb shell 'sh /data/adb/lspd/cli scope add io.github.xalor888.kdkit com.kuaiduizuoye.scan/0'
adb shell am force-stop com.kuaiduizuoye.scan
adb shell am start -n com.kuaiduizuoye.scan/.AliasActivityDefault
adb logcat -d | grep KdKit
```

预期日志：

```text
[KdKit] module loaded (api=102, framework=... )
[KdKit] injected: pkg=com.kuaiduizuoye.scan first=true
[KdKit] host com.kuaiduizuoye.scan 7.11.2 (1880) sdk=36
[KdKit] remote prefs ready: N key(s)
[KdKit] hooked fh.y.L (from hh.y) [gate=skip_update]
[KdKit] HookCore ready (42 features)
```

管理器里应当：**没有** legacy 横幅、**没有** "API 版本落后" 提示、作用域显示
`com.kuaiduizuoye.scan`。`remote prefs ready: 0 key(s)` 是正常的"模块应用还没打开过"，
打开一次设置页（或点「立即同步」）后应变成非 0。

### 6.1 实测（2026-11-29，emulator-5558 / Android 16 / Vector 2.2 (3112) / api 102）

```
[KdKit] module loaded (api=102, framework=Vector 2.2)
[KdKit] injected: pkg=com.kuaiduizuoye.scan first=true
[KdKit] remote prefs ready: 42 key(s)
[KdKit] host com.kuaiduizuoye.scan 7.11.2 (1880) sdk=36
[KdKit] HookCore ready (42 features) in 30ms
[KdKit] HookCore audit: ready 40/42 features, hooks 131 ok / 0 failed
[KdKit] HookCore gates: hot=38 effective-on=18 effective-off=20
[KdKit] HDR(v) zyb-stats.yukeweb.com/stats/PKD-KD-A.json pid=- ::
[KdKit] publisher: libxposed 服务已绑定 —— Vector 2.2 (3112) ddeed8ca-JingMatrix-Vector (api 102)
[KdKit] publisher: 已镜像 42 项到框架 store
```

* `40/42` 是**预期**：缺的 `native_exit_guard` / `robust_probe` 是默认关闭的冷功能，
  关着就不装钩子。不是解析失败（`hooks 131 ok / 0 failed`）。
* 管理器 UI 实拍（`work/device_evidence/vector_modules_list.png` 与
  `vector_module_detail.png`）：模块行只有 `KdKit 1.5.1 · API 102 · Running`，
  **没有** "legacy / 已废弃 / 即将移除" 字样；作用域行是
  `快对AI · com.kuaiduizuoye.scan · Fixed by the module`。
  无障碍树快照 `vector_modules_ui.xml` 里对 `legacy|废弃|即将移除|停用` 的 grep 为 0 行。
* 框架侧确认：`vector-cli modules ls --json` → `io.github.xalor888.kdkit` `STATUS=enabled`；
  `vector-cli scope ls io.github.xalor888.kdkit --json` → 只有 `com.kuaiduizuoye.scan/0`。
* `verify_on_device.sh` 现在是 **13 PASS / 0 FAIL / 0 SKIP**（原 12 项 + 新增 ⑧ 抓取解析契约）。
  ⑧ 顺带补上了一个空承诺：`check_capture_claimed.py` 的注释写着「`work/live_capture.txt`
  真机验收每轮刷新」，但**没有任何脚本写过它** ⇒ ㉑ 只能退到"无法验证"。
  现在 ⑧ 每轮从宿主 `files/kdkit_capture.txt` 拉一份、跑 `--capture` 校验；
  2026-11-29 实测 556 行、未认领 0 行。
* ⑤ 另外修了两处门禁输入问题：`uiautomator dump` 只读一次会赶在 Compose 首帧前
  （改成最多 4 次重试，但**只在「已启用」词根都没出现时**重试 —— 词根在、数字不在
  仍然立刻判红）；宿主 ANR 弹窗会盖住设置页（现在按无障碍树里的「Wait」按钮
  坐标关掉它，而不是点固定像素；点「Wait」不点「Close app」，避免丢抓取）。

### 6.2 迁移后发现的三个真缺陷（都已修）

迁移本身只是"换入口 + 换配置通道"，但真机一跑就暴露出三处**旧代码一直在假装成功**的地方：

| 缺陷 | 症状 | 根因 | 修法 |
|---|---|---|---|
| `req_headers` 假 armed | `ReqHeaders armed (hooks=3)` 但 `hot features with no hooks: req_headers`，抓取里没有任何 `HDR` 行 | 三个钩子直接调 `Helpers.findAndHookMethod`，绕过 `Xp.hook` ⇒ 不进 `HookAudit`、不走 `HostMap` 改名候选，且无论成败都 `return 1` | 全部改走 `Xp.hook(..., gate = …)` |
| `Xp.hook` 把"0 条匹配"当成功 | 钩子数看着对，实际一个都没挂上 | 经典 API 找不到方法**抛异常**；`Helpers.findAndHookMethod` 返回的是**匹配条数**（0 = 没挂上），而 `Xp.hook` 只 catch 异常 | `val n = Helpers.findAndHook…; if (n <= 0) throw NoSuchMethodException(…)` |
| 健康卡冷启动永远"待检查" | 刚打开设置页显示「配置通道待检查」，几毫秒后才 `已镜像 42 项`，但界面不刷新 | 服务 binder 异步到达，健康卡首次组合就算完，没有订阅状态变化 | `KdConfigBridge.addStateListener/removeStateListener`（`CopyOnWriteArrayList` + 主线程派发），UI 侧 `healthTick` 订阅 |

`Xp.hook` 那条是**最深的一个**：它让"钩子数"这个指标失去意义 —— 只要类名对、方法名对但
重载一个都没匹配上，旧实现会安静地记一笔成功。现在 0 条即抛，`HookAudit` 的 `ok/failed`
才真的是"挂上/没挂上"。

## 7. 回退

- 只想退宿主版本：把 `HostVersion.BASELINE_VERSION_NAME/CODE` 改回 `7.11.0/1870`，
  `HostMap` 的 `VERSION_CODE_7112` 可以留着（多认一个码不会伤旧版）。
- 要退回经典模块：把 `KdEntry` 改回实现 `IXposedHookLoadPackage`、恢复
  `assets/xposed_init`、加回 `xposedminversion` 与 `xposedsharedprefs`、
  恢复 `KdConfigBridge` 的发布文件实现，并删掉 `service` 依赖。
  **不建议** —— 那正是 legacy 横幅的来源。
