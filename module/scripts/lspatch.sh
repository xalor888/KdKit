#!/usr/bin/env bash
# C2 免 root：用 LSPatch 把 KdKit 模块**内嵌**进快对 APK，产出一个装了就能用的 APK。
#
# 前提：设备/模拟器**没有** root（不需要 Magisk / LSPosed / Vector）。
# 原理：LSPatch 把 libxposed 的 loader 与模块 dex 一起塞进宿主 APK，
# 模块代码由 loader 在应用进程内加载 —— 不需要任何系统级注入。
#
# 用法：
#   module/scripts/lspatch.sh [--jar PATH] [--host PATH] [--out DIR]
#
# 默认：
#   jar  = $LSPATCH_JAR 或 /tmp/lspatch/lspatch.jar
#   host = <repo>/reference/apks/kuaiduizuoye-7.12.0-user.apk
#   out  = <repo>/module/app/build/outputs/lspatch
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_DIR="$(cd "$MODULE_DIR/.." && pwd)"

JAR="${LSPATCH_JAR:-/tmp/lspatch/lspatch.jar}"
HOST="$REPO_DIR/reference/apks/kuaiduizuoye-7.12.0-user.apk"
OUT="$MODULE_DIR/app/build/outputs/lspatch"
MODULE_APK="$MODULE_DIR/app/build/outputs/apk/release/app-release.apk"

while [ $# -gt 0 ]; do
  case "$1" in
    --jar)  JAR="$2"; shift 2 ;;
    --host) HOST="$2"; shift 2 ;;
    --out)  OUT="$2"; shift 2 ;;
    --module) MODULE_APK="$2"; shift 2 ;;
    *) echo "unknown arg: $1" >&2; exit 1 ;;
  esac
done

[ -f "$JAR" ] || {
  echo "LSPatch CLI jar not found: $JAR" >&2
  echo "下载：curl -L -o /tmp/lspatch/lspatch.jar \\" >&2
  echo "  https://github.com/LSPosed/LSPatch/releases/download/v0.6/jar-v0.6-398-release.jar" >&2
  exit 1
}
[ -f "$HOST" ] || { echo "host APK not found: $HOST" >&2; exit 1; }
[ -f "$MODULE_APK" ] || {
  echo "module APK not found: $MODULE_APK" >&2
  echo "先构建：cd module && JAVA_HOME=\$(/usr/libexec/java_home -v 21) ./gw --offline assembleRelease" >&2
  exit 1
}

mkdir -p "$OUT"

echo "LSPatch: $(java -jar "$JAR" --help 2>&1 | head -1)"
echo "host:   $HOST"
echo "module: $MODULE_APK"
echo "out:    $OUT"

# -m 内嵌模块；-f 覆盖已有产物；--sigbypasslv 1 让宿主校验自身签名时放行
# （快对有些 SDK 会自校验签名，不打开会在启动早期崩）。
java -jar "$JAR" -m "$MODULE_APK" -f --sigbypasslv 1 -o "$OUT" "$HOST" 2>&1 \
  | grep -vE '^WARNING|^Processing|^Parsing|^Register|^Adding|^Writing|^Done\.' || true

RESULT="$(ls -t "$OUT"/*-lspatched.apk 2>/dev/null | head -1)"
[ -n "$RESULT" ] || { echo "LSPatch 没有产出 APK" >&2; exit 1; }

echo
echo "built: $RESULT"
ls -la "$RESULT"
echo
echo "安装（无需 root）："
echo "  adb install -r '$RESULT'"
echo "验证："
echo "  adb logcat -s KdKit:*   # 应看到 module loaded (framework=LSPatch) / HookCore ready"
