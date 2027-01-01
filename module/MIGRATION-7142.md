# 适配快对 7.14.2 / 1930（2.0.6）

> 目标包：`work/apk_7142/com.kuaiduizuoye.scan-7.14.2.apk`（来自 `~/Downloads/快对AI_7.14.2.apk`）
> 50,499,226 B，sha256 `4c0bde7e7ac0932f106cb69de5154a743e344659d3e932770655ba8332f7bfce`；
> 包名 `com.kuaiduizuoye.scan`，versionName **7.14.2**，versionCode **1930**，arm64-v8a。
> 解包树：`work/apktool_out_7142`（60,632 个 smali）。对照树：`work/apktool_out_7140`（7.14.0/1920，61,049 个 smali）、
> `work/apktool_out_beta_1226`（6.24.13/1925，60,632 个 smali）。

## 结论：复用第六套映射（BETA62413），不新增映射列

- 逐文件计算 sha256：`work/apktool_out_7142` 与 `work/apktool_out_beta_1226` 的 **60,632 个 smali 相对路径全部一致、内容全部逐字节一致**（同路径 60,632 / 内容不同 0）。
- 整棵解包树 `diff -rq` 只有 7 个文件不同：`AndroidManifest.xml` / `apktool.yml` / `assets/channel` / `original/AndroidManifest.xml` / `original/META-INF/{KUAIWENZ.RSA,KUAIWENZ.SF,MANIFEST.MF}`。
  - AndroidManifest 用 XML 解析后按 798 个节点的 tag/属性/文本比对：**0 处语义差异**（仅 apktool 输出格式不同）。
  - `assets/channel`：`huidu` → `xiaomi`；`apktool.yml` 的 versionCode/Name：1925/6.24.13 → 1930/7.14.2；其余签名文件属于重签。
- 因此 7.14.2/1930 与 6.24.13/1925 的 R8 名表完全相同：`HostMap.detect()` 把 `1930` 判到 `HostSide.BETA62413`（第六套映射，41 条逻辑目标、方法名平移均已验证），没有新 `v7142` 列。
- 与 7.14.0/1920（第五套映射）相比，7.14.2 的类名回到第六套（例如 `gg.a` / `tf.f` / `xj.f` / `kf.u0` / `sp.a` / `gg.g` / `ah.s` / `hy.l`），所以**不能**继续按 7.14.0 的 `SEVEN140` 名字钩。

## 本轮代码改动

| 文件 | 改动 |
|---|---|
| `module/app/src/main/java/dev/xalor/kdkit/HostMap.kt` | 新增 `VERSION_CODE_7142 = 1930L`；`detect()` 把 1930 与 1925 一起返回 `HostSide.BETA62413`；注释登记 1930 复用第六套映射 |
| `module/app/src/main/java/dev/xalor/kdkit/HostVersion.kt` | 主基线升到 `7.14.2 / 1930`；`7.14.0/1920`、`6.24.13/1925` 保留在兼容集 |
| `kit/scripts/hook_vocab.py` | 新增 `VERSION_CODE_7142 = 1930`；`BETA62413_VERSION_CODES = (1925, 1930)` |
| `kit/scripts/hostmap_fingerprint.py` | `side_for(1930)` → `BETA62413` |
| `module/app/src/test/java/dev/xalor/kdkit/HostMapFingerprintTest.kt` | 新增 1930 断言：与 1925 同落 `BETA62413` 侧、同一组类名与方法名平移 |
| `module/scripts/verify.sh` | 默认解包树改为 `work/apktool_out_7142`；注释说明旧树回退方式 |
| `module/app/build.gradle.kts` | versionCode 77 → 78，versionName 2.0.5 → 2.0.6 |

## 静态门禁（`work/apktool_out_7142`）

```bash
python3 kit/scripts/hostmap_fingerprint.py --verify-kotlin work/apktool_out_7142
# [fp] kotlin-vs-tree side=BETA62413: 41 entries, 0 mismatched, 0 missing
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7142 --no-callers
# [check] 233/233 resolved
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7142 --quiet
# [sig] 187 hooks: 186 签名吻合 / 0 不符 / 1 无法静态判定
python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7142 --quiet
# [callers] 187 个目标：182 有外部调用 / 0 无调用方 / 0 仅自调用 / 5 已登记死代码
```

（1 条无法静态判定是 `mask.d.<init>` 构造器签名，与 7.14.0 / 6.24.13 相同，不是本轮新增。）

## 同步修复：免 root 设置页一会内置、一会跳独立模块，双开独立无效（2.0.6）

### 现象与根因

1. 2.0.4 的 `SettingsEntry.openFrom()` 以「独立 KdKit 应用是否安装」选路径：探针命中就 `startActivity` 拉起独立模块，探针失败才弹 `InAppSettings`。同一台免 root 设备上装没装独立模块、包可见性/Provider 探针是否成功，会让同一入口在「内置设置页」与「独立模块」之间来回切。
2. 独立模块应用（`io.github.xalor888.kdkit`）属于另一个 uid；免 root 内置模式没有框架守护进程，它只能把开关塞进 Intent 拉起 `com.kuaiduizuoye.scan/.AliasActivityDefault`。双开 / 应用分身开启「数据独立」时，独立模块应用拉起的是**另一个用户/实例**的快对（或主实例），写不到当前双开实例的数据目录；对当前实例毫无作用。

### 2.0.6 修法

- 新增 `config/ConfigMode.kt`：`ConfigChannel.EMBEDDED_LOCAL`（LSPatch 内嵌 / Zygisk —— 无框架守护进程）与 `ConfigChannel.FRAMEWORK_REMOTE`（LSPosed / Vector —— 框架 remote prefs）。
- `KdConfigBridge.installHostReader()` 按 `Hooks.iface.frameworkName` 判定通道：`LSPatch` / `KdKit Zygisk` / 空名 → `EMBEDDED_LOCAL`；框架模式下 remote prefs 非 null 就安装远程 reader（**空表也装**，修掉 root 首次启动无配置时永久退回本地 prefs 的问题）；remote 取不到时回退本地。
- `SettingsEntry.openFrom()`：`EMBEDDED_LOCAL` 时**固定**先弹宿主内 `InAppSettings`，不再探测/跳转独立模块应用（只有内页弹不出来才最后兜底）；只有 `FRAMEWORK_REMOTE` 才走「独立设置应用优先，未装回退内置页」。
- `InAppSettings` 写开关改走 `KdConfigBridge.writeValues()`：
  - `EMBEDDED_LOCAL` → `KdConfigPush.setValuesInHost(Activity Context)` 写**当前宿主实例**自己的 `SharedPreferences("kdkit_host")` + 同步内存 reader（`ConfigReceiver` 冷启动热读同一份）；双开/分身各写各的数据目录；
  - `FRAMEWORK_REMOTE` → 直接写框架 remote prefs；
  - 写失败时回滚 CheckBox 勾选状态并记日志，不再假装成功。
- 新增 `module/app/src/test/java/dev/xalor/kdkit/ConfigModeTest.kt`：LSPatch / Zygisk / 空名 → 内置本地且 `preferInApp=true`；LSPosed / Vector → 远程通道且 `preferInApp=false`。

## 构建与验证

- 单测：`ConfigModeTest`、`HostMapFingerprintTest` 通过（Gradle `testDebugUnitTest`）。
- 发布构建：`work/deliver_2.0.6/KdKit-2.0.6.apk`（17 MB，versionCode 78 / versionName 2.0.6，sha256 `ac4ddbc0fb86cb388f0b23054eb649984bf2f433f404fe040c9cc4adf9bed544`）。
- LSPatch 内嵌测试包：`work/deliver_2.0.6/快对AI_7.14.2-免root内嵌.apk`（sha256 `22c4ff2fb3d182bb121b3429fb959084a325891ecce5c407cd641409c03173dd`）。
- 静态门禁结论见上。

### 真机/模拟器复验（免 root，`emulator-5556` / AVD `kd3`，Android 16 / SDK 36，无 Magisk）

- 安装 LSPatch 内嵌的 7.14.2 宿主 + 独立 `KdKit-2.0.6.apk`（两者同在，专门验证不会被独立模块截走）。
- 冷启动：
  `module loaded (api=102, framework=LSPatch 1.2)`；
  `HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0`；
  `[KdKit] config channel=EMBEDDED_LOCAL (framework=LSPatch)`；
  `host com.kuaiduizuoye.scan 7.14.2 (1930) sdk=36`；
  `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`。
- 设置页注入行出现；点击「KdKit 模块设置」时日志为
  `SettingsEntry: embedded config channel -> in-app settings` +
  `KdKitSettings: 内置设置页已弹出（原生 View）`，顶层窗口仍是
  `com.kuaiduizuoye.scan/.hybrid.pages.web.CommonCacheHybridActivity`（未跳 `io.github.xalor888.kdkit`）。
- 内置页把「开屏广告」关掉：日志 `[KdKit] host config set: 1 key(s)` + `KdKitSettings: rm_splash -> false` +
  `HookCore gates: hot=50 effective-on=19 effective-off=31`；`su 0 cat` 读到宿主自己的
  `shared_prefs/kdkit_host.xml` 含 `<boolean name="rm_splash" value="false" />`。
- `am force-stop` 冷重启：`config loaded from host prefs: 1 key(s)`，gates 保持 `effective-on=19`。
- 原始证据与截图：`evidence/noroot-2.0.6/`。

## 已知边界

- 7.14.2 与 6.24.13 的 smali 完全一致，因此本轮没有新增行为差异分析；业务功能端到端沿用 7.14.0/6.24.13 的验证（见 `evidence/hostmap-7140/` 与 `evidence/noroot-2.0.5/`）。
- 独立 KdKit 设置应用仍然保留给 LSPosed / Vector 的框架远程通道；免 root 内置模式下它不再被设置入口使用。
- 未在 OEM 双开（如 HyperOS 应用双开 / 数据独立分身）真机上实测；本机验证覆盖了「内置页写当前宿主实例 prefs 并冷启保持」与「已装独立模块仍固定内置页」，代码路径对每个实例使用各自的 Activity Context 数据目录。
