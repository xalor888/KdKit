# 8 项能力证据索引（emulator-5558）

设备：`emulator-5558`，Android 16 / SDK 36，Magisk `30.7:MAGISK:R`，Vector 2.2，
快对 `com.kuaiduizuoye.scan` 7.12.0 / 1890，KdKit `1.6.0 / 59`。
root：`adb -s emulator-5558 root` → `wait-for-device` → 直接 shell（uid=0，context=u:r:su:s0）。

> 真机 `68d27120` 停在锁屏（User 0 RUNNING_LOCKED），本轮未参与验证；
> 早期在真机上取到的 B1 A/B 与 B2 落盘证据仍保留在 `screenshot/B1-flags-*.txt`、`book/B2-*.txt`。

| # | 能力 | 结论 | 证据 |
|---|---|---|---|
| 1 | 钩子目标 0 missing | ✅ | `hooks/emulator-installed.txt`（`hooks 174 ok / 0 failed`） |
| 2 | 截屏解锁 | ✅ A/B | `screenshot/emu-B1-ab.txt` + `emu-B1-off.png`（0.11% 非黑）/ `emu-B1-on.png`（99.89%） |
| 3 | 书籍下载 | ✅ | `book/emu-B2-book.txt`（落盘 2/2，sha256 与源图一致） |
| 4 | 书籍 HD / 缩放 | ✅ 钩子生效 | `book/emu-B2-book.txt`（`BOOKHD hd forced`、`BOOKZOOM 5.0 -> 12.0`） |
| 5 | 全 App 深色 | ✅ | `dark/emu-B3-B6.txt` + `emu-home-dark.png` / `emu-mine-dark.png`（对比度 15.49:1） |
| 6 | 隐私政策链接 | ⚠️ 环境阻塞 | `policy/B4-policy.txt`（首启流程已过，无法复现；静态核对通过） |
| 7 | 开屏广告 / 更新弹窗 | ✅ / ⚠️ | `dark/emu-B3-B6.txt`（`blocked InitActivity.x`）；`update/B5-update.txt`（无服务端下发） |
| 8 | Zygisk 模块 | ✅ | `zygisk/emu-C1.txt`（`magisk --install-module` Done，4 文件就位，versionCode=59） |
| 9 | LSPatch 免 root | ⚠️ 环境阻塞 | `lspatch/C2-lspatch.txt`（打包+安装成功；LSPatch v0.6 在 SDK36 崩在 loader） |

截图文件均为 `adb exec-out screencap -p` 原图，未做裁剪或调色。
