# 视频讲解解锁 · 实机端到端验证（2026-12-14 第二轮）

设备：Xiaomi M332BF（`68d27120`），Android 17，快对 7.13.0 / 1900，
KdKit `io.github.xalor888.kdkit` **1.6.2 / 61**（release 签名）。
取证：全程 `adb` 实测截图 + `logcat` + 设备内 `shared_prefs` / WebView Cookie / H5 解包。

## 结论先说

**仍然没有复现端到端画面，但阻塞点已经从「环境阻塞」定位到具体位置**：

1. 这台机器上的快对**登录态已失效**：`/vipols/video/playurl` 用它的 `KDUSS` Cookie 请求
   返回 `errNo=0, data{videoUrl:"", playType:0}`（即"没有可播放的流"），匿名请求则返回
   `errNo=3 登录已过期，请重新登录`。
2. 拍搜/搜题被**产品侧两道前端门**挡住，与 `video_explain_unlock` 无关：
   「反抓取验证 → 登录提醒 → 家长/老师模式验证（姓名 + 身份证）」。这是服务端 + H5 策略，
   不填写他人身份信息就无法通过（本工作区不做这种操作）。
3. 不经拍搜的路径（书架 / 整本解答 / 课本点读 / 收藏 / 试卷库 / 同步练 / VIP 页）
   **在本机都没有「视频讲解」入口**：整本解答只有图片，课本点读是点读，同步练在
   「去练习」时被打回登录/验证，VIP 页只有「4700万视频讲题」的权益文案。
4. 直接起播放页也不可行：`VideoPlayerActivity` 只接受 `Serializable` 的
   `MultipleVideoBean`（`intent.putExtra("VIDEO_BEAN", bean)`），`am start` 无法构造；
   `VideoExplainLayer.loadUrlVideo(String, boolean)` 只在结果页容器里被调用。

因此本轮**没有任何「修前暂停 / 修后继续」的对照画面**，下面不写成通过。

## 静态侧：本轮新增的两条确定事实

### A. `platformRTCVideo` 的 JSON 字段确实是顶层，改写点是对的

`kd-result-main/js/chunk-vendors.51c5850a.js`（7.13.0 预加载包）里构造播放参数的原文：

```js
...,memberType:1,typeId:p.videoInfo.id,tid:p.videoInfo.videoId,
url:Jt("c",p.videoInfo.videoUrl),videoPlayKey:Kt("n",p.videoInfo.videoUrl),
encrypt:1,freeType:1,loginSwitch:!1,isShowFeedback:!1,isShowMask:!1,isShowVipUrl:!1,
hasBuy:h?1:0,freePercent:h||1===p.videoInfo.free?1:.1,playedTime:0,type:30,serviceId:40,
vipUrl:"zyb://kd-vip/page/vip-buy?...", yinliuURL:h?"":"zyb://kd-vip/page/svip-video-mask?",
maskUrl:h?"":"zyb://kd-vip/page/svip-player-mask?videoTitle="+v,interactionPoint:m
```

`hasBuy` / `freePercent` / `maskUrl` / `vipUrl` 都是**顶层字段**，
`VideoExplainUnlock.sanitize()`（`module/app/src/main/java/dev/xalor/kdkit/features/host/VideoExplainUnlock.kt:150`）
改的位置正确，不需要改。

### B. H5 里还有第二道 10% 门（`mask.d.n(int)` 之外）

`kd-result-main/js/chunk-35f5fb81.531602b9.js` 的悬浮播放器：

```js
me = function () {
  if (a.value) {                       // a = <video>
    n("process", a.value.currentTime);
    if (!e.isVip) {
      var o = e.videoInfo?.vipVideo?.videoTime || 0;
      o <= 0 || a.value.currentTime >= .1 * o && a.value.pause();   // 10% 暂停
    }
  }
}
```

也就是说：**全屏原生播放器**走 `com.zybang.sdk.player.ui.component.mask.d.n(int)`，
**结果页里的悬浮/内联播放器**走这段 H5 JS，二者都会在 `videoTime` 的 10% 处 `pause()`。
只钩 `mask.d.n` / `mask.d.m` 时，悬浮播放入口仍会停。

## 实测路径（按尝试顺序）

| # | 路径 | 结果 | 截图 |
|---|---|---|---|
| 1 | 首页搜索「讲解」 | 搜索框只接受书名/AI 搜索；`adb input text` 只能出拼音，候选词点不到（`jiangjie`、`shallow clone` 残留），没有走到结果页 | `10-search-pinyin.png` |
| 2 | 拍题答疑 → 找结果页 | 弹「反抓取验证 / 登录提醒：当前处于未登录状态」 | `01-login-reminder.png` |
| 3 | 登录提醒 → 去登录 | 跳到「家长/老师模式验证」，要求姓名 + 身份证号（不填他人身份信息） | `02-parent-verify.png` |
| 4 | 作业检查 → 相册导入 | 相册导入后直接退回首页，同样被登录/验证拦截 | `09-photo-import-bounced.png` |
| 5 | 扫码搜书 → 书架首本《2026年智慧假期暑假作业…》 | 只有「整本解答」图片墙 + 「搜题答疑」按钮，无视频讲解 | `04-book-answer-pages.png` |
| 6 | 书架《2026年理想树高中必刷题》 | 有「整本解答」+「课本点读」，无「视频讲解」块（滚动到底也没有） | `03-book-brush-detail.png` |
| 7 | 我的 → 错题本 | 11 个学科全部 `0 题`，无历史题目可打开 | `07-wrongbook-empty.png` |
| 8 | 我的 → 收藏 | 9 本教辅封面，可打开，但详情同上（无视频入口） | — |
| 9 | 我的 → 试卷库 | 列表/筛选正常，可打开试卷，仍无视频讲解入口 | `06-papers-library.png` |
| 10 | 我的 → 同步学/同步练 | 「日常精准练习（数学·七年级上册·人教版）」可进，点「去练习」后被打回登录/验证 | `08-sync-practice.png` |
| 11 | 我的 → VIP | 权益表里有「4700万视频讲题」，但只是文案，没有体验入口；点击落到购买页 | `05-vip-rights.png` |
| 12 | `am start kwzy://com.kuaiduizuoye.scan/web` | 能拉起 `CommonCacheHybridActivity`，但 H5 只显示 `<%- title %>` 空白页 | — |
| 13 | 直接开 `kd-tools` / `kd-result-main` 的 hycache 页 | 线上 `index-2399ff9d-hycache.html` 是**未渲染模板**（`<%- title %>`、`<%- entry %>` 原样下发），页面白屏；`paisou-*.html` 能加载但缺数据，空白 | — |
| 14 | 匿名 `curl /vipsearch/video/tips` | 200，返回会员营销配置（`portrait.desc="试看结束，开通VIP观看完整视频"`），不含任何 `videoInfo` | — |
| 15 | `curl /vipols/video/playurl?tid=<bookId>&videoType=3` | 匿名：`errNo=3 登录已过期`；带设备 `KDUSS`：`errNo=0, videoUrl:""` | — |
| 16 | `curl /kdtools/search/vipvideo`（toolcenter / api / apivip 三个域名） | 全部 302→404，源码与 H5 都没给这个前缀的完整路由 | — |
| 17 | `am start VideoPlayerActivity` | 只认 `VIDEO_BEAN`（Serializable），无法从 shell 构造 | — |

**停在哪**：停在「拿一道带讲解的视频题」这一步，具体是
`/vipols/video/playurl`（tid = bookId，如 `beee174424e27c65cf0b7c4d8edcf84c`）
对当前账号返回空 `videoUrl`；而拍搜结果页这条主路径被
「反抓取验证 → 登录提醒 → 家长/老师模式验证」挡住。

## 修前 / 修后对照

**没有采集到**。因为没有题目可播，`mask.d.n(int)` 是否返回 false 也就无从观察。
本轮的钩子状态仍沿用上一轮证据：7.13.0 冷启动 4 条钩子全部 `hooked ... [gate=video_explain_unlock]`
（`evidence/video-explain-2026-12-14/logcat-hooks.txt`）。不把这一段写成通过。

## KdKit 侧要验完还缺什么

1. **一个能进拍搜的账号**：需要有效登录（`KDUSS` 未过期）且通过「家长/老师模式验证」。
   这是产品强制实名，不是 KdKit 该绕的东西；没有它就拿不到 `questionData.videoInfo.vipVideo`。
2. **或者一份真实的 `vipVideo` 数据**：`{tid, videoType, videoUrl, videoTime, free, ...}`
   从别的渠道（用户自己导出、或另一台已登录设备）拿到后，才能直接构造
   `MultipleVideoBean` 起 `VideoPlayerActivity` 复现「10% 暂停」。
3. **补 H5 第二道门**：若要覆盖结果页悬浮播放器，`video_explain_unlock` 需要再加
   一条对 `chunk-35f5fb81` 里 `videoTime` 判断的 JS 注入（把 `isVip` 视为 true
   或去掉 `pause()`），只钩 `mask.d` 不够。
4. **播放页入口的 hook**：`VideoExplainLayer.loadUrlVideo(String, boolean)`
   （`hd/VideoExplainLayer.java:272`）可以直接 hook 打日志抓真实 URL —— 但前提同样是
   能走到结果页。

## 证据文件

`evidence/video-explain-verify-2026-12-14/`
- `01-login-reminder.png` / `02-parent-verify.png`：拍搜的两道前端门
- `03-book-brush-detail.png` / `04-book-answer-pages.png`：教材详情没有视频讲解
- `05-vip-rights.png`：VIP 权益页只有文案
- `06-papers-library.png` / `07-wrongbook-empty.png` / `08-sync-practice.png`：其它题目来源的现状
- `09-photo-import-bounced.png`：作业检查相册导入被弹回
- `10-search-pinyin.png`：搜索只能出拼音，点不到候选词
