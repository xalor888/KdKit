# 快对上游版本监视器

这是一个**只做变化检测**的小工具：抓一个可配置的上游版本页，提取
`versionName` / `versionCode`，和仓库里的宿主基线比较，发现有新版就记一条状态。

它**不解析应用宝页面结构**、**不下载 APK**、**不碰设备**、**不改白名单或 hooks 兼容表**。
发现新版后仍然是人工确认、人工下载、人工跑现有 analyzer —— 这是有意的半自动边界。

## 文件

| 路径 | 作用 |
|---|---|
| `scripts/watch-kuaidui-upstream.mjs` | 检测脚本；fetch 和 extractor 都可注入 |
| `scripts/watch-kuaidui-upstream.test.mjs` | `node --test` 用例，全部用假 fetch，不联网 |
| `module/UPSTREAM.example.json` | 默认配置：上游 URL 和超时 |
| `module/app/src/main/java/dev/xalor/kdkit/HostVersion.kt` | 版本基线来源；读 `BASELINE_VERSION_NAME/CODE` |
| `module/upstream-status.json` | 仅在发现新版时生成的状态文件 |

仓库里**没有** `module/HostVersion.md`；当前基线文件是上面的 Kotlin 源码。

## 配置

编辑 `module/UPSTREAM.example.json`：

```json
{
  "url": "https://sj.qq.com/appdetail/com.kuaiduizuoye.scan",
  "timeoutMs": 15000
}
```

- 这个 URL 只是默认入口；换成任何能返回含 `versionName=x.y.z` / `versionCode=NNN`
  文本的页面即可。
- 默认提取器只做**正则兜底**，不认页面 JSON、不做 DOM 解析，也不依赖
  `__NEXT_DATA__`。
- 需要特殊页面时，通过脚本导出的 `checkUpstream({ extractor })` /
  `runCli(..., { extractor })` 注入自己的提取器；不要在默认提取器里堆站点规则。
- 临时改 URL 可以不改文件：`--url https://...`。

默认基线来源：

```text
module/app/src/main/java/dev/xalor/kdkit/HostVersion.kt
  BASELINE_VERSION_NAME = "7.11.2"
  BASELINE_VERSION_CODE = 1880L
```

基线升级仍然由人工适配流程修改；本脚本只读取，不写 Kotlin 源文件。

## 手动运行

```bash
# 正常检查；有新版会写 module/upstream-status.json
node scripts/watch-kuaidui-upstream.mjs

# 只检查、打印，不写状态文件
node scripts/watch-kuaidui-upstream.mjs --dry-run

# 临时换页面
node scripts/watch-kuaidui-upstream.mjs --url 'https://example.com/kuaidui/version'

# 临时换配置 / 状态 / 基线路径
node scripts/watch-kuaidui-upstream.mjs \
  --config module/UPSTREAM.example.json \
  --status /tmp/kdkit-upstream-status.json \
  --baseline module/app/src/main/java/dev/xalor/kdkit/HostVersion.kt
```

其他参数见 `node scripts/watch-kuaidui-upstream.mjs --help`。

## 输出与退出码

标准输出使用稳定的标记，方便 cron 邮件或日志 grep：

```text
NEW_VERSION 7.12.0
UPSTREAM_VERSION_CODE 1890
BASELINE_VERSION 7.11.2 (1880)
STATUS_WRITTEN module/upstream-status.json
```

无新版（包括版本回退）：

```text
UP_TO_DATE 7.11.2
UPSTREAM_VERSION 7.10.2 (1860)
```

网络失败、HTTP 非 2xx、页面结构变化、提取器失败都**不是**脚本崩溃：

```text
UNCONFIRMED network error: fetch failed (ENOTFOUND)
ACTION manual check required; status file not written
```

退出码：

| 退出码 | 含义 |
|---|---|
| `0` | 已确认新版 / 确认无新版 / 无法确认，需要人工看页面 |
| `2` | 本地参数、配置或基线文件有问题 |
| `1` | 意外错误，例如状态文件写不进去 |

**半自动模式的核心**：无法确认时退出 `0`，避免网络抖动或页面改版被误报成“脚本坏了”；
但 stdout 必须留下 `UNCONFIRMED` 和可读原因，由人或定时任务转发者决定是否人工确认。

### 状态文件

只有相对 `HostVersion.kt` 基线**确有新版**时才写：

```json
{
  "version": "7.12.0",
  "versionCode": 1890,
  "firstSeenAt": "2026-12-02T01:02:03.000Z",
  "lastSeenAt": "2026-12-02T01:02:03.000Z",
  "source": "https://sj.qq.com/appdetail/com.kuaiduizuoye.scan"
}
```

- 同一版本再次运行只刷新 `lastSeenAt`，保留首次看到的 `firstSeenAt`。
- `versionCode` 不可得时写 `null`；比较仍先按版本号。
- `UP_TO_DATE` 不写状态文件。
- `upstream-status.json` 只是检测证据，不是模块兼容性声明；不要拿它替代
  `HostVersion.kt` 或 hooks 兼容表。

## 定时运行

### cron

```cron
# 每天 09:17 检查一次；路径按本机实际 worktree 改
17 9 * * * cd /path/to/KdKit && /opt/homebrew/bin/node scripts/watch-kuaidui-upstream.mjs >> /tmp/kdkit-upstream-watch.log 2>&1
```

cron 的 `PATH` 很短，**node 用绝对路径**（`command -v node` 查）。如果希望每次都有
“无新版”日志，保留上面这条；如果只想在有新版时收邮件，把 stdout 接给 `grep NEW_VERSION`
或邮件工具，但不要把 `UNCONFIRMED` 静默丢掉。

### launchd

`~/Library/LaunchAgents/dev.xalor.kdkit-upstream-watch.plist`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>dev.xalor.kdkit-upstream-watch</string>
  <key>ProgramArguments</key>
  <array>
    <string>/opt/homebrew/bin/node</string>
    <string>/path/to/KdKit/scripts/watch-kuaidui-upstream.mjs</string>
  </array>
  <key>WorkingDirectory</key>
  <string>/path/to/KdKit</string>
  <key>StartCalendarInterval</key>
  <dict>
    <key>Hour</key>
    <integer>9</integer>
    <key>Minute</key>
    <integer>17</integer>
  </dict>
  <key>StandardOutPath</key>
  <string>/tmp/kdkit-upstream-watch.log</string>
  <key>StandardErrorPath</key>
  <string>/tmp/kdkit-upstream-watch.err</string>
</dict>
</plist>
```

加载/重载：

```bash
launchctl bootout gui/$(id -u) ~/Library/LaunchAgents/dev.xalor.kdkit-upstream-watch.plist 2>/dev/null || true
launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/dev.xalor.kdkit-upstream-watch.plist
launchctl kickstart -k gui/$(id -u)/dev.xalor.kdkit-upstream-watch
tail -n 20 /tmp/kdkit-upstream-watch.log
```

## 明确的半自动边界

`NEW_VERSION` 只代表“上游页面出现了一个比当前 `HostVersion.kt` 新的版本号”，**不代表**
模块已经适配，也不代表包可以直接用。之后的动作一律人工：

1. 人工打开官方渠道，核对包名、版本号、签名和渠道；
2. 人工下载 APK；
3. 把 APK 放进现有逆向工作目录，跑现有 analyzer / 静态门禁；
4. 人工判断混淆名、钩子目标、接口面是否变化；
5. 只有在确认需要时，才人工更新 `HostVersion.kt`、白名单、hooks 兼容表或模块代码。

这个脚本不会跨过第 2 步，也不会自动改第 5 步。

## 已知限制

- **应用宝页面结构会变。** 默认实现只匹配页面里的 `versionName=...` /
  `versionCode=...` 文本；页面改成客户端渲染、字段改名、或把版本藏在接口里都会得到
  `UNCONFIRMED`。这是**有意设计**：宁可明确要求人工介入，也不把“解析不到”伪装成
  “已是最新”。
- 页面里可能同时出现推荐位、历史版本或多个 App 的版本号；正则取第一个匹配，
  可能取错。看到可疑的 `NEW_VERSION` 时必须回原页面核对。
- HTTP 403 / 验证码 / 地域限制只会得到 `UNCONFIRMED`，不会尝试绕过。
- 版本号只按数字段比较（`7.11.2` > `7.10.9`）；渠道线不同或版本号回退都不算新版。
- 本工具不验证 APK 是否真的可下载、签名是否一致、ABI 是否匹配；这些都在人工步骤里。

## 验证

```bash
node --test scripts/watch-kuaidui-upstream.test.mjs
node scripts/watch-kuaidui-upstream.mjs --dry-run
```

测试全部使用假 fetch，不访问网络。`--dry-run` 在断网时也应退出 `0`，并打印
`UNCONFIRMED network error: ...` 及 `ACTION manual check required`。
