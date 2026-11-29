# 提交到 LSPosed 官方模块仓库（Xposed-Modules-Repo）

## 〇、当前状态（2026-11-29）

| 步骤 | 状态 |
|---|---|
| submission issue | [#2841](https://github.com/Xposed-Modules-Repo/submission/issues/2841) 已开，机器人 25s 内打 `approved` 并关闭 |
| 官方仓库 | `Xposed-Modules-Repo/io.github.xalor888.kdkit` 已创建 |
| maintainer 邀请 | 已接受（`permission=write`, `role=maintain`） |
| release | [`17-1.5.4`](https://github.com/Xposed-Modules-Repo/io.github.xalor888.kdkit/releases/tag/17-1.5.4)（Latest），资产 `KdKit-1.5.4.apk`（13,817,621 B）+ `.sha256` |
| APK 下载校验 | SHA-256 `fa2ff1f0…1a4f`（下载回来与本地产物、设备已装包三者逐字节一致）；线上包过 `check_modern_apk.sh` |
| 仓库 description | **已填**：`KdKit — 快对（com.kuaiduizuoye.scan）的 LSPosed / Vector 增强模块：去广告、清理会员推销、Material 3 界面与液态玻璃`。⚠️ 文案里的 “Material 3 / 液态玻璃” 已过时，需网页手动改成 MIUIX（机器人 token 改不了仓库设置） |
| 仓库 README | 已用 `gh api .../contents/README.md -X PUT` 更新为 1.5.4 + MIUIX 说明（commit `3036f54`） |
| 出现在 modules.lsposed.org | **已收录**：<https://modules.lsposed.org/module/io.github.xalor888.kdkit> 从 404 变为 200（审核已过，不用再提 submission）。页面当前快照仍是 `1.5.3` + 旧 README，等下一轮抓取 |

**一句话结论**：官方仓库、release、审核、Description、索引收录都已完成，`1.5.4` 已是
`Xposed-Modules-Repo/io.github.xalor888.kdkit` 的 Latest，模块页也能搜到。只剩两件收尾：
等 `modules.lsposed.org` 的页面快照刷到 1.5.4，以及把仓库 Description 里过时的
“Material 3 / 液态玻璃”改成 MIUIX（只有网页能改）。

> **1.5.3 修的是真实对局页的 WebView 注入。** 宿主 `com.zuoyebang.common.web.WebView`
> 是包着真 WebView 的 `FrameLayout` 包装类，旧代码把 `onPageFinished` 的 args[0]
> 强转成 `android.webkit.WebView` 得到 null，于是 PK 首页能注入、`pk-room.html`
> 只留 nav_log、`__kdkit` 永远 undefined，听力 PK 0/10。现在按字段类型递归取真
> WebView，并且只有 `onPageFinished`（`settled=true`）才占去重名额。真机验证：
> `questionType=205` 听力对局 10/10 全自动。
>
> **1.5.2 修的是 legacy 横幅本身。** 1.5.1 已经是现代 libxposed 模块，但源码里还留着
> `xposedmodule` / `xposeddescription` / `xposedscope` 三条 classic 元数据；1.5.2 把
> **全部** classic 元数据删干净，并新增产物门禁 `㉴`（`module/scripts/check_modern_apk.sh`）
> 直接读打出来的 APK 断言：无 `xposedminversion` / `xposedsharedprefs` / `assets/xposed_init`，
> 有 `META-INF/xposed/*` 三件套，`targetApiVersion ≥ 101`，`XposedProvider` exported。
> 光看源码看不见这一类回归 —— 依赖 AAR 的 manifest merge 就能把它带回来。

**为什么 description 只能你去设：** 机器人给自己的 token 只有 org 的 repo 创建权限，
maintainer 角色改不了仓库设置；`gh repo edit` / GraphQL `updateRepository` 实测都是
`404` / `FORBIDDEN`。唯一可靠路径是网页：

<https://github.com/Xposed-Modules-Repo/io.github.xalor888.kdkit/settings>

把 **Description** 填成 `KdKit`（这就是模块在管理器里显示的名字），保存即可。

> 说明：仓库里的 `docs/repo.json` / `docs/modules.json` 是**自建仓库**，
> 谁都能在 LSPosed 里手动填 `https://xalor888.github.io/KdKit/repo.json` 添加，
> **不需要审核**。而「官方模块库」（`modules.lsposed.org`，在 LSPosed 管理器里默认
> 就能搜到的那个列表）**要审核**，流程如下。

## 一、官方仓库的硬性要求

来源：<https://github.com/Xposed-Modules-Repo> 的 README

| 要求 | 我们是否满足 |
|---|---|
| 仓库名 = 模块包名 | `io.github.xalor888.kdkit` ✅ |
| 仓库必须有非空 description，作为模块显示名 | 已填（文案待改 MIUIX）✅ |
| 至少一个**有效 release** | `17-1.5.4` ✅ |
| release 的 tag 必须是 `VersionCode-VersionName` | `17-1.5.4` ✅ |
| release 里至少一个 `.apk` 资产 | ✅ `KdKit-1.5.4.apk` |

### 包名必须能被机器人验证

官方机器人的判据（`Xposed-Modules-Repo/submission` 的 `bot.ts` / `sub_index.ts`）只有两条：

```ts
if (title.startsWith('io.github.')) {
  if (checkPages(title, username) || await checkOrg(token, title, username)) approve()
} else if (await checkTxt(title, username)) approve()
else closeInvalid()
```

* `io.github.<GitHub 用户名>.*`：直接过，**不需要域名**；
* 其它包名：解析根域并查 TXT `lsposed-modules-repo-verification=<GitHub 用户名>`。

原来的 `dev.xalor.kdkit` 会解析到根域 `xalor.dev`，而该域未注册（RDAP 404、无 NS），
所以**必被 bot 判 invalid**。现在把安装包名改成 `io.github.xalor888.kdkit` 即可通过。

> **只改了 `applicationId`。** Kotlin 包名、入口类仍是 `dev.xalor.kdkit.KdEntry`
> （`META-INF/xposed/java_init.list`）；provider authority 由 libxposed 的 `service` AAR
> 按 `applicationId` 合并生成，现在是 `io.github.xalor888.kdkit.XposedService`。
> libxposed 按清单里的类名加载，两者不必相同。
>
> 代价：老用户装过 `dev.xalor.kdkit` 的话，新包会作为**第二个应用**安装（签名相同但包名不同，
> 不会覆盖升级），需要先卸载旧包；模块开关也要在新包里重新设一遍。

## 二、提交入口

1. 打开 <https://modules.lsposed.org/submission>
2. 选 **Submit a new package**，它会预填一个 issue 到
   <https://github.com/Xposed-Modules-Repo/submission>
3. 填的内容（可直接复制）：

```
Package name: io.github.xalor888.kdkit
Module name: KdKit
Description: 快对（com.kuaiduizuoye.scan）的去广告 / 界面 / 稳定性增强模块：
             去掉开屏、横幅、页签、弹窗、信息流与会员推销，统一 Material 3 界面
Source code: https://github.com/xalor888/KdKit
License: MIT
```

4. 提交后**等人工/机器人审核**（这一步我做不了，只能你去点，而且必须用你的 GitHub 账号）。

## 三、审核通过后

机器人会在 `Xposed-Modules-Repo` 组织下建一个 `io.github.xalor888.kdkit` 仓库，
并给 `xalor888` 发 maintainer 邀请。**先接受邀请**，否则后续 push / release 全 403：

```bash
gh api user/repository_invitations                       # 拿到 id
gh api -X PATCH /user/repository_invitations/<id>
```

然后在**网页**里把仓库 description 填成 `KdKit`（这是模块显示名；bot 自己的 token
没有改 description 的权限，`gh repo edit` 用个人 token 可以，网页最稳）。

之后**发版要发到那个仓库**（不是个人仓库），tag 用 `版本号-版本名`：

```bash
gh release create 16-1.5.3 \
  work/KdKit-1.5.3.apk work/KdKit-1.5.3.apk.sha256 \
  --repo Xposed-Modules-Repo/io.github.xalor888.kdkit \
  --title "1.5.3" --notes "…"
```

机器人会读 release 的 tag 与 APK 资产来更新模块详情页。
**注意**：只改 release 资产不会触发机器人，必须动 release 本身（改标题/说明都行）。

仓库的 `.github/workflows/release.yml` 同时接受 `v*` 与 `<versionCode>-<versionName>`
两种 tag；后者从 tag 解析版本号，并生成 `KdKit-<versionName>.apk` 资产，与
`docs/modules.json` 的 `releaseUrl` 一致。

签名验证之后、改资产名之前，CI 还会跑一次
`module/scripts/check_modern_apk.sh module/app/build/outputs/apk/release/app-release.apk`。
只验签名挡不住 legacy 横幅：`xposedminversion` 可能由依赖的 manifest merge 带进最终 APK，
而源码里一条都没有 —— 这一步只读产物，是发版链上最后一道现代模块断言。

自建索引（`https://xalor888.github.io/KdKit/repo.json`）默认把 `releaseUrl` 指向个人仓库；
如果 APK 只发在官方仓库，把仓库变量 `KD_RELEASE_BASE` 设成
`https://github.com/Xposed-Modules-Repo/io.github.xalor888.kdkit/releases/download`，
或本地生成时加同名的 `--release-base` 参数。

## 四、为什么必须写 `META-INF/xposed/*`（现代模块）

本模块是**现代 libxposed 模块**：入口 `dev.xalor.kdkit.KdEntry` 继承
`io.github.libxposed.api.XposedModule`，靠 `META-INF/xposed/java_init.list` 声明入口，
元数据在 `META-INF/xposed/module.prop`（`minApiVersion=102,targetApiVersion=102`），
作用域在 `META-INF/xposed/scope.list`（`com.kuaiduizuoye.scan`）。

**为什么不能留 `assets/xposed_init` / `xposedminversion`：**

* LSPosed 的 `ModuleUtil.isLegacyModule()` 只看 APK 里有没有 `xposedminversion` 这条
  meta-data。留一个，管理器就给模块打上「此模块使用了已废弃且即将移除的功能」的横幅，
  哪怕 APK 里同时有现代入口。
* 框架守护进程 `FileSystem.loadModule()` 的判定顺序是 `targetApiVersion >= 101` ⇒ 现代，
  否则才看 `assets/xposed_init`。所以 `targetApiVersion` 必须 ≥ 101（我们用 102）。
* 管理器另有一条 `modules_api_behind` 判定：`XposedApi.brokenSince(module.apiVersion, api)`，
  `apiVersion` 取的就是 `targetApiVersion`。102 等于两个框架当前的 `LIB_API`，不触发。

**配置通道也一并现代化：** 不再声明 `xposedsharedprefs`、不再读写
`/data/misc/<uuid>/prefs/…` 发布文件。宿主侧用
`XposedInterface.getRemotePreferences("kdkit")`，设置侧用
`XposedServiceHelper` → `XposedService.getRemotePreferences("kdkit").edit()`，
两端操作的是框架自己持有的同一份 key-value。这也顺带消掉了旧方案的 chmod 644 /
mtime 看门狗那一整套脆弱逻辑。

**产物断言（每次发版都要过）：**

```bash
bash module/scripts/check_modern_apk.sh                                    # 退 0 才算过
bash module/scripts/check_modern_apk.sh work/KdKit-<旧版>.apk              # 反证：旧包必须判红
```

这条门禁（`verify.sh` 里的 `㉴`）把下面几件事一次断言完，省得每次手敲：

* manifest 里没有 `xposedminversion`（legacy 横幅的唯一判据）与 `xposedsharedprefs`；
  另外四条 classic 元数据（`xposedmodule` / `xposeddescription` / `xposedscope`）也已从源码删除，
  现代身份只由 `META-INF/xposed/*` + `android:description` 提供；
* `META-INF/xposed/{java_init.list,module.prop,scope.list}` 三件套齐全，且没有 `assets/xposed_init`；
* `targetApiVersion ≥ 101` 且与 `minApiVersion` 一致（当前都是 102）；
* `libxposed.service.XposedProvider` 存在且 `exported=true`（设置侧写远程配置的通道）。
