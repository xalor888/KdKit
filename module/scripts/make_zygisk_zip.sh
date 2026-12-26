#!/usr/bin/env bash
# 把 KdKit APK + 原生 Zygisk loader 打成可直接刷入 Magisk / KernelSU 的 Zygisk 模块 ZIP。
#
# Zygisk 路径是「自给自足」的：不需要 LSPosed / Vector。loader 在 zygote fork 出的
# 宿主进程里（postAppSpecialize）自己用 InMemoryDexClassLoader 加载 APK 的 dex，
# 再通过 LSPlant 跑完整 HookCore（与 LSPosed/Vector、LSPatch 同一套 54 个功能）。
#
# 产物结构（与内核/框架无关的通用 Magisk 模块格式，KernelSU + ksud 同样识别）：
#   module.prop                         模块元数据（id=kdkit_zygisk）
#   kdkit.apk                           模块本体（dex + jniLibs 依赖库）
#   zygisk/arm64-v8a.so                 原生 loader（由 module/zygisk/native 编译）
#   customize.sh                        安装时提示，设好权限
#   META-INF/com/google/android/{update-binary,updater-script}
#
# 用法：
#   module/scripts/make_zygisk_zip.sh [APK] [OUT_ZIP]
#   APK 默认 = module/app/build/outputs/apk/release/app-release.apk
#   OUT 默认 = module/app/build/outputs/zygisk/KdKit-zygisk-<versionName>.zip
#
# 环境变量：
#   ANDROID_NDK_HOME / ANDROID_NDK_ROOT  指定 NDK（否则自动找 $ANDROID_HOME/ndk 或
#                                        ~/Library/Android/sdk/ndk 下最新的 NDK）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

APK="${1:-$MODULE_DIR/app/build/outputs/apk/release/app-release.apk}"
if [ ! -f "$APK" ]; then
  echo "APK not found: $APK" >&2
  echo "先构建：cd module && JAVA_HOME=\$(/usr/libexec/java_home -v 21) ./gw --offline assembleRelease" >&2
  exit 1
fi

VC="$(grep -oE 'versionCode = [0-9]+' "$MODULE_DIR/app/build.gradle.kts" | head -1 | grep -oE '[0-9]+')"
VN="$(grep -oE 'versionName = "[^"]+"' "$MODULE_DIR/app/build.gradle.kts" | head -1 | sed 's/.*"\(.*\)"/\1/')"
OUT="${2:-$MODULE_DIR/app/build/outputs/zygisk/KdKit-zygisk-${VN}.zip}"
# 之后要 `cd "$STAGE"` 打包，相对路径会解析错（zip 报 No such file or directory），先转绝对路径。
case "$OUT" in /*) ;; *) OUT="$PWD/$OUT" ;; esac

# ---------- NDK ----------
find_ndk() {
  local cand
  for cand in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}" "${ANDROID_NDK:-}"; do
    [ -n "$cand" ] && [ -d "$cand" ] && { printf '%s\n' "$cand"; return 0; }
  done
  for base in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
    [ -n "$base" ] && [ -d "$base/ndk" ] || continue
    if [ -d "$base/ndk/29.0.14033849" ]; then
      cand="$base/ndk/29.0.14033849"
    else
      cand="$(ls -d "$base"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
    fi
    [ -n "$cand" ] && [ -d "$cand" ] && { printf '%s\n' "$cand"; return 0; }
  done
  return 1
}
NDK="$(find_ndk || true)"
if [ -z "$NDK" ]; then
  echo "找不到 Android NDK（设置 ANDROID_NDK_HOME，或把 NDK 放在 \$ANDROID_HOME/ndk/）" >&2
  exit 1
fi
CXX="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android24-clang++ 2>/dev/null | head -1 || true)"
if [ -z "$CXX" ]; then
  echo "NDK 里没有 aarch64-linux-android24-clang++：$NDK" >&2
  exit 1
fi
NM="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-nm 2>/dev/null | head -1 || true)"

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

# ---------- 1. 编译 Zygisk loader ----------
ZYG="$MODULE_DIR/zygisk"
SO="$STAGE/libkdkit_zygisk.so"
echo "[zygisk] NDK   : $NDK"
echo "[zygisk] compile loader ..."
"$CXX" -shared -fPIC -std=c++20 -O2 -static-libstdc++ \
  -I"$ZYG/native/include" -I"$ZYG" \
  "$ZYG/native/kdkit_zygisk.cpp" \
  "$ZYG/native/art_symbols.cpp" \
  "$ZYG/native/lsplant_bridge.cpp" \
  "$ZYG/native/artmethod_hook.cpp" \
  "$ZYG/native/inline_hook.cpp" \
  "$ZYG/native/third_party/liblzma-android.a" \
  -o "$SO" -llog -lz -ldl
if [ -n "$NM" ]; then
  # 入口符号必须在；项目内部符号不能是未定义（踩过：漏编 inline_hook.cpp 导致
  # zygiskdlopen 报 cannot locate symbol "kdkit_inline_hook_probe"）。
  "$NM" -D --defined-only "$SO" | grep -q 'zygisk_module_entry' \
    || { echo "loader 缺少 zygisk_module_entry" >&2; exit 1; }
  if "$NM" -D --undefined-only "$SO" | grep -qE 'kdkit_|lsplant|shadowhook'; then
    echo "loader 里有未定义的项目符号：" >&2
    "$NM" -D --undefined-only "$SO" | grep -E 'kdkit_|lsplant|shadowhook' >&2
    exit 1
  fi
fi

# ---------- 2. 组装模块 ----------
mkdir -p "$STAGE/zygisk" "$STAGE/META-INF/com/google/android"
mv "$SO" "$STAGE/zygisk/arm64-v8a.so"
cp "$APK" "$STAGE/kdkit.apk"

cat > "$STAGE/module.prop" <<PROP
id=kdkit_zygisk
name=KdKit Zygisk
version=${VN} (${VC})
versionCode=${VC}
author=xalor
description=KdKit —— 快对（com.kuaiduizuoye.scan）的 Zygisk 自给自足增强模块：去广告、会员推广清理、视频讲解等 54 个功能
PROP

cat > "$STAGE/customize.sh" <<'SH'
#!/system/bin/sh
# Magisk / KernelSU 通用：解压后设置权限。不安装额外 APK —— loader 直接从
# 模块目录读 kdkit.apk，设置界面可选装同版本的独立 KdKit APK。
ui_print "- KdKit Zygisk: 安装 loader 与 kdkit.apk"
if command -v set_perm_recursive >/dev/null 2>&1; then
  set_perm_recursive "$MODPATH" 0 0 0755 0644
  set_perm "$MODPATH/zygisk/arm64-v8a.so" 0 0 0644
fi
ui_print "- KdKit Zygisk: 已就位，重启后生效（需 Magisk 内置 Zygisk / ZygiskNext / ReZygisk）"
SH
chmod 755 "$STAGE/customize.sh"

cat > "$STAGE/META-INF/com/google/android/updater-script" <<'SH'
#MAGISK
SH

cat > "$STAGE/META-INF/com/google/android/update-binary" <<'SH'
#!/sbin/sh
#################
# Magisk 模块安装入口（旧版兼容）。真正的安装逻辑在 customize.sh。
#################
umask 022
OUTFD=$2
ZIPFILE=$3

mount /data 2>/dev/null
[ -f /data/adb/magisk/util_functions.sh ] || { echo "! 需要 Magisk v20.4+"; exit 1; }
. /data/adb/magisk/util_functions.sh

install_module
exit 0
SH
chmod 755 "$STAGE/META-INF/com/google/android/update-binary"

mkdir -p "$(dirname "$OUT")"
rm -f "$OUT"
( cd "$STAGE" && zip -qrX "$OUT" . )
rm -f "$STAGE/libkdkit_zygisk.so"

echo ""
echo "产物 : $OUT"
echo "大小 : $(wc -c <"$OUT" | tr -d ' ') bytes"
if command -v sha256sum >/dev/null 2>&1; then
  echo "SHA256: $(sha256sum "$OUT" | awk '{print $1}')"
else
  echo "SHA256: $(shasum -a 256 "$OUT" | awk '{print $1}')"
fi
unzip -l "$OUT"
