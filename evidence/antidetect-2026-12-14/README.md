# 反检测：`VersionedPackage` + `queryIntentActivities`（2026-12-14）

设备 `68d27120`（M332BF / Android 17 / SDK 37），快对 `7.13.0 / 1900`，
KdKit 本轮构建（`1.6.4 / 63` 之前的开发包，包名 `io.github.xalor888.kdkit`）。

## 改了什么

| 探测面 | 之前 | 现在 |
|---|---|---|
| `getPackageInfo(VersionedPackage, int)`（Android 11+） | `denyPackage` 只取首参 `String`，这条重载直接漏过 | 反射取 `.getPackageName()` 后走同一套判断 |
| `queryIntentActivities(Intent, int)` | 完全没有过滤 | after 钩子按 `activityInfo.packageName` 剔除模块/框架项 |
| 钩子异常语义 | `PROTECTIVE` 吞掉回调抛的 `NameNotFoundException`，宿主仍拿到真实结果 | 这两类钩子显式 `PASSTHROUGH`，异常按设计抛给调用方 |

最后一条是本轮真机才暴露的根因：`String` 重载此前也"装上了但没生效"，
`versionedPackage blocked=false(no exception)` 就是它被吞掉的直接证据。

## 真机证据

`logcat-selfcheck.txt` 是 `adb logcat -d -s KdKit:I` 原样输出，关键行：

```
AntiDetect selfcheck[t+6s]: pkgs=392 seesModule=false seesFramework=false
  /data/adb=false /data/app~kdkit=null exec(su).exit=1 forName(XposedBridge)=false
  prop(ro.debuggable)=0 prop(ro.secure)=1
  versionedPackage blocked=true intentActivities dropped=true
```

对照真值（同一台设备，模块外读取）：

| 真值 | 命令 | 结果 |
|---|---|---|
| 模块确实装着 | `pm list packages \| grep kdkit` | `package:io.github.xalor888.kdkit` |
| launcher 确实有模块 Activity | `cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER` | `packageName=io.github.xalor888.kdkit` 出现 2 次（ActivityInfo + ApplicationInfo） |
| `/data/adb` 确实存在 | 设备已 root + LSPosed | 模块内读 `false` = 过滤生效 |

`versionedPackage blocked=true` 的判定不是"调用了过滤函数"，而是真的执行了
`pm.getPackageInfo(VersionedPackage(MODULE_PKG,1), 0)` 并捕获到
`NameNotFoundException`；`intentActivities dropped=true` 是用
`setPackage(MODULE_PKG)` 把查询范围缩到模块本身：过滤前必有 1 条，过滤后为 0 条。

## JVM / Robolectric

`module/app/src/test/java/dev/xalor/kdkit/AntiDetectPackageFilterTest.kt`（7 条）：

- `VersionedPackage` 指向模块 ⇒ `denyPackage` 设 `NameNotFoundException`；
- 指向普通包 ⇒ 不拦；
- `filterResolveInfos` 剔除模块项、保留普通项，无命中时返回原列表实例；
- 框架管理器包（`org.lsposed.*`）同样剔除；
- `String` 首参保持原语义；
- 真实 `PackageManager.queryIntentActivities` 的返回列表也能被正确过滤。

回退验证：把 `packageNameOf` 的 `VersionedPackage` 分支与 `filterResolveInfos` 临时改成
直接返回后，4 条用例变红（`queryIntentActivities drops…`、`framework managers…`、
`VersionedPackage for the module throws…`、`queryIntentActivities filters the real…`），
恢复后 7/7 绿。
