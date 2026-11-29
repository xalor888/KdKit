# MIGRATION-7110 — 把 KdKit 基线从 7.10.2 迁到 7.11.0

> 2026-11-23 · 正式包 7.11.0 / 1870（arm64，官方证书）· 内测 6.21.11 / 1865 保持兼容。
>
> **关于 `rename_match.json` 里 4295 NEW / 3216 GONE 的读法**：这是 R8 **整表洗牌**的产物，
> 不是 7500 个真实的类增删。门禁 ㉱ 要求逐条有出处，但逐条抄这 7500 行既没人读、又会把
> 真正需要关注的变化埋掉。本文件因此用一行机器可核对的声明代替逐条列举（见下），
> 声明里的数字必须与 JSON 实际计数一致，门禁会核对；`RENAME` 741 条同理不逐条列。
>
> 判断"哪些变化真的重要"仍然靠第 4 节那两道门（钩子目标 156/156、签名 124/124）
> 与第 6 节的接口面 diff（路径前缀 0 增 0 减、桥动作 +1）。

<!-- vdoc-bulk: work/reverse7110/rename_match.json NEW=4295 GONE=3216
     reason=7.10.2→7.11.0 是整表 R8 洗牌（同侧重排），NEW/GONE 绝大多数是同一类换短名；
     产品相关的真实变化见 §4 门禁与 §6 接口面 diff -->

## 1. 一句话结论

7.11.0 的 R8 映射**不是** 7.10.2 的延续，而是和 6.21.11 同一侧。因此本次迁移不是“逐个改类名”，而是：

- 把 `HostMap` 的“新侧”判定从 `versionCode == 1865` 扩展到 `1865 或 1870`；
- 把 `HostVersion` 的主基线改成 `7.11.0 / 1870`，7.10.2 / 7.10.0 / 7.9.0 继续放在兼容集合里；
- 清掉适配期临时探针，保留产品自身的 `fh.y.L` + `sm.z2.k` 两条强制更新钩子。

## 2. 改了哪些文件

| 文件 | 改动 |
|---|---|
| `HostMap.kt` | 新增 `VERSION_CODE_7110 = 1870`；`is1865()` 对 1865/1870 都返回 true；`describe()` 的 side 标成 `7110` |
| `HostVersion.kt` | `BASELINE_VERSION_NAME/CODE = 7.11.0/1870`；兼容集合加入 `7.10.2/1860`、`7.11.0/1870` |
| `SkipForceUpdate.kt` | 删除 `sk.c`、`sk.c$a`、`SettingWebAction.checkNewVersion/onAction` 临时探针；保留 `hh.y` 逻辑名 `L`（运行时→`fh.y.L`）和 `um.z2` 逻辑名 `k`（→`sm.z2.k`） |
| `hook_vocab.py` | `resolve_target()` 对 1870 也解析到新侧；门禁与运行时的映射规则对齐 |
| `SettingsScreen.kt` | v1.6 起为 2 页 + MIUIX 悬浮底栏（5 分页液态玻璃是 v1.5 历史形态，见 `UI.md` §17） |
| `LiquidNavigation.kt` | 指示器改到内容层之前，避免白色高光盖住选中 tab 文字 |
| `LiquidGlassMaterial.kt` | 底栏不透明度/描边加强，保持纯色绘制 |
| `Health.kt` | libxposed 远程 prefs 路径不再误报“没有发布过配置” |
| `app/build.gradle.kts` | 版本 1.4.3 (12) → **1.5.1 (14)**（见下；1.5.1 是性能/UI 修补，不改宿主映射） |

## 3. 为什么 1870 能用 1865 的名字

14 个 HostMap 类逐条验证：

| id | 7.10.2 | 7.11.0 / 6.21.11 | 锚点 |
|---|---|---|---|
| ads.splash | `dj.a` | `bj.a` | `win*` 方法/字段同形 |
| ads.slot | `di.a` | `bi.a` | `d(I)` 返回 `InitAdConfig$ListItem$AdlistItem` 等 |
| ads.popup.showArg | `fh.a` | `dh.a` | 3 个抽象方法同签名 |
| crypto | `vm.g` | `tm.g` | `RC4_DECRYPT_ERROR` / `updateKey()  key : ` |
| host.popwin | `hh.y` | `fh.y` | `winVIPBottom` 同在 :1520 |
| host.updateModel | `um.z2` | `sm.z2` | `k(CheckAppUpdate)` / `math-` |
| host.parentmode | `ul.b` | `sl.b` | 17 个方法 + `KdcoreUserSetParentMode` |
| host.pagehelper | `ps.f` | `ns.f` | `a(...)` + 3 个调用点 |
| host.pagehelper.cb | `ps.f$e` | `ns.f$e` | 同上 |
| host.bodyClass | `kl.a` | `il.a` | `HWRequest.getBody()[B` |
| host.antidetect | `dj.f` | `bj.f` | `TracerPid` 同在 :413 |
| host.vipGate | `aj.a` | `yi.a` | `p()` :2139 / `n()` :1800 |
| host.scanPage | `ov.l` | `mv.l` | 14 形参构造器 :286 |
| fastad.initArg | `yc.a` | `wc.a` | 2 个抽象方法 + 4 个 `init*` :242 |

## 4. 门禁结果（必须可复现）

```bash
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7110 \
  --json work/reverse7110/hook_targets_final.json
# -> 156/156 resolved（OK 83 / OK(platform) 43 / OK(load) 30）

python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7110 \
  --json work/reverse7110/hook_signatures_final.json
# -> 124/124 签名吻合，0 不符，0 无法判定

python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_6211 \
  --json work/reverse7110/beta_targets.json
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_6211 \
  --json work/reverse7110/beta_signatures.json
# -> 156/156、124/124
```

## 5. 真机步骤

```bash
adb -s emulator-5558 install -r work/versions/com.kuaiduizuoye.scan-7.11.0-1870-arm64-v8a.apk
adb -s emulator-5558 install -r module/app/build/outputs/apk/release/app-release.apk
adb -s emulator-5558 shell 'sh /data/adb/modules/zygisk_vector/cli modules enable io.github.xalor888.kdkit'
adb -s emulator-5558 shell 'sh /data/adb/modules/zygisk_vector/cli scope add io.github.xalor888.kdkit com.kuaiduizuoye.scan/0'
adb -s emulator-5558 shell 'am force-stop com.kuaiduizuoye.scan'
adb -s emulator-5558 shell 'am start -n com.kuaiduizuoye.scan/.AliasActivityDefault'
```

预期日志：

```text
[KdKit] host com.kuaiduizuoye.scan 7.11.0 (1870) sdk=36
[KdKit] hooked fh.y.L (from hh.y) [gate=skip_update]
[KdKit] hooked sm.z2.k (from um.z2) [gate=skip_update]
[KdKit] HookCore ready (42 features)
[KdKit] blocked ad slot read: di.a.d(501)
```

## 6. 回退

- 如果 7.11.0 出现未预期问题，把 `HostVersion.BASELINE_VERSION_NAME/CODE` 改回 7.10.2/1860，并**只**保留 `HostMap` 的 1865/1870 新侧判定不变；旧版仍能走基线侧。
- 如果误删了 `VERSION_CODE_7110`，7.11.0 会回落到基线类名，表现是 `HookCore ready` 但 `blocked ad slot` 等回调不出现；`hook_targets` 会立即红。

## 7. 临时探针的处置

适配期为了找“应用内更新到底走哪条 native 路径”，`SkipForceUpdate` 曾挂过：

- `sk.c$a.a` / `sk.c.g` / `sk.c.e`；
- `SettingWebAction.checkNewVersion` / `onAction`；
- `update_probe_trigger` 配置项。

7.11.0 里 `sk.c` 这一套已经不存在（`hook_signatures` 报 `MISSING-CLASS`）；它们不是产品功能。**已全部删除**，避免把“临时抓包代码”发进 release。保留的 `describeUpdate` 日志仍会在 `sm.z2.k` 回调里记录 `apkUrl/md5/vcname`，属于诊断信息，不会改变行为。

## 8. UI v1.5（历史；v1.6 已改为 MIUIX 原生）

> 2026-11-29 起改为：**2 页（概览 / 选项）+ MIUIX 悬浮胶囊底栏 + 顶部 6 分组 TabRow**，
> 全部组件与配色回到 `miuix` 官方默认（页面 `surface` / 卡片 `surfaceContainer`）。
> `LiquidBottomTabs`、`GlassCard`、`LiquidGlassMaterial` 已不再被设置页使用。
>
> 分组项数为 `7 / 5 / 7 / 1 / 1 / 22`；`anti_detect` 从 `diag` 移到 `ease` 并默认开启。
