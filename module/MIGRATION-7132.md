# 适配快对 7.13.2 / 1910

> 目标包：`com.kuaiduizuoye.scan` 7.13.2 / versionCode **1910**（arm64，50,517,502 B，
> sha256 `111b711f1f9d79ee734e8173b9cb48c130ea178652aa1884c3ab474a9576b987`）。
> 解包树：`work/apktool_out_7132`。对照树：`work/apktool_out_7130`（7.13.0 / 1900）。
> 逐项证据：`work/reverse7132/REPORT-7132.md`。

## 结论

**7.13.2 与 7.13.0 是同一份代码。** 60,413 个 smali 文件逐字节相同，`assets` 97 个文件、
`res` 5,176 个、`lib/arm64-v8a` 34 个 `.so`、`AndroidManifest.xml` 零差异。全 APK 只变了
三处：`versionName` 7.13.0 → 7.13.2、`versionCode` 1900 → 1910、签名块。

所以这次不改任何映射，只补版本号判定：

| 文件 | 改动 |
|---|---|
| `HostMap.kt` | 新增 `VERSION_CODE_7132 = 1910L`；`detect()` 的 `when` 加上它，落 `HostSide.SEVEN130`（与 1900 共用第四套映射） |
| `HostVersion.kt` | 主基线 `BASELINE_VERSION_NAME/CODE` 改为 `7.13.2` / `1910`；`COMPATIBLE_VERSIONS` 加 `7.13.0/1900` |
| `kit/scripts/hook_vocab.py` | `VERSION_CODE_7132 = 1910`，`SEVEN130_VERSION_CODES` 加入它 |
| `kit/scripts/hostmap_fingerprint.py` | `side_for(1910)` → `SEVEN130` |
| `module/scripts/verify.sh` | 默认 `KD_APK_TREE` 指向 `work/apktool_out_7132` |

**不改会怎样**：`HostMap.detect()` 只认到 1900，1910 掉进 `code > 0 → HostSide.LEGACY`
分支，`candidates()` 去试 7.10.2 的基线短名。14 条宿主角里 6 条不存在、8 条指向别的类
（0/14 可用）。`Xp.hook` 的指纹校验会拦住错类，所以是干净失败，不是钩错——但功能全灭。

## 改前 / 改后

| 项 | 改前 | 改后 |
|---|---|---|
| `check_hook_targets.py --smali work/apktool_out_7132` | 无法解析（按 1860 基线短名查） | **219/219 resolved**，DEAD 0 |
| 真机冷启动（7.13.2，Vector 2.2） | `HostMap side=LEGACY`，钩子失败 | `HostMap side=SEVEN130 ... ok=37 mismatch=0 missing=0`，`HookCore audit: ready 50/50 features, hooks 185 ok / 0 failed / 0 skipped` |

## 视频讲解面

零变化。`com.zybang.sdk.player.ui.component.mask.d` 的 `n(I)Z` 在 `:1924`、`m()V` 在
`:698`，同名同签名；`VideoExplainLayer.loadUrlVideo(String,Z)` 在 `:1815`；
H5 `kd-result-main` 解压后逐字节相同，`videoTrysee` / `freePercent` / `maskUrl` /
`platformRTCVideo` 四词仍在第 14746 行。

## 拍搜实名门

不是原生实名 SDK。整棵 smali 一个中文字符都没有。门是 H5 的 `check-parent`
（`kd-result-main:14741` / `:14735`）→ `ParentAuthActivity` 与三个 `ParentMode*Action` 桥：
`app_kdzy_parent_model_current_mode`、`kdzyParentModelSetNewSwitch`、
`kdzyParentModelStudentComfirmDialog`。读侧数据是 `zl.b.f()` 的 `ParentCtrlData`
（`picsearch` / `correctsearch` / `book` / `aiwriting` 四个 int）。
