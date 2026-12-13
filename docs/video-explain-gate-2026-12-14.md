# 视频讲解门禁 · 2026-12-14

目标 APK：`kuaiduizuoye-7.13.0`（versionName 7.13.0 / versionCode 1900）
静态树：`~/Documents/kdkit-apk/kuaiduizuoye-7.13.0/jadx-out/sources`（jadx）+ `/tmp/kd713full`（apktool smali）
H5：`assets/hybrid/preload/kd-result-main.825e30ba.cc7f3ce3`（brotli 解压后）

## 结论先说

1. **"看广告换完整讲解"**：原生侧**发奖路径还在**，但快对自己的默认实现把它**关死了** ——
   按钮永远不出现，请求函数是空方法。不是服务端下线。
2. **真正的门禁是客户端本地的**：原生播放器蒙层控制器按 `hasBuy` + `freePercent` 在
   10% 处暂停并盖会员层。这是本地布尔，钩掉即可放行；视频流本身仍是服务端下发的
   `outterplay.m3u8`，服务端若对整段流鉴权，客户端绕不过去（本轮未观察到整段鉴权）。
3. **H5 的结果页 `video-explain` 里那个「看广告，解析视频免费看」块是死代码**：
   `watchAdVideo` 与 `showRewardVideoBottomAd` 在整包里都**只有渲染处一次引用**，
   没有定义、没有在 props/computed 里声明 ⇒ 该分支永远走不到。
4. **Issue #4 AI 解题**：VIP 遮罩是客户端本地判定（`isLimitView && canUseAdvanceAIVipMask`），
   可以隐藏；但真正的解题内容是 `/kdchat/question/picsearchv2` 的流式响应，服务端按真实
   会员状态决定是否截断/报错。**客户端只能去掉遮罩，不能保证拿到完整答案。**

## A. 视频讲解容器

`com.kuaiduizuoye.scan.hd.VideoExplainLayer` 是 H5 容器，不是播放器：

| 行为 | 位置 |
|---|---|
| 加载页面并注入题目 | `VideoExplainLayer.java:272` `loadUrlVideo(String, boolean)` → `webView.loadUrl`，随后 `loadQuestionData()` |
| 注入方式 | `:257` `loadQuestionData()`：`pageFrom == 2 || 4` 走 `window.fePageInit(...)`，否则写 `window.questionData = ...` |
| `pageFrom` 取值 | `:83` / `:252` `isPicSearchPage()` = `pageFrom == 3 || pageFrom == 1`（拍搜类）；`:83` 的 `2 / 4` 是无法段/新结果页类。`1/3` 是拍搜页，`2/4` 是结果页两种形态（`fePageInit` 注入） |
| 折叠态点击 | `:138` 点击时 `evaluateJavascript("...window.playKdVipVideo()...")`，`:146` |

容器上没有 `isVip` / `hasUnlocked` 门；它只负责把服务端下发的视频 JSON 交给播放器。

## B. 播放器的本地门禁（7.13.0）

类：`com.zybang.sdk.player.ui.component.mask.d`（三棵树同名，7.10.2 → 7.13.0 未改名）

| 成员 | 行号 | 作用 |
|---|---|---|
| `n(int i11)` | `d.java:333` | 进度门：`hasBuy != 0` 直接放行；否则 `freePercent <= 0` 或 `i11 >= duration*freePercent` 时 `pause()` + `m()` 并返回 **true**（= 拦截） |
| `m()` | `d.java:188` | 把会员蒙层挂到播放器上 |
| `e()` | `d.java:231` | 激励视频入口：从视频 URL 的 `p` 参数取广告位 → `n30.b.requestVideoAd(...)` |
| `d$a` | `d.java:75-93` | 广告发奖回调：往 `getUnlockRewardMap()` 写入 `sid_tid_category → now`（1 小时有效） |
| `DownloadComponent.z()` | `DownloadComponent.java:745` | 读上面那张表，判断"刚看过广告" |
| `DownloadComponent.Y(true)` | `DownloadComponent.java:795` | 把 `hasBuy` 置 1 并撤掉蒙层 |

调用方语义：`BottomControlView.java:178`、`BottomSegmentControlView.java:172`、
`CompleteView.java:222` 都是 `!mask.n(pos)` ⇒ **返回 false = 不拦**。

`hasBuy` / `freePercent` 由 H5 算：`videoTrysee()` 里 `1 !== hasBuy ? 0.1 : 1`，
`hasBuy` 又来自 VIP 订单。**所以这是客户端本地门，不是服务端票据。**

### 发奖路径为什么没生效

`n30.b` 是播放器向宿主要"广告能力"的接口（`n30/b.java:36` `requestVideoAd`，
`:26` `isAbTestRewardAdEnable`）。7.13.0 的实现是 `cp/a.java`：

- `cp/a.java:133` `requestVideoAd(...)` → `n30.a.d(...)`
- `cp/a.java:90` `isAbTestRewardAdEnable()` → `n30.a.b(...)`
- `n30/a.java:14-16` `b()` 返回 **false**
- `n30/a.java:22-27` `d(...)` 是**空方法**

也就是说：**发奖表、1 小时窗口、`hasBuy=1` 全都在，但"播完广告"这个事件永远不会发生**。
`mask.d.m()` 里 `aVar.setAdBtnShow(z11)` 的 `z11` 因此恒 false ⇒ 会员蒙层上不出现"看广告"按钮。
这是客户端默认实现停用，不是服务端下线。

### H5 结果页的广告按钮

`kd-result-main` 的 `video-explain` 组件渲染里有：

```
showRewardVideoBottomAd ? <div class="bottom-ad-area reward-video" @click="watchAdVideo">
  ... 看广告，解析视频免费看 ...
```

但整包检索：`watchAdVideo` 出现 **1 次**（仅此处），`showRewardVideoBottomAd` 出现 **1 次**
（仅此处）；二者都不在 `props` / `data` / `computed` / `methods` 中 ⇒ 恒 `undefined`。
结论：**这块 UI 是死代码**，与原生侧的 `mask.d.e()` 一样，功能已被客户端停用。

## C. 相关 FeAction（7.13.0，名称含 video/ad/reward/unlock/privilege）

| FeAction | 类 | 说明 |
|---|---|---|
| `platformRTCVideo` | `com.kuaiduizuoye.scan.video.bridge.MultipleVideoAction` | 横屏播放器入口，JSON 直接反序列化成 `MultipleVideoBean` |
| `platformVerticalVideo` | `com.kuaiduizuoye.scan.video.bridge.PlatformVerticalVideoAction` | 竖屏播放器入口 |
| `vipPrivilege` | `com.kuaiduizuoye.scan.vip.bridge.VipQuestionPrivilegeAction` | 会员权益营销弹窗（`VipPrivilege.initDialog`），不放行任何内容 |
| `app_kdzy_vip_current_status` | `com.kuaiduizuoye.scan.vip.bridge.VipCurrentStatusWebAction` | 把 `ip.a.p()` 的布尔回给 H5 |
| `VIPwebVideoEncrypt` | `com.kuaiduizuoye.scan.vip.bridge.VipWebVideoEncryptAction` | 把 `realId=...` 加密成播放器 `videoInfo` 参数 |
| `vipVideoContentDecryption` | `com.kuaiduizuoye.scan.vip.bridge.VipVideoContentDecryption` | 调 `/viponline/...` 解密接口；服务端鉴权 |
| `vipVideoShow` | `com.kuaiduizuoye.scan.vip.bridge.*` | 悬浮视频显隐（H5 调用） |
| `setVipVideoCollapseState` | 同上 | 折叠态 |

激励视频 SDK 的 `onReward` 最终汇到 `vc.g.k0(...)`（`vc/g.java:71`）→
`com.homework.fastad.reward.a` → 各 adapter 回调。但**视频讲解不使用这条链**：
它走的是 `mask.d.e()` → `n30.b.requestVideoAd`，而后者在 7.13.0 是空实现。

## D. 服务端接口

- 播放：`GET /vipvideoui/video/outterplay.m3u8?videoInfo=...&tid=...&token=...`
  （H5 `initVideoUrl` 拼出；`videoInfo` 由 `VIPwebVideoEncrypt` 生成）
- 视频攻略/配置：`/vipsearch/video/tips`、`/vipsearch/search/vipinfo`
- AI 解题：`POST /kdchat/question/picsearchv2`（流式，`core_httpStreamRequest`），
  重连 `/kdchat/api/reconnect`

没有发现 `videoExplain` / `video_explain` 命名的 Retrofit 接口；视频讲解的数据全部
随结果页 `questionData` / `fePageInit` 下发。

## E. Issue #4：AI 解题

- 入口：结果页 `ai-question` 组件，请求 `/kdchat/question/picsearchv2`（`kd-result-main`）。
- 本地遮罩：`showVipAiMask = isLimitView && canUseAdvanceAIVipMask`；
  次数存 `localStorage["ai_solve_count"]`（按日重置），`frequency` 来自 AB
  `kdVIP_AISolve_0108New`。
- 服务端判定：流式响应里的 `errCode`（20 = 上限/拦截，其它 = 错误）会触发
  `q/D/ce` 等状态；真正的内容也由服务端决定是否下发。
- 因此：**可以隐藏遮罩、放开客户端次数，但不能伪造服务端答案**。
  新功能的 `video_explain_ai_entry` 选项只做前者（默认关），文档与 Issue 回复里必须说清。

## F. 7.13.0 的混淆映射变化（与本功能相关）

7.13.0 是**第四套** R8 映射（前三是 1860 / 1865-1880 / 1890）。实测：

- `aj.a`（7.10.2 的会员闸门）在 7.13.0 里**仍存在但已是另一个类**（只剩 `a/b` 两个静态方法）。
- 真正的会员判定搬到 `ip.a`：`p()` 在 `:2139`、`n()` 在 `:1800`（行号与 7.12 的 `cp.a` 相同）。
- 7.12 的 `ip.a`（VoiceController）在 7.13 已不存在。

当时 `HostMap` 还没有 1900 侧：`detect()` 对未知版本返回 `LEGACY`，于是
`VipUnlock` 仍按 `aj.a.p` 装钩，**在 7.13.0 上静默失效**。当轮设备审计里
`69 failed` 钩子、7.13 树 `67/170` 签名不符，都是这个原因。

**2026-12-14 已修复**：`HostSide.SEVEN130` 与 19 条 `v7130` 映射见
`module/MIGRATION-7130.md`；同一台设备（68d27120）冷启动为 `180 ok / 0 failed`，
四棵解包树全部 `214/214`、签名 `170/170`。

本功能刻意只用**三棵树同名**的类（`mask.d`、`MultipleVideoAction`、
`PlatformVerticalVideoAction`、`MultipleVideoBean`），所以 7.12 与 7.13 都能装上；
已在 7.13.0 真机确认 4 条钩子全部 `hooked ... [gate=video_explain_unlock]`。

## G. 本轮实现的边界（如实）

- 已做：`mask.d.n(int)` 恒 false、`mask.d.m()` 短路、两个播放入口的 JSON
  `hasBuy=1 / freePercent=1` 并清空蒙层链接（`encrypt`/`url`/`videoPlayKey` 保留）。
- 未做：整段流鉴权（服务端）；真正的"看完广告发奖"（客户端已停用，无法恢复服务端票据）。
- 真机：设置页开关可开可关、模块在 7.13.0 上加载、4 条钩子安装成功（logcat 证据在
  `evidence/video-explain-2026-12-14/`）。**没有拿到一道带讲解的视频题**，
  因此"播放到 10% 不再暂停"的端到端画面未复现，标注为 `环境阻塞`，不写成通过。
