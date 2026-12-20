#!/usr/bin/env bash
# 免 root 打包：把 KdKit 内嵌进快对原版 APK（LSPatch 本地模式），产出一个装了就能用的 APK。
#
# 用途：设备**没有** Magisk / LSPosed / Vector 时，模块靠 LSPatch 的 loader 在宿主进程内加载。
# 不需要任何系统级注入，装完即可用（但签名与原版不同，见 docs/DEPLOY.md「已知限制」）。
#
# 用法：
#   module/scripts/pack_lspatch.sh [-s LEVEL] [-o DIR] [-m MODULE_APK] [-d] [HOST_APK]
#
#   -s LEVEL    签名绕过级别，默认 2（pm + openat）。3 会 instrument 原生代码读 APK，
#               快对自身校验代码可能因此检出，除非 2 不够否则别用。
#   -o DIR      输出目录，默认 <repo>/work/noroot
#   -m PATH     指定模块 APK（默认自动找最新的 app-release.apk）
#   -j PATH     指定 lspatch jar（默认 $LSPATCH_JAR 或 work/vendor/lspatch-jm.jar）
#   -d          产物设为 debuggable（免 root 下用 run-as 读宿主私有目录排障；代价是能被调试）
#   HOST_APK    指定快对原版（默认自动找 work/apk_7132/ 下最新的 7.13.2）
#
# 环境变量：
#   LSPATCH_JAR  覆盖 jar 路径
#   JAVA_HOME    指定 JDK（默认用 java_home 的 21；系统 java 27 也能跑，但 AGP 构建不行）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_DIR="$(cd "$MODULE_DIR/.." && pwd)"

# LSPatch v1.2 (JingMatrix)。官方 v0.6 在 Android 16 上会
# NoSuchFieldError: AppBindData#compatInfo —— 别换回去。
DEFAULT_JAR="$REPO_DIR/work/vendor/lspatch-jm.jar"
JAR="${LSPATCH_JAR:-$DEFAULT_JAR}"
OUT="$REPO_DIR/work/noroot"
LEVEL=2
MODULE_APK=""
HOST_APK=""
DEBUGGABLE=""

say() { printf '%s\n' "$*"; }
die() { printf '错误：%s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
  case "$1" in
    -s|--sigbypasslv) LEVEL="${2:?-s 需要一个级别}"; shift 2 ;;
    -o|--out)         OUT="${2:?-o 需要一个目录}"; shift 2 ;;
    -m|--module)      MODULE_APK="${2:?-m 需要一个 APK}"; shift 2 ;;
    -j|--jar)         JAR="${2:?-j 需要一个 jar}"; shift 2 ;;
    -d|--debuggable)  DEBUGGABLE="-d"; shift ;;
    -h|--help)        awk 'NR>1 { if ($0 !~ /^#/) exit; sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"; exit 0 ;;
    -*)               die "未知参数：$1（-h 看用法）" ;;
    *)                HOST_APK="$1"; shift ;;
  esac
done

# ---------- 1. lspatch jar ----------
if [ ! -f "$JAR" ]; then
  say "找不到 LSPatch CLI jar：$JAR"
  say ""
  say "去这里下（JingMatrix 的 v1.2，官方 v0.6 在 Android 16 会崩）："
  say "  https://github.com/JingMatrix/LSPatch/releases"
  say "  选 jar-v1.2-*.jar，放到："
  say "  mkdir -p '$REPO_DIR/work/vendor'"
  say "  curl -L -o '$DEFAULT_JAR' <上面的 jar 下载地址>"
  say ""
  say "或用 -j/--jar 指定已有路径，或设 LSPATCH_JAR 环境变量。"
  exit 1
fi

# ---------- 2. 模块 APK（自动找最新） ----------
if [ -z "$MODULE_APK" ]; then
  APK_DIR="$MODULE_DIR/app/build/outputs/apk/release"
  # 排除 -unsigned / -debug 变体，只认 release 主产物
  MODULE_APK="$(ls -t "$APK_DIR"/app-release*.apk 2>/dev/null | grep -v -e '-unsigned' -e '-debug' | head -1 || true)"
fi
if [ -z "$MODULE_APK" ] || [ ! -f "$MODULE_APK" ]; then
  die "找不到模块 APK。先构建：
  cd '$MODULE_DIR' && JAVA_HOME=\$(/usr/libexec/java_home -v 21) ./gw --offline assembleRelease"
fi

# ---------- 3. 快对原版（自动找最新 7.13.2） ----------
if [ -z "$HOST_APK" ]; then
  # 优先 work/apk_7132/，其次仓库根目录下的 7.13.2 包；都不在才退回任意 com.kuaiduizuoye.scan-*.apk
  HOST_APK="$(ls -t "$REPO_DIR/work/apk_7132"/com.kuaiduizuoye.scan-*.apk 2>/dev/null | head -1 || true)"
  [ -n "$HOST_APK" ] || HOST_APK="$(ls -t "$REPO_DIR"/com.kuaiduizuoye.scan-7.13.2*.apk 2>/dev/null | head -1 || true)"
  [ -n "$HOST_APK" ] || HOST_APK="$(ls -t "$REPO_DIR"/com.kuaiduizuoye.scan-*.apk 2>/dev/null | head -1 || true)"
fi
[ -n "$HOST_APK" ] && [ -f "$HOST_APK" ] || die "找不到快对原版 APK（期望 work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk）"

# ---------- 4. java ----------
command -v java >/dev/null 2>&1 || die "找不到 java。装 JDK 21：brew install --cask temurin@21"
JAVA_BIN=java
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
fi

mkdir -p "$OUT"

# 清掉同名旧产物，避免 -f 之外的残留让人误读（LSPatch 自己也会覆盖，这里只是保证日志干净）
HOST_BASE="$(basename "$HOST_APK" .apk)"

say "LSPatch  : $JAR"
say "           $("$JAVA_BIN" -jar "$JAR" --help 2>&1 | head -1)"
say "host     : $HOST_APK ($(du -h "$HOST_APK" | cut -f1))"
say "module   : $MODULE_APK ($(du -h "$MODULE_APK" | cut -f1))"
say "out      : $OUT"
say "sigbypass: level $LEVEL"
[ -n "$DEBUGGABLE" ] && say "debuggable: 是（可用 run-as 读宿主私有目录，代价是能被调试）"
say ""

# -f 覆盖已有产物；-l 签名绕过级别；-m 内嵌模块；-o 输出目录；-d 可选 debuggable
# LSPatch 会把 ManifestTagVisitor 的每个节点都打到 stdout（几百行），只保留有信息量的行。
set +e
"$JAVA_BIN" -jar "$JAR" -f -l "$LEVEL" -m "$MODULE_APK" -o "$OUT" ${DEBUGGABLE:+"$DEBUGGABLE"} "$HOST_APK" 2>&1 \
  | grep -vE '^(WARNING|Processing|Parsing|Register|Adding|Writing|Done\.)' \
  | grep -vE 'ManifestTagVisitor|^\s*$' || true
PIPE_RC=${PIPESTATUS[0]}
set -e
[ "$PIPE_RC" -eq 0 ] || die "LSPatch 退出码 $PIPE_RC"

# ---------- 5. 找产物 ----------
RESULT="$(ls -t "$OUT"/*-lspatched.apk 2>/dev/null | head -1 || true)"
[ -n "$RESULT" ] || die "LSPatch 没产出 *-lspatched.apk（看上面的输出）"

SIZE_BYTES=$(wc -c <"$RESULT" | tr -d ' ')
SIZE_H="$(du -h "$RESULT" | cut -f1)"

# 产物里的 versionCode / 包名，装机前核对用
BT="$(ls -d "$HOME"/Library/Android/sdk/build-tools/* 2>/dev/null | tail -1 || true)"
BADGING=""
if [ -n "$BT" ] && [ -x "$BT/aapt2" ]; then
  BADGING="$("$BT/aapt2" dump badging "$RESULT" 2>/dev/null | head -1 || true)"
fi

say ""
say "产物 : $RESULT"
say "大小 : $SIZE_H ($SIZE_BYTES bytes)"
[ -n "$BADGING" ] && say "清单 : $BADGING"
say ""
say "装机（免 root 设备，注意 -s 指定设备）—— 只装一个包："
say "  adb -s \$SERIAL install -r '$RESULT'"
say ""
say "改开关：快对 → 我的 → 设置 → 「KdKit 模块设置」（内嵌设置页，无需第二个 APK）"
say ""
say "验证："
say "  adb -s \$SERIAL logcat -d | grep -E 'module loaded|HookCore'"
say "  期望：module loaded (api=102, framework=LSPatch 1.2)"
say "        HookCore audit: ready <N>/<N> features, hooks <N> ok / 0 failed"
say ""
say "注意：装了这个之后**不要再装原版快对**（签名不同会冲突）。"
say ""
say "⚠️  这个打出来的包**不要对外发布** —— 它含快对本体（重新签名）。"
say "    只给自己用，别上传网盘/发群/放进 release。"
say "    公开仓库只发 KdKit-<版本>.apk（纯模块）。"
