#!/usr/bin/env bash
# 产物断言：APK 必须被管理器识别为**现代 libxposed 模块**。
#
# 为什么单独一道门：源码看起来再对，只要打包时多出一条 meta-data，管理器就
# 无条件给模块打上「此模块使用了已废弃且即将移除的功能」的横幅。判据在两代
# 管理器里是一致的：
#
#   LSPosed  ModuleUtil.isLegacyModule(info)
#              = info.metaData.containsKey("xposedminversion")
#   Vector   ModuleDetection: legacy = metaData.containsKey("xposedminversion")
#              modern = APK 里有 META-INF/xposed/java_init.list
#
# 也就是说 `xposedminversion` 是**唯一**的 legacy 判据，而它是否出现取决于
# 最终 APK，不取决于源码 —— 依赖 AAR 的 manifest merge 也能把它带回来。
#
# 用法：
#   module/scripts/check_modern_apk.sh                     # 默认 release 产物
#   module/scripts/check_modern_apk.sh path/to/app.apk     # 指定 APK（发版前验线上包）
#
# 退出码：0 = 全过；1 = 有断言不成立；2 = 环境缺工具（不算通过）。
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
MODULE="$(cd "$HERE/.." && pwd)"
APK="${1:-$MODULE/app/build/outputs/apk/release/app-release.apk}"

if [ ! -f "$APK" ]; then
  echo "✗ 找不到 APK: ${APK}（先 ./gw --offline assembleRelease）" >&2
  exit 2
fi

AAPT2="${AAPT2:-}"
if [ -z "$AAPT2" ]; then
  # SDK 根路径只认 sdk_paths.sh（门禁 ㉠ 会查写死路径）。版本目录不写死：
  # 取 build-tools 下版本号最大的那个，换 SDK / 升级 build-tools 都不用改这里。
  . "$MODULE/../kit/scripts/sdk_paths.sh"
  for c in \
    "$(command -v aapt2 2>/dev/null)" \
    $(ls -d "$SDK_ROOT"/build-tools/*/aapt2 2>/dev/null | sort -V -r); do
    if [ -n "$c" ] && [ -x "$c" ]; then AAPT2="$c"; break; fi
  done
fi
if [ -z "$AAPT2" ] || [ ! -x "$AAPT2" ]; then
  echo "✗ 找不到 aapt2（设 AAPT2=/path/to/aapt2）" >&2
  exit 2
fi

MANIFEST="$("$AAPT2" dump xmltree --file AndroidManifest.xml "$APK" 2>/dev/null)"
if [ -z "$MANIFEST" ]; then
  echo "✗ 读不出 AndroidManifest.xml: $APK" >&2
  exit 2
fi

FAIL=0
ok()   { printf '  ✓ %s\n' "$1"; }
bad()  { printf '  ✗ %s\n' "$1"; FAIL=1; }

echo "▶ 现代模块产物断言：$(basename "$APK")"

# ① legacy 判据：这条存在 ⇒ 管理器一定显示「已废弃且即将移除的功能」。
if printf '%s\n' "$MANIFEST" | grep -q '"xposedminversion"'; then
  bad 'manifest 仍含 meta-data xposedminversion（legacy 横幅的唯一判据）'
else
  ok 'manifest 无 xposedminversion'
fi

# ② 经典 prefs 发布文件通道；现代模块走 getRemotePreferences()，留着是误导。
if printf '%s\n' "$MANIFEST" | grep -q '"xposedsharedprefs"'; then
  bad 'manifest 仍含 meta-data xposedsharedprefs（应走远程 prefs）'
else
  ok 'manifest 无 xposedsharedprefs'
fi

# ③ 现代入口三件套必须真的打进 APK。
LIST="$(unzip -Z1 "$APK" 2>/dev/null || unzip -l "$APK" 2>/dev/null | awk 'NR>3 && NF>=4 {print $4}')"
for f in META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list; do
  if printf '%s\n' "$LIST" | grep -qx "$f"; then
    ok "含 $f"
  else
    bad "缺 ${f}（管理器/守护进程识别不到现代入口）"
  fi
done

# ④ 经典入口必须不存在：框架只在 targetApiVersion < 101 时读它，
#    同时保留两个入口会让「到底走哪条」取决于框架版本，不可预测。
if printf '%s\n' "$LIST" | grep -qx 'assets/xposed_init'; then
  bad '仍含 assets/xposed_init（与 META-INF/xposed 双入口，旧路径残留）'
else
  ok '无 assets/xposed_init'
fi

# ⑤ module.prop 的 API 等级：≥101 才是现代加载策略；落后于框架 LIB_API 会另报「API 落后」。
# 注意用 ERE（-E）：macOS 的 BSD sed 不认 `\+`，用 BRE 会让这里静默读空、
# 把正确的产物判成 "targetApiVersion 缺失"。这道门自己不能有这种假红。
PROP="$(unzip -p "$APK" META-INF/xposed/module.prop 2>/dev/null || true)"
TARGET_API="$(printf '%s\n' "$PROP" | sed -nE 's/^[[:space:]]*targetApiVersion[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' | head -1)"
MIN_API="$(printf '%s\n' "$PROP" | sed -nE 's/^[[:space:]]*minApiVersion[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' | head -1)"
if [ -n "$TARGET_API" ] && [ "$TARGET_API" -ge 101 ]; then
  ok "targetApiVersion=${TARGET_API}（≥101 ⇒ 现代加载策略）"
else
  bad "targetApiVersion=${TARGET_API:-缺失}（必须 ≥101，否则框架回落到 legacy 路径）"
fi
if [ -n "$MIN_API" ] && [ "$TARGET_API" = "$MIN_API" ]; then
  ok "minApiVersion=${MIN_API}（与 targetApiVersion 一致）"
else
  bad "minApiVersion=${MIN_API:-缺失} 与 targetApiVersion=${TARGET_API:-缺失} 不一致"
fi

# ⑥ 设置侧服务 provider 必须在，且 exported：守护进程靠它把 IXposedService 推进来。
if printf '%s\n' "$MANIFEST" | grep -q 'libxposed.service.XposedProvider'; then
  if printf '%s\n' "$MANIFEST" | grep -A6 'libxposed.service.XposedProvider' | grep -q 'exported.*=true\|exported(0x01010010)=(type 0x12)0xffffffff'; then
    ok 'XposedProvider 存在且 exported=true'
  else
    bad 'XposedProvider 存在但 exported 不为 true（设置侧写不了远程配置）'
  fi
else
  bad '缺 libxposed.service.XposedProvider（设置侧远程 prefs 通道不可用）'
fi

if [ "$FAIL" -ne 0 ]; then
  echo "✗ 产物不满足现代模块要求" >&2
  exit 1
fi
echo "✓ 产物是现代 libxposed 模块（不会被标记 legacy）"
