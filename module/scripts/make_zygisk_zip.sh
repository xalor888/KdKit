#!/usr/bin/env bash
# 把已构建的 KdKit APK 打成 **Magisk / KernelSU 可直接刷入的模块 ZIP**。
#
# 为什么是"Magisk 模块"而不是 WeKit 那种"自带 Zygisk native loader"：
# KdKit 已经是现代 libxposed 模块（`META-INF/xposed/*`），Vector / LSPosed 的 Zygisk
# 部分负责注入，模块侧只需要**被装进 /data/adb/modules 并注册进框架**。
# 自己再写一套 LSPlant loader 属于重复实现，而且会和框架打架（任务书 §5 C1 也这么要求）。
#
# 产物结构：
#   module.prop                       Magisk 模块元数据
#   customize.sh                      安装时把 APK 装进系统（pm install）
#   service.sh                        开机后确保模块在框架里是 enabled
#   uninstall.sh                      卸载时清掉 /data/adb/kdkit
#   kdkit.apk                         模块本体
#   META-INF/com/google/android/update-binary   Magisk 旧版安装器入口
#   META-INF/com/google/android/updater-script
#
# 用法：
#   module/scripts/make_zygisk_zip.sh [APK] [OUT_ZIP]
# 默认 APK = module/app/build/outputs/apk/release/app-release.apk
# 默认 OUT = module/app/build/outputs/zygisk/kdkit-zygisk-<versionName>.zip
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

APK="${1:-$MODULE_DIR/app/build/outputs/apk/release/app-release.apk}"
if [ ! -f "$APK" ]; then
  echo "APK not found: $APK" >&2
  echo "先构建：cd module && JAVA_HOME=\$(/usr/libexec/java_home -v 21) ./gw --offline assembleRelease" >&2
  exit 1
fi

# 从 APK 里读版本号（不依赖 aapt：直接读 build.gradle.kts，构建时已同步）
VC=$(grep -oE 'versionCode = [0-9]+' "$MODULE_DIR/app/build.gradle.kts" | head -1 | grep -oE '[0-9]+')
VN=$(grep -oE 'versionName = "[^"]+"' "$MODULE_DIR/app/build.gradle.kts" | head -1 | sed 's/.*"\(.*\)"/\1/')
OUT="${2:-$MODULE_DIR/app/build/outputs/zygisk/kdkit-zygisk-${VN}.zip}"

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

cp "$APK" "$STAGE/kdkit.apk"

cat > "$STAGE/module.prop" <<PROP
id=kdkit
name=KdKit
version=${VN} (${VC})
versionCode=${VC}
author=xalor
description=KdKit —— 快对作业增强（现代 libxposed 模块）。刷入后自动安装 APK 并注册到 Vector / LSPosed。
PROP

cat > "$STAGE/customize.sh" <<'SH'
#!/system/bin/sh
# 不设 SKIPUNZIP：让 Magisk 自己把 zip 里的文件（含 kdkit.apk）解压到 $MODPATH。
# 之前设了 SKIPUNZIP=1 再自己 unzip，设备上只留下一个空的 update 标记 ——
# Android 自带 unzip 对 pattern 参数的支持不可靠（2026-12-07 实测）。

ui_print "- KdKit: 安装 APK"

if [ -f "$MODPATH/kdkit.apk" ]; then
  pm install -r -d "$MODPATH/kdkit.apk" >/dev/null 2>&1 \
    && ui_print "- KdKit: APK 已安装" \
    || ui_print "! KdKit: pm install 失败（可开机后在文件管理器里手动安装 $MODPATH/kdkit.apk）"
else
  ui_print "! KdKit: 模块包里没有 kdkit.apk（MODPATH=${MODPATH}）"
fi

mkdir -p /data/adb/kdkit
ui_print "- KdKit: 模块已就位，重启后生效"
SH
chmod 755 "$STAGE/customize.sh"

cat > "$STAGE/service.sh" <<'SH'
#!/system/bin/sh
# 开机后（late_start service）确保 KdKit 在 Vector / LSPosed 里是 enabled 且 scope 含快对。
# 只做"修正"，不改用户其它设置；找不到框架就静默退出，不影响开机。
MODDIR="${0%/*}"
until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 5; done
sleep 5

DB=/data/adb/lspd/config/modules_config.db
PKG=io.github.xalor888.kdkit
SCOPE=com.kuaiduizuoye.scan

if [ ! -f "$DB" ]; then
  log -t KdKit "no lspd db, skip"
  exit 0
fi

APK=$(pm path "$PKG" 2>/dev/null | sed 's/package://' | tr -d '\r')
if [ -z "$APK" ]; then
  log -t KdKit "module apk not installed"
  exit 0
fi

# 模块没登记过就插一条；登记过就把 apk_path 校正成当前路径（重装后路径会变）。
MID=$(sqlite3 "$DB" "select mid from modules where module_pkg_name='$PKG';" 2>/dev/null)
if [ -z "$MID" ]; then
  sqlite3 "$DB" "insert into modules(module_pkg_name, apk_path, enabled, auto_include) values('$PKG','$APK',1,1);" 2>/dev/null
  MID=$(sqlite3 "$DB" "select mid from modules where module_pkg_name='$PKG';" 2>/dev/null)
  log -t KdKit "registered module mid=$MID"
else
  sqlite3 "$DB" "update modules set apk_path='$APK', enabled=1 where mid=$MID;" 2>/dev/null
fi

if [ -n "$MID" ]; then
  N=$(sqlite3 "$DB" "select count(*) from scope where mid=$MID and app_pkg_name='$SCOPE';" 2>/dev/null)
  [ "${N:-0}" = "0" ] && sqlite3 "$DB" "insert into scope(mid, app_pkg_name, user_id) values($MID,'$SCOPE',0);" 2>/dev/null
fi
log -t KdKit "service.sh done mid=$MID"
SH
chmod 755 "$STAGE/service.sh"

cat > "$STAGE/uninstall.sh" <<'SH'
#!/system/bin/sh
rm -rf /data/adb/kdkit
SH
chmod 755 "$STAGE/uninstall.sh"

mkdir -p "$STAGE/META-INF/com/google/android"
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
[ -f /data/adb/magisk/util_functions.sh ] || { echo "! 需要 Magisk"; exit 1; }
. /data/adb/magisk/util_functions.sh

install_module
exit 0
SH
chmod 755 "$STAGE/META-INF/com/google/android/update-binary"

mkdir -p "$(dirname "$OUT")"
rm -f "$OUT"
( cd "$STAGE" && zip -qr "$OUT" . -x '.*' )

echo "built: $OUT"
unzip -l "$OUT"
