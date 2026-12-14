# 深色模式位图压暗边界（2026-12-14）

设备 `68d27120`（M332BF / Android 17 / SDK 37），快对 `7.13.0 / 1900`，
KdKit `1.6.4 / 63`（`before-` 图是同代码、仅 `shouldDarkenBitmap` 用旧条件的对照包）。

## 改动

只改 `DarkMode.darken()` 里 `BitmapDrawable` 背景的压暗判据：

| | 条件 |
|---|---|
| 旧 | `mean > 0.45f && (spread < 0.45f \|\| flatStrip)` |
| 新 | `flatStrip \|\| (spread < 0.12f && mean > 0.55f)` |

`spread < 0.45` 的带太宽：插画/图标底图的方差通常就在 0.2~0.4，被当成"近均匀亮色"
整体加 `MULTIPLY` 滤镜 —— 真机上表现为图标/封面糊成黑块。新判据只保留两类：
1px 纯色条（`flatStrip`），或真正近纯白的底图（`spread < 0.12` 且 `mean > 0.55`）。

按协调者要求，本轮**只动这一处**；`isImageLike()` 与 `dimBackgroundImage()` 留给
并行 worker 的 fix3，避免交叉冲突。

## 真机截图

### 深色模式 before / after

| 页面 | before | after |
|---|---|---|
| 首页 | `before-home-164.png` | `after-home-164.png` |
| 搜索 | `before-search-164.png` | `after-search-164.png` |
| 我的（封面墙） | `before-mine-164.png` | `after-mine-164.png` |
| 书籍整本解答 | `before-book-164.png` | `after-book-164.png` |

结论：首页功能图标、我的页书籍封面、书籍解答页图在 after 里颜色保持（无黑块）；
卡片/背景仍是深色。搜索与书籍两页的动态内容（推荐词/书目）不同轮不同，
所以像素差异不能当纯 A/B；判据本身由单测加红绿验证。

### 系统浅色：零改动

旧/新两个 APK 在系统浅色下各取一张首页（`light-before-164.png` / `light-after-164.png`），
对固定区域做像素差：

```
header   mean 0.0 max 0 nonzero 0.0%
bottom   mean 0.0 max 0 nonzero 0.0%
body_bg  mean 0.0 max 0 nonzero 0.0%
```

（状态栏时间与动态问答题卡片不参与；只比固定 UI 区。）

## 单测

`module/app/src/test/java/dev/xalor/kdkit/DarkModeBitmapPolicyTest.kt`（4 条）：
纯色条必压暗、近纯白必压暗、`mean=0.75/spread=0.25` 的插画类必须放过、
已深/低对比不压暗。回退成旧条件后 2 条变红（插画类 + 已深/低对比），恢复后 4/4 绿。

## 运行期证据

`logcat-after-164.txt` 是 LSPosed 模块日志中 KdKit 部分的原样摘取，关键行：

```
HostMap fp side=SEVEN130 ok=37 mismatch=0 missing=0
feature on: dark_mode (hooks 11 ok / 0 failed, hot)
HookCore audit: ready 48/48 features, hooks 181 ok / 0 failed / 0 skipped
AntiDetect selfcheck[t+6s]: ... versionedPackage blocked=true intentActivities dropped=true
```
