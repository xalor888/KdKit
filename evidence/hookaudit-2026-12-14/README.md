# HookAudit 三态 + 启动汇总 + 静态/运行期合并表（2026-12-14）

设备 `68d27120`（M332BF / Android 17 / SDK 37），快对 `7.13.0 / 1900`。

## 改了什么

| 项 | 之前 | 现在 |
|---|---|---|
| feature 归属 | `Xp` 只记账，不保留 handle；`install()` 抛异常后已装的钩子留在宿主里 | 每个钩子登记 `unhook` 句柄，`BaseFeature.enable()` 失败时按 feature 回滚 |
| 失败分类 | `feature failed: id` 只有一行日志 | `HookAudit.markFeatureFailed(id)`，与"某条钩子失败"分开 |
| 启动汇总 | `ready 48/50 features, hooks 181 ok / 0 failed`（50 是"应该跑"，48 是"装上"的差值看不出来） | `ready N/M` 里 N = **真正装上**；三态 `X ok / Y failed / Z skipped`，并在末尾点名 `features failed:` |
| 静态/运行期交叉 | 两套报告分别看，DEAD 与运行期 ok 永远不会同时出现 | `kit/scripts/hook_matrix.py` 合并成 `feature x static x runtime` 表，`DEAD+OK` 判红 |

## 真机证据

`capture.txt` 是 `files/kdkit_capture.txt` 原样拉取，关键两行：

```
=== HookCore audit: ready 48/48 features, hooks 181 ok / 0 failed / 0 skipped
=== runtime: <shared>=5/0/0,ad_probe=5/0/0,...,anti_detect=33/0/0,...
```

`ready 48/48` 是修好之后的语义：本轮 50 个功能里有 2 个关闭（`bridge_guard` 等默认关），
48 个应跑且全部装上。旧实现传的是 `expected.size` 两次，同样的设备会显示 `ready 48/48`
即使有一个没装上 —— 这轮顺带修正。

`matrix.md` 由 `hook_matrix.py` 生成：45 个 feature、`DEAD+OK 0`。
（`robust_probe` 的 runtime 是 `-`：它默认关闭、本轮没有安装记录。）

## 回滚的验证方式

真机上"某个功能装到一半抛异常"不可构造，所以回滚用两条 JVM 测试钉住：

- `BaseFeatureRollbackTest`：Fragile 功能装 2 条后抛异常 ⇒ 自己的 2 条被撤、别的功能 1 条保留、
  `isInstalled=false`、`featureFailures()=[fragile]`；重试时先撤掉上一轮的遗留。
  回退验证：把 `Xp.unhookAll(id)` 改成 `0` 后该用例变红，恢复后绿。
- `HookHandlesTest`：只撤自己的 owner；单条 `unhook` 抛异常不阻断其余条；重复撤销是 no-op。

## 兼容性

启动汇总从两态变三态后，`kit/scripts/module_report.py` 的旧正则会在新格式上
**静默返回空**（报告写"本版未输出"而不是报错）。已把正则扩展为
`ready N/M ... / Z skipped -> failed: ... -> skipped: ... -> features failed: ...`，
并同时兼容旧的两态格式；`kit/python/tests/test_hook_matrix.py` 覆盖五种行形。
