# 登录态实测记录 — 2.0.6 / 快对 7.14.2 (1930)

设备：`emulator-5556`（AVD `kd3`，Android 16 / SDK 36，无 Magisk，LSPatch 1.2 内嵌 KdKit 2.0.6/78，同时装了独立 KdKit APK）。
测试账号：手机号 `135****3072`（用户提供测试号，短信验证码由用户在对话中提供）。

## 1. 登录

- 路径：我的 → 登录/注册 → 输入手机号、勾选协议 → 获取验证码 → 输入 4 位码。
- 结果：跳转回主界面「我的」页，顶部显示账号昵称（不再是「登录/注册」），头像/我的资料区域正常。
- 冷重启（`am force-stop` 后重新打开）后仍为已登录态，昵称保持。
- 证据：`logged_in_my_page.png`、`my_page_logged_in_after_cold.png`。

## 2. 设置入口与配置

- 已安装独立 `KdKit` APK 的情况下，点击快对设置页「KdKit 模块设置」仍弹宿主内原生设置页（日志 `SettingsEntry: embedded config channel -> in-app settings`、`KdKitSettings: 内置设置页已弹出（原生 View）`），顶层 Activity 仍是宿主。
- 在内置设置页点「恢复推荐配置」：`host config set: 54 key(s)`、`HookCore gates: hot=50 effective-on=30 effective-off=20`；宿主 `kdkit_host.xml` 写入 54 个 boolean 键（含 `rm_splash=true`、`video_explain_unlock=true`、`block_ad_sdk=true`、`rm_vip_promo=true`）。
- 冷重启后 `[KdKit] config loaded from host prefs: 54 key(s)` 生效。
- 证据：`inapp_recommended_applied.png`。

## 3. 去广告 / 会员推广清理（已登录）

- 冷启动：`RemoveSplashAd: blocked InitActivity.x (splash banner)`，首屏直接进首页，无开屏广告（`home_after_relogin_cold.png`）。
- 广告位读取拦截：`blocked ad slot read: di.a.d(24)`（首页加载时）。
- 「我的」页：`VipPromo: hid MineMembershipCardsView`，页面无会员大卡与「新用户特惠 ¥1.9」促销；登录后多次触发 `VipPromo: hid ...`、`blocked setVisibility(VISIBLE) ...`。
- 首页底部无 VIP 页签/广告卡片（`home_after_relogin_cold.png`）。

## 4. 拍题/搜题（已登录）

- 首页 → 搜题答疑 → 相册导入（生成一张数学题图片：`Calculate: 25 x 4 + 18 = ?`）→ 选中图片。
- 实际进入 `PicManySearchPortraitResultV3Activity`，显示「推荐结果」：脱式计算（3）`25 × 4 + 18`，下方有「相似题讲解」视频卡片。
- 证据：`search_result_logged_in.png`。

## 5. 视频讲解解锁 + 下载（已登录）

- 在结果页点「点击听老师讲题」→ 进入 `VideoPlayerActivity`；未出现 VIP 购买拦截。
- 抓取日志：
  - `VEXPLAIN sanitize hasBuy=1 freePercent=1`
  - `=== PROMO hid "开通VIP百万视频免费看"`
  - `VEDL start https://apivip.zuoyebang.com/...`（播放地址，token 已脱敏）
  - `VEDL done 3/3 bytes=965944 aes=true saved=true`
- 设备文件：`/sdcard/Movies/KdKit/kdkit_1798824546265.ts` 存在，964 KB（965,944 字节），与下载日志一致。
- 证据：`video_unlocked_playing.png`、`kdkit_capture.txt`、`kdkit-logcat.txt`。

## 6. 本轮未覆盖

- 付费/真实支付链路、需要服务端鉴权的深度会员功能（按设计不改服务端鉴权）；
- 强制更新的正命中分支（7.14.2 为当前最新版，服务端未下发更新）；
- OEM 系统「应用双开/应用分身」真机控件（AOSP 模拟器没有 HyperOS 双开控件；代码路径为写当前宿主实例数据目录）；
- 书籍下载/高清解锁等需要特定书籍资源的路径。

结论：登录、登录态冷启动保持、免 root 内置设置入口与持久化、开屏/广告位/会员推广清理、相册搜题、视频讲解解锁与 HLS 下载均在模拟器上实际走通。
