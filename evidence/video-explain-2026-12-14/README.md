# 视频讲解解锁 · 真机证据（2026-12-14）

设备：Xiaomi M332BF（`68d27120`），Android 17，快对 7.13.0/1900，LSPosed 2.2.2
模块：`io.github.xalor888.kdkit` 1.6.1/60（release 签名，`31fcbb1b…`）

| 文件 | 证明什么 |
|---|---|
| `settings-content-group.png` | 1.6.1 设置页「内容与会员」共 9 项，含「视频讲解」 |
| `settings-video-on.png` | 开关打开：`9 / 9 已开启 · 已启用 28 / 50` |
| `settings-video-off.png` | 关闭：`8 / 9 已开启 · 已启用 27 / 50`（同一开关，热切换） |
| `logcat-hooks.txt` | 7.13.0 进程里 4 条钩子全部安装：`mask.d.n`、`mask.d.m`、两个 `onAction`，`feature on: video_explain_unlock (hooks 4 ok / 0 failed, hot)` |

## 未证明的部分（不要读成通过）

本轮**没有**拿到一道带视频讲解的题（搜索结果页未出现 `video-explain` 组件），
因此以下两点是 `环境阻塞`，不是已验证：

1. 非会员播放到 10% 时不再暂停、不再盖会员层；
2. `platformRTCVideo` 的 JSON 改写后播放器实际起播。

静态与 JVM 层的证据是完整的：`VideoExplainSanitizeTest` 钉住 `hasBuy/freePercent/蒙层链接`
被改、`encrypt/url/videoPlayKey` 保留；`check_hook_targets` / `check_hook_signatures`
在 7.12.0 树上 214/214、170/170 全绿，7.13.0 树上本功能的 5 个目标全部 `OK`。
