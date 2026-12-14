# HostMap 指纹匹配升级（2026-12-14）

设备 `68d27120`（M332BF / Android 17 / SDK 37），快对 `7.13.0 / 1900`。

## 结论

`HostMap` 仍是"人工验证过的等价类表"，但每条现在带**与名字无关的指纹**：

```
fingerprint = sha256(sorted(普通方法 "(参数)返回"))[:16]   // 自身类描述符抹成 LCLASS;
```

四棵 smali 树（7.10.2/1860、7.11.2/1880、7.12.0/1890、7.13.0/1900）生成 37 条 × 4 侧，
Kotlin 表与树逐条一致；运行期 `HostMap fp side=SEVEN130 ok=37 mismatch=0 missing=0`。

## 换版回归（`--diff 1880 1900`）

`diff-1880-1900.txt` 是完整输出：**37/37 与手工维护的 1900 侧完全一致**，
包括：

| 类型 | 数量 | 例子 |
|---|---|---|
| RENAME（精确指纹） | 1 | `dh.a -> wj.a` |
| RENAME(anchor)（字符串锚点） | 1 | `tm.g -> uo.f`（RC4 整类方法平移，签名集变，`RC4_DECRYPT_ERROR` 等 11 个串全同） |
| RENAME(shape-changed) | 18 | `bj.a -> mg.a`、`MineAdapter$MallBannerViewHolder -> MineAdapter$MallBannerViewHolder` |
| RENAME(shape-only) | 12 | `sm.z2 -> to.p2`、`mv.l -> wx.l`（依赖类也一起改名） |
| CHANGED | 5 | `bi.a -> zf.c`、`rg.f -> mf.f`（同签名集、代码变） |

没有一格 `GONE`。对比第一版（自身类名未归一化）的 `GONE=28`：那正是"改名类永远匹配不上"
的失败形态。

## 编译期哈希

`module/app/build.gradle.kts` 的 `generateHostMapHashes` 任务把 `HostMap.kt` 的
SHA-256 生成为 `GeneratedHostMapHashes.TABLE_SHA256` 编译进 APK；`HostMap.describe()`
带 `table=<前缀>`，换表必变。运行期指纹按类缓存（`fpCache`），37 条 audit 一次算完。

## 文件

- `device-fp.txt`：真机启动 `HostMap fp side=SEVEN130 ok=37 mismatch=0 missing=0`
- `verify-1900.txt`：`--verify-kotlin` 对 7.13.0 树的逐条结果
- `diff-1880-1900.txt` / `.json`：换版回归的完整映射
