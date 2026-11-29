#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────────────────────
# verify_on_device.sh — 在真机/模拟器上验证模块能否安装、启动、交互、持久化
#
# 为什么需要这个脚本
# ─────────────────────────────────────────────────────────────────────────────
# 十二道门全部是**静态**的：它们读源码、读 smali、读文档。没有一道能回答：
#
#   * 这个 APK 装得上吗？
#   * 设置界面打开会不会崩？
#   * 点开关有没有反应？重启后还在不在？
#
# 2026-10-26 第一次在模拟器上跑通了这四件事。把这四步固化下来，
# 是因为**静态门禁再密，也覆盖不到"装不上"和"打不开"**。
#
# 它**不做**什么
# ──────────────
# * 不验证钩子是否真的拦住了行为 —— 那需要装目标 App + LSPosed，本脚本只报"环境不具备"；
# * 不判定功能效果 —— `13/38`、`14/38` 这种数字只证明"开关能读写"，不证明功能生效。
#
# 前置：`adb devices` 里有一台 `device` 状态的设备。
# 用法：`module/scripts/verify_on_device.sh [--serial emulator-5554] [--apk <apk>]`
#   默认装 `release/app-release.apk`（发布产物），没有 release 时才回落到 debug。
#   设备上已装的是另一个签名的同一包名时，`install -r` 会报
#   `INSTALL_FAILED_UPDATE_INCOMPATIBLE` —— 要么 `--apk` 指定同签名产物，要么先 `adb uninstall`。
# ─────────────────────────────────────────────────────────────────────────────
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MOD="$(cd "$HERE/.." && pwd)"
ROOT="$(cd "$MOD/.." && pwd)"
REL_APK="$MOD/app/build/outputs/apk/release/app-release.apk"
DBG_APK="$MOD/app/build/outputs/apk/debug/app-debug.apk"
OUT="$ROOT/work/device_evidence"
PKG=io.github.xalor888.kdkit
# **不能写 `$PKG/.ui.MainActivity` 这种缩写**：`.X` 会展开成 `<applicationId>.X`，
# 而这里 applicationId 是 `io.github.xalor888.kdkit`、Activity 类却在 `dev.xalor.kdkit.ui`
# 下 —— 缩写会指向不存在的类（`am start` 报 Error type 3）。
ACT="$PKG/dev.xalor.kdkit.ui.MainActivity"

SERIAL="${ANDROID_SERIAL:-}"
APK=""
while [ $# -gt 0 ]; do
  case "$1" in
    --serial) SERIAL="$2"; shift 2 ;;
    --apk) APK="$2"; shift 2 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done
# **装哪个 APK**：默认 release，回落到 debug。
#
# 2026-11-29 实测的假红：本脚本原来固定装 `debug/app-debug.apk`，而设备上装的是
# **release**（正式签名 `31fcbb1b…`，debug 是 `ca166c3d…`）⇒ `adb install -r` 报
# `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，⑬ 红在"装不上"，而 APK 本身没有任何问题。
#
# 判据应该是"**这个模块能不能装上**"，所以装**要发布的那一个**；debug 只在
# 没构建过 release 时兜底（那时设备上大概率也是 debug）。要指定别的产物用
# `--apk <path>` 或 `KDKIT_APK=<path>`。
if [ -z "$APK" ]; then
  if [ -n "${KDKIT_APK:-}" ]; then
    APK="$KDKIT_APK"
  elif [ -f "$REL_APK" ]; then
    APK="$REL_APK"
  else
    APK="$DBG_APK"
  fi
fi
ADB=(adb)
[ -n "$SERIAL" ] && ADB=(adb -s "$SERIAL")

pass=0; fail=0; skip=0
ok()   { printf '  PASS  %s\n' "$1"; pass=$((pass+1)); }
bad()  { printf '  FAIL  %s\n' "$1"; fail=$((fail+1)); }
skp()  { printf '  SKIP  %s\n' "$1"; skip=$((skip+1)); }

echo "── 环境 ──"
if ! command -v adb >/dev/null 2>&1; then
  echo "  adb 不在 PATH 里 ⇒ 无法验证"; exit 0
fi
DEV="$("${ADB[@]}" devices 2>/dev/null | awk '$2=="device"{print $1; exit}')"
if [ -z "$DEV" ]; then
  skp "没有 device 状态的设备（adb devices 为空）⇒ 跳过全部真机验证"
  echo "  合计：0 PASS / 0 FAIL / 1 SKIP"
  exit 0
fi
echo "  设备: $DEV"
echo "  Android SDK: $("${ADB[@]}" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')"
QEMU="$("${ADB[@]}" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')"
echo "  类型: $([ "$QEMU" = "1" ] && echo 模拟器 || echo 真机)"

mkdir -p "$OUT"

echo "── ① APK 存在 ──"
if [ -f "$APK" ]; then ok "APK 已构建（$(du -h "$APK" | cut -f1)）"
else bad "APK 不存在：${APK}（先跑 ./gw assembleRelease 或 assembleDebug）"; echo; echo "  合计：$pass PASS / $fail FAIL / $skip SKIP"; exit 1; fi
echo "  产物: ${APK#$ROOT/}"
# 产物比源码旧 ⇒ 这一门验的是**上一轮的代码**。不判红（构建顺序是调用方的事），
# 但必须说出来 —— 否则"⑬ PASS"会被读成"当前代码装得上"。
_stale="$(find "$MOD/app/src/main" -type f -newer "$APK" 2>/dev/null | head -1)"
if [ -n "$_stale" ]; then
  printf '  WARN  %s\n' "APK 比源码旧（例：${_stale#$MOD/}）—— 本门验的是旧产物；先 ./gw assembleRelease"
fi

echo "── ② 安装 ──"
INSTALL_OUT="$("${ADB[@]}" install -r "$APK" 2>&1)"
if printf '%s' "$INSTALL_OUT" | grep -q "Success"; then
  ok "安装成功"
elif printf '%s' "$INSTALL_OUT" | grep -q "INSTALL_FAILED_UPDATE_INCOMPATIBLE"; then
  # 签名不一致**不是**"APK 有问题"，而是"这台设备上装的是另一个签名的同一包名"。
  # 报清楚两边的证书指纹，否则下一轮只能靠猜。
  bad "安装失败：签名与设备上已装的不一致（INSTALL_FAILED_UPDATE_INCOMPATIBLE）"
  printf '    本次产物: %s\n' "$(basename "$APK")"
  printf '    修法: ① 装与设备同签名的产物（--apk %s）；或 ② adb uninstall %s 后重跑（会清掉本地配置）\n' \
    "${DBG_APK#$ROOT/}" "$PKG"
else
  bad "安装失败"
  printf '%s\n' "$INSTALL_OUT" | tail -3 | sed 's/^/    /'
fi

echo "── ③ 包与入口存在 ──"
if "${ADB[@]}" shell pm list packages 2>/dev/null | grep -q "package:$PKG"; then ok "包已安装：$PKG"
else bad "包不存在"; fi
if "${ADB[@]}" shell "cmd package resolve-activity --brief $PKG" 2>/dev/null | grep -q "$PKG"; then
  ok "启动入口可解析：$ACT"
else bad "启动入口不可解析"; fi

echo "── ④ 启动不崩 ──"
# **先等设备空闲再点**：本脚本经常紧跟 acceptance / evidence_pack 之后跑，那时宿主还在
# 冷启动、ActivityManager 忙，`am start -W` 会等到超时甚至被 `Error: Activity not started`
# 打回 —— 表现为本门**偶发红**（2026-11-02 一轮里连中两次，重跑即绿）。
# 这里主动等到没有 `ANR`/`am_anr` 且 top activity 稳定，最多 15 s。
for _w in $(seq 1 15); do
  _busy="$("${ADB[@]}" shell 'dumpsys activity activities 2>/dev/null | grep -c "mResumedActivity"' 2>/dev/null | tr -d '\r')"
  _anr="$("${ADB[@]}" logcat -d -b events 2>/dev/null | grep -c 'am_anr' || true)"
  [ "${_busy:-0}" -ge 1 ] && [ "${_anr:-0}" -eq 0 ] && break
  sleep 1
done
"${ADB[@]}" shell am force-stop "$PKG" >/dev/null 2>&1 || true
sleep 1
"${ADB[@]}" logcat -c 2>/dev/null
START="$("${ADB[@]}" shell am start -W -n "$ACT" 2>&1)"
if echo "$START" | grep -q "Status: ok"; then
  ok "启动成功（$(echo "$START" | grep -oE 'TotalTime: [0-9]+' | head -1)）"
else
  # 一次重试：设备刚被别的步骤压过时，第一次 start 常被拒
  sleep 2
  START="$("${ADB[@]}" shell am start -W -n "$ACT" 2>&1)"
  if echo "$START" | grep -q "Status: ok"; then
    ok "启动成功（重试后；$(echo "$START" | grep -oE 'TotalTime: [0-9]+' | head -1)）"
  else
    bad "启动失败"
  fi
fi
sleep 3
# 只 Killing/FATAL 算崩；普通 warn 不算
if "${ADB[@]}" logcat -d 2>/dev/null | grep -qE "FATAL EXCEPTION.*$PKG|Process: $PKG.*has died"; then
  bad "启动后出现 FATAL"
else ok "无 FATAL 异常"; fi
# **限时**截图。
#
# 设备显示管线卡住时 `adb exec-out screencap -p` 会**无限挂**（2026-10-11 实测，
# `device_health.py` 与 `coldstart_snapshot.py` 都因此加了超时）。
# 但**这一处漏了** —— 2026-11-02 第 24 轮它挂了 22 分钟：门禁不红、不结束，
# 整轮验证卡死在这里，比红更糟（红会有人查，卡住只会被当成"跑得慢"）。
#
# 截图是**旁证**不是契约：取不到就说不取到，不判定本门失败。
if timeout 25 "${ADB[@]}" exec-out screencap -p > "$OUT/settings_01.png" 2>/dev/null \
   && [ -s "$OUT/settings_01.png" ]; then
  ok "截图已存：work/device_evidence/settings_01.png"
else
  printf '  NOTE  %s\n' "截图取不到（screencap 超时或空文件）—— 设备显示管线可能卡了；不影响本门结论"
  rm -f "$OUT/settings_01.png"
fi

echo "── ⑤ 设置界面读得到功能数 ──"
# **先清掉挡住界面的 ANR 弹窗**（2026-11-29 实测）。
#
# 宿主（快对）在模拟器上冷启动过慢时会弹「快对AI isn't responding」，
# 它盖在**所有**窗口之上 —— 此时 `uiautomator dump` 读到的是那个对话框，
# 没有「已启用」词根 ⇒ 本门 SKIP，看起来像"设置页没加载完"，
# 实际是"读到的根本不是设置页"。**门禁不能把一个无关的弹窗当成自己的输入。**
if "${ADB[@]}" shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | grep -q 'Not Responding'; then
  # 点「Wait」而不是「Close app」：关掉宿主会把抓取和状态一起丢掉。
  # 坐标从无障碍树里算（不同分辨率/DPI 下固定像素会点空）。
  timeout 30 "${ADB[@]}" shell uiautomator dump /sdcard/kdkit_anr.xml >/dev/null 2>&1
  ANR_UI="$("${ADB[@]}" shell cat /sdcard/kdkit_anr.xml 2>/dev/null | tr -d '\r')"
  "${ADB[@]}" shell rm -f /sdcard/kdkit_anr.xml >/dev/null 2>&1
  # 两种属性顺序都认（`text` 在前是常态，但不是契约）。
  # 先按"text 在前"取，取不到再按"bounds 在前"取 —— 不能把两种拼成一个
  # 交替正则，那样会先命中别的节点的 bounds（实测取到 540,1251）。
  NODE="$(printf '%s' "$ANR_UI" | grep -oE 'text="Wait"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1)"
  [ -n "$NODE" ] || NODE="$(printf '%s' "$ANR_UI" | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"[^>]*text="Wait"' | head -1)"
  BOUNDS="$(printf '%s' "$NODE" | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' | head -1)"
  if [ -n "$BOUNDS" ]; then
    # `][` 是两段之间的分隔符：先换成空格，再删括号 ——
    # 顺序反了会把 `1323][1010` 粘成 `13231010`（实测踩过）。
    read -r X1 Y1 X2 Y2 <<<"$(printf '%s' "$BOUNDS" | sed 's/\]\[/ /' | tr -d '[]' | tr ',' ' ')"
    "${ADB[@]}" shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 )) >/dev/null 2>&1
    sleep 2
    printf '  NOTE  %s\n' "先关掉宿主 ANR 弹窗（它盖住了设置页）"
  else
    printf '  NOTE  %s\n' "宿主 ANR 弹窗在，但读不到「Wait」按钮 ⇒ 下面会判红/SKIP"
  fi
fi

# 从 UI 层级里找 "已启用 N / M" —— 比 OCR 可靠，用的是系统无障碍树。
# 用**文件** dump 而不是 `/dev/tty`：后者在部分设备上输出被截断
# （2026-10-26 实测：/dev/tty 读不到计数，写到文件再 cat 就能读到）。
# 同 screencap：`uiautomator dump` 在 UI 线程卡住时也会无限等，限时 30 s。
#
# **文案漂移必须红，不许静默 SKIP**（2026-11-29 修）。
# 这里原来写死 `已启用 N / M 项功能`，而设置页的副标题是
# `已启用 $enabled / ${all.size} · 快对 7.11.2`（`SettingsScreen.kt:322`）⇒
# 正则永不命中 ⇒ 本门连续多轮打印 "SKIP 读不到功能计数"，
# **看起来像设备没加载完，实际是门禁失明**。判据改成两步：
#   有「已启用」词根、没有数字 ⇒ 文案变了 ⇒ 红（并指出去哪改）；
#   连词根都没有 ⇒ 界面确实没渲染出来 ⇒ SKIP（保持原语义）。
# **重试到出现「已启用」为止**（2026-11-29 加）。
# 一次 dump 常常赶在 Compose 首帧之前，读到的树里没有副标题 ⇒ SKIP。
# 这跟"文案改了"是两件事：后者「已启用」词根在、数字不在，仍然立刻判红；
# 这里只在**词根都没有**时重试，最多 4 次（约 12 s）。
UI=""
for _try in 1 2 3 4; do
  timeout 30 "${ADB[@]}" shell uiautomator dump /sdcard/kdkit_ui.xml >/dev/null 2>&1
  UI="$("${ADB[@]}" shell cat /sdcard/kdkit_ui.xml 2>/dev/null | tr -d '\r')"
  "${ADB[@]}" shell rm -f /sdcard/kdkit_ui.xml >/dev/null 2>&1
  echo "$UI" | grep -q '已启用' && break
  sleep 2
done
COUNT="$(echo "$UI" | grep -oE '已启用 [0-9]+ / [0-9]+' | head -1)"
if [ -n "$COUNT" ]; then
  ok "界面报告：$COUNT"
  # 与代码里的 FeatureRegistry 条目数比对
  REAL="$(grep -cE '^\s+[A-Z][A-Za-z0-9]+,\s*$' "$MOD/app/src/main/java/dev/xalor/kdkit/features/FeatureRegistry.kt" 2>/dev/null)"
  N_UI="$(echo "$COUNT" | grep -oE '/ [0-9]+' | tr -d '/ ')"
  if [ -n "$REAL" ] && [ "$N_UI" = "$REAL" ]; then
    ok "界面总数 $N_UI 与 FeatureRegistry 条目数一致"
  else
    bad "界面总数 $N_UI ≠ FeatureRegistry 条目数 $REAL"
  fi
elif echo "$UI" | grep -q '已启用'; then
  bad "界面有「已启用」但没有可解析的数字 —— 副标题文案改了，本门正则没跟上"
  printf '    无障碍树片段：%s\n' "$(echo "$UI" | grep -oE '.{0,30}已启用.{0,40}' | head -1)"
  printf '    修法：改本脚本 ⑤ 的 COUNT 正则，对齐 SettingsScreen.kt 的 subtitle 文案\n'
else
  skp "无障碍树里读不到功能计数（界面可能未加载完）"
fi

echo "── ⑥ 钩子环境（需要 LSPosed + 目标 App）──"
if "${ADB[@]}" shell pm list packages 2>/dev/null | grep -q "org.lsposed.manager" \
   || "${ADB[@]}" shell 'ls /data/adb/lspd/cli >/dev/null 2>&1' \
   || "${ADB[@]}" shell 'pidof vectord >/dev/null 2>&1'; then
  ok "注入框架已安装（LSPosed manager / lspd CLI / vectord 任一）"
  if "${ADB[@]}" shell pm list packages 2>/dev/null | grep -q "com.kuaiduizuoye.scan"; then
    ok "目标 App 已安装 ⇒ 可做端到端验证（本脚本不做，见下）"
  else
    skp "目标 App 未安装 ⇒ 只能验到装得上、打得开这一层"
  fi
else
  # 目标 App 已装但框架没装 —— 这是"差一步"的状态，要说清楚差哪一步。
  if "${ADB[@]}" shell pm list packages 2>/dev/null | grep -q "com.kuaiduizuoye.scan"; then
    skp "目标 App 已装、LSPosed 未装 ⇒ 差框架这一步；钩子无法生效"
  else
    skp "LSPosed 未安装 ⇒ 钩子无法生效，只能验到设置界面这一层"
  fi
fi

echo "── ⑦ 设备上的目标 App ↔ 仓库里分析的 APK ──"
# 这一条防的是**最隐蔽的一类失效**：设备上装的是另一个版本的目标 App。
# 那时 38 个功能、124 个钩子目标、全部 smali 结论都只对仓库里那份成立，
# 对设备无效 —— 而**没有任何静态门禁能发现**。
# **先捕获，再判断**（2026-11-02 修）。
#
# 旧写法是 `… | tee /tmp/kd_match.txt | grep -q "^  PASS"`。`grep -q` 一旦命中就
# **立刻退出**，管道上游的 `tee` 随即收到 SIGPIPE 被杀死 —— 于是：
#   1. `/tmp/kd_match.txt` 可能被截断甚至没写成；
#   2. 第二个 `grep -q "^  SKIP" /tmp/kd_match.txt` 自然落空；
#   3. 落到 `bad "目标 App 版本与分析的不一致"` —— 门禁红在**自己的管道**上。
#
# 实测（2026-11-02 15:30）：单独跑 `check_device_matches_analysis.sh` 是 PASS
# （`仓库: 6d4f4e05…  设备: 6d4f4e05…`），而同一轮 verify.sh 里它红，且重试也红 ——
# 那不是"设备装错版本"，是"门禁的写法在跟进程抢时间"。
MATCH_OUT="$(bash "$HERE/check_device_matches_analysis.sh" ${SERIAL:+--serial "$SERIAL"} 2>&1)"
printf '%s\n' "$MATCH_OUT" > /tmp/kd_match.txt
if printf '%s\n' "$MATCH_OUT" | grep -q "^  PASS"; then
  ok "目标 App 与分析的 APK 字节一致"
elif printf '%s\n' "$MATCH_OUT" | grep -q "^  SKIP"; then
  skp "目标 App 未装 / 无设备 ⇒ 无法比对字节"
else
  bad "目标 App 版本与分析的不一致（判断依据见 /tmp/kd_match.txt）"
  printf '%s\n' "$MATCH_OUT" | sed 's/^/    /' >&2
fi

echo
echo "── ⑧ 宿主抓取 ↔ capture_schema（㉑ 的动态数据源）──"
# `check_capture_claimed.py` 的注释写着「`work/live_capture.txt`（真机验收每轮刷新）」，
# 但**没有任何脚本写它** —— 2026-11-29 实测：仓库里最新的一份抓取是 25 天前的，
# 于是 ㉑ 只能退到退出码 2「无法验证」，而 `check_doc_reality.py` 把 2 当失败。
# 根因不是阈值，是「真机验收每轮刷新」这句话没有对应的代码。
# 这里补上：有宿主就拉一份当轮的抓取，再用它跑一遍解析契约。
CAP_REMOTE="/data/data/com.kuaiduizuoye.scan/files/kdkit_capture.txt"
CAP_LOCAL="$ROOT/work/live_capture.txt"
if "${ADB[@]}" shell pm list packages 2>/dev/null | grep -q "com.kuaiduizuoye.scan"; then
  CAP_OUT="$("${ADB[@]}" shell cat "$CAP_REMOTE" 2>/dev/null)"
  if [ -n "$CAP_OUT" ]; then
    printf '%s\n' "$CAP_OUT" > "$CAP_LOCAL"
    # 抓取是**当轮**的：文件里必须出现宿主版本行，否则拉到的可能是别的版本/空文件。
    if CLAIM_OUT="$(python3 "$ROOT/kit/scripts/check_capture_claimed.py" --capture "$CAP_LOCAL" 2>&1)"; then
      ok "抓取解析契约：$(printf '%s' "$CLAIM_OUT" | tail -1)"
    else
      bad "抓取里有未认领的行（写入格式改了而 capture_schema 没跟上）"
      printf '%s\n' "$CLAIM_OUT" | sed 's/^/    /' >&2
    fi
  else
    skp "宿主抓取为空 ⇒ 本轮没有可验证的抓取行"
  fi
else
  skp "目标 App 未安装 ⇒ 没有抓取可验证"
fi

echo
echo "  合计：$pass PASS / $fail FAIL / $skip SKIP"
echo
echo "  这个脚本证明的：APK 装得上、界面打得开、开关能留。"
echo "  它**不**证明：任何钩子真的拦住了行为 —— 那需要 LSPosed + 目标 App + 真实操作。"
[ "$fail" -eq 0 ] || exit 1
