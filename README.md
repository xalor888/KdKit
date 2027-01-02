# KdKit

快对 AI（`com.kuaiduizuoye.scan`）的去广告 / 界面清理增强模块。
支持 **LSPosed / Vector**、**Magisk / KernelSU Zygisk**、**LSPatch 免 root 内嵌** 三种运行方式。
当前版本 **2.0.8 (80)**，主基线快对 **7.14.2 (1930)**。

[![Release](https://img.shields.io/github/v/release/xalor888/KdKit?sort=semver)](https://github.com/xalor888/KdKit/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)](#兼容性)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

- **下载模块**：[本仓库 Releases](https://github.com/xalor888/KdKit/releases)（`KdKit-<版本>.apk` 普通包，`KdKit-zygisk-<版本>.zip` Zygisk 包）
- **LSPosed 官方仓库**：<https://github.com/Xposed-Modules-Repo/io.github.xalor888.kdkit> / <https://modules.lsposed.org/module/io.github.xalor888.kdkit>

| 模块设置页（内容与会员） | 下载的视频直接在相册 KdKit 里播放 |
|---|---|
| ![设置页](docs/screenshots/settings-content-2.0.8.png) | ![相册](docs/screenshots/video-album-2.0.8.png) |

## 它能做什么

共 **55 个功能**（分组见下），其中 **51 个热开关** 拨完约 1~2 秒生效，不用重开快对。
逐项开关、默认值和子选项见 [`module/README.md`](module/README.md)。

| 分组 | 项数 | 内容 |
|---|---|---|
| 去广告 | 8 | 开屏、横幅、页签、弹窗、信息流、广告 SDK、会员推广弹窗/卡片清理 |
| 内容与会员 | 13 | 会员标识、视频讲解（跳试看暂停/蒙层）、视频下载按钮、禁用视频悬浮窗、去水印、服务端弹窗、书籍高清/缩放/下载 |
| 省心开关 | 11 | 强制更新、首次引导、网址安全检测、退出守卫、模块设置入口、反调试绕过、截屏等 |
| 答题助手 | 1 | 口算 / 诗词 / 成语 / 单词 / 听力 PK 自动作答 |
| 诊断与抓取 | 22 | 排障观测项，默认全关 |

**几句实话**：
- **会员只改客户端显示**，不伪造票据、不改服务端鉴权。`视频讲解` 只能跳过本地试看暂停和蒙层——**非会员服务端通常只下发试看片源**（实测卡片 1:49，服务端只给约 37 秒试看流）。
- **视频讲解下载**：默认开，播放页右上角有原生「下载视频」按钮，点一下才存（自动下载子选项默认关）。下载后**无损转成标准 `.mp4`** 存进 `相册/Movies/KdKit`（`kdkit_<时间戳>.mp4`），可在相册直接播放。
- **去广告是真拦截**：在广告位读取与开屏控制器处拦掉，不是盖遮罩。若第三方登录（微信/QQ）受影响，单独关掉「广告 SDK」即可。

## 安装

前置：Android 8.0+；快对版本见[兼容性](#兼容性)。

### A. 有 root：LSPosed / Vector（推荐有框架用户）

1. 安装 `KdKit-<版本>.apk`（现代 libxposed 模块，需框架 API ≥ 102）。
2. 在框架里**启用 KdKit**，作用域勾选 **快对**（`com.kuaiduizuoye.scan`）。
3. **强行停止**快对再打开。
   - 也可以在 LSPosed / Vector 的模块仓库里添加自建索引：`https://xalor888.github.io/KdKit/repo.json`（CI 直发，更新最快）；官方索引更新通常滞后几小时到一天。

### B. 有 root：只要 Zygisk（不想装 LSPosed）

1. 下载并刷入 `KdKit-zygisk-<版本>.zip`：Magisk 开启内置 Zygisk（或用 ZygiskNext / ReZygisk，二选一）；KernelSU 需搭配 ZygiskNext / ReZygisk。仅提供 `arm64-v8a` loader。
2. 重启手机。loader 通过 LSPlant 跑完整 HookCore。
3. 改开关：**建议同时安装同版本 `KdKit-<版本>.apk`** 当设置界面用（不装则用默认配置）。细节见 [`docs/DEPLOY.md`](docs/DEPLOY.md) 第三节。

### C. 无 root：LSPatch 内嵌

把 KdKit 打进快对 APK 本地安装，不需要 root。

- **仓库只发纯模块包，不分发内嵌快对安装包**（内嵌包含快对代码且签名改变，只能自用，切勿外传或上传公开仓库）。
- 本地打包（准备官方原版快对 APK + JingMatrix LSPatch + `KdKit-<版本>.apk`）：

  ```bash
  module/scripts/pack_lspatch.sh -m KdKit-2.0.8.apk 快对原版.apk -o work/lspatch
  ```

- 签名改变意味着**登录续期、支付等服务端校验功能不保证**；升级模块或快对需重打。完整步骤见 [`docs/DEPLOY.md`](docs/DEPLOY.md) 第二节。
- 免 root 设置页：宿主「设置 → KdKit 模块设置」在**装了独立 KdKit 包时**打开真 `MainActivity`，纯单包没装独立包时用宿主内置设置页。双开 / 分身各用各的用户配置，互不串号。

> 老包名 `dev.xalor.kdkit`（1.5.1 及更早）已弃用，现为 `io.github.xalor888.kdkit`，升级需先卸旧版。

## 兼容性

版本对不上时模块只警告、能装的钩子照装，不会直接罢工；可在「关于」里复制诊断信息反馈。

| 状态 | 版本（versionCode） |
|---|---|
| **主基线（实测）** | **7.14.2 (1930)** |
| 兼容集（正式版） | 7.14.0 (1920)、7.13.2 (1910)、7.13.0 (1900)、7.12.0 (1890)、7.11.2 (1880)、7.11.0 (1870) |
| 兼容集（含内测线） | 7.10.2 (1860)、7.10.0 (1850)、7.9.0 (1840)、6.24.13 (1925)（与 7.14.2 smali 相同）、6.21.11 (1865) |

## 常见问题

**设置改了快对没反应？**
先看设置页概览顶部状态卡。热开关等 2 秒；内置配置模式下宿主在后台被系统冻结时会暂停拉取，切回快对前台几秒即同步。冷开关需在系统设置里对快对点「强行停止」再打开（划掉最近任务不算）。

**下载的视频在哪？以前下的 `.ts` 怎么找？**
都在 `内部存储/Movies/KdKit/`。2.0.8 起存标准 `.mp4`，相册里搜 `KdKit` 相册即可。2.0.7 及更早存的是 `.ts`，`MediaStore` 读不出它的时长宽高所以相册不显示——用文件管理进该目录，用 VLC / MX Player 播放，或删掉重下。

**快对异常 / 页面打不开？**
在设置页点「全部关闭」确认是否为模块引起，再分批开启定位；「诊断与抓取」里的项普通使用不要开。若个别网页（如 PK 页）被空白页拦截，检查「网址安全检测」是否开启（开启=跳过快对自身的误判拦截）。

**「反调试绕过」是干什么的？会不会误伤？**
快对内置快手 Weapon、穿山甲等风控 SDK 会查 root / Xposed / 文件 / 包名。本功能在框架层按敏感标记把这些探测的答案改干净（仅命中 `kdkit`、`xposed`、`magisk` 等标记的输入才改，普通文件透传；模块自身线程也已豁免）。默认开；若怀疑某项影响宿主，可在其子选项「反检测覆盖面」里关掉对应向量做二分定位。

**会被封号吗？**
模块不改请求签名、不伪造付费状态，风险主要来自客户端界面/行为变化。自行承担使用风险。

## 更新记录

**2.0.8**：下载的视频无损转为标准 `.mp4` 写入 `Movies/KdKit`（修 `.ts` 被相册过滤找不到的问题）并补 B 帧 `ctts` 时间表；修自家 `AntiDetect` 把下载缓存名 `kdkit_*` 误报为不存在导致回退的问题。

**2.0.7**：设置入口优先直达真模块设置页（绕过宿主吞 `ActivityNotFoundException` 的重写）；内置模式宿主轮询 Provider 同步配置且不再拉主空间快对；视频下载改抓 `BaseVideoView.setUrl` 并加原生「下载视频」按钮；新增「禁用视频悬浮窗」并修 `GATE2_JS` 吞 `pause()` 的问题；文案与 Zygisk 构建缓存修正。

更早版本的完整历史记录见 [GitHub Releases](https://github.com/xalor888/KdKit/releases)。

<details>
<summary>给开发者：工程规模、构建与目录结构</summary>

| 项 | 说明 |
|---|---|
| 钩子校验 | 对着 7.14.2 解包树校验：234 条钩子目标、188 条钩子签名（234/234 解析成功，187 签名吻合 / 0 不符 / 1 静态无法判定） |
| 功能注册 | `FeatureRegistry.all` 是唯一事实源，共 55 项 |
| 逆向工具链 | `kit/python/` 下 29 个模块，配 `kit/scripts/` 下 136 个 python 工具 + 13 个 shell 脚本 |

构建（JDK 21 推荐，17–21 亦可）：

```bash
cd module
./gw --offline assembleRelease          # 普通模块 APK（供 LSPosed/Vector/LSPatch）
./gw --offline testDebugUnitTest         # JVM 单元测试
# Zygisk 包：先加 -Pkdkit.zygiskApi=true 构建，再跑 scripts/make_zygisk_zip.sh，最后重跑一次普通构建防缓存串包
```

目录速览：

```
module/   模块本体（Kotlin + Compose / Mochi UI + libxposed + Zygisk loader）
  app/src/main/java/dev/xalor/kdkit/  features/ 功能实现、hook/ 钩子封装、ui/ 设置页、config/ 配置通道
kit/      Python 逆向与校验工具链（签名复算、HostMap、钩子静态门禁）
docs/     部署指南、上架材料与截图
```

详细文档：[`module/README.md`](module/README.md)（55 项功能表与验证等级）、[`docs/DEPLOY.md`](docs/DEPLOY.md)（三种部署排障）、[`module/PARADIGM.md`](module/PARADIGM.md)（钩子范式）、[`docs/lsposed-submission.md`](docs/lsposed-submission.md)（官方仓库上架流程）。

</details>

## 免责声明与 License

本项目用于学习 Android 应用结构与 Xposed 模块工程实践，仅供在自己拥有或获授权的设备上使用，后果自负。仓库不含快对安装包，模块构建产物也不含快对代码。

[MIT](LICENSE) © 2026-2027 xalor
