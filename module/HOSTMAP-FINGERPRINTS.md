# HostMap 指纹匹配与编译期哈希

## 为什么

`HostMap.kt` 的四套映射（1860 / 1865~1880 / 1890 / 1900）是**人工逐类核对**出来的。
每换一个宿主版本都要重新 diff 类名；而 R8 会回收短名 —— `di.a` 在 1865 里仍然存在，
但已经是另一个类。靠"名字能加载"判断等价，会把钩子装到错的类上，且所有门禁都是绿的。

## 指纹定义

```
fingerprint(class) = sha256(sorted(每个普通方法的 "(参数)返回" ))[:16]
```

- 方法名不参与：7.12.0 的 RC4 类整类方法名平移；
- 自身类描述符抹成 `LCLASS;`：类改名不影响；
- 依赖类的描述符**保留**：依赖改名属于真实变化，由每一侧的独立指纹记录；
- 排除 `<init>` / `<clinit>`：运行时反射的 `declaredMethods` 看不到它们，两边必须同一集合。

## 四个工具

| 工具 | 作用 |
|---|---|
| `kit/scripts/hostmap_fingerprint.py --emit-kotlin --trees ...` | 从四棵 smali 树生成 `HostMap.FINGERPRINTS`（唯一来源，禁止手填） |
| `--verify-kotlin <tree>` | 核对 Kotlin 表中的指纹与指定树逐条一致；verify.sh 门 ④c |
| `--check <tree>` | 打印某棵树每条映射的指纹（人工排查） |
| `--diff OLD NEW` | 换版时按指纹找改名：`RENAME` / `CHANGED` / `RENAME(shape-changed)` / `RENAME(shape-only)` / `RENAME(anchor)` / `GONE`，替代人工 diff |

`--diff` 的匹配优先级：精确指纹 → 全树唯一简单类名 → 唯一"简单类名形状"指纹 →
唯一形状指纹 → 字符串锚点（>=3 个共享串且唯一）。实测 7.11.2 → 7.13.0：
37/37 与手工维护的 1900 侧完全一致（`evidence/hostmap-fingerprint-2026-12-14/`）。

## 运行时

1. `HostMap.side()` 仍先按 `HostVersion` 选侧（版本号是主判据）；
2. `Xp.clazz/clazzOrNull/hook/hookCtor` 在候选类加载后调用 `HostMap.verifyFingerprint`；
3. 不匹配 ⇒ 记 `SKIPPED(fingerprint mismatch)`，**不装**（宁可不工作，也不装到错的类上）；
4. 启动日志：`HostMap fp side=... ok=N mismatch=0 missing=0`。

## 编译期哈希缓存

`module/app/build.gradle.kts` 的 `generateHostMapHashes` 任务读取 `HostMap.kt`，
把源码 SHA-256 生成为 `GeneratedHostMapHashes.TABLE_SHA256` 编译进 APK。
`HostMap.describe()` 的输出带 `table=<hash 前 12 位>`：换映射表（哪怕只改一个指纹）
这行必然变化，日志/报告可按它判断"这轮结论对应哪张表"。

运行期每个类的指纹只算一次（`fpCache`），37 个目标一次 audit 即可完成。
