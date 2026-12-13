#!/usr/bin/env python3
"""
kuaidui-kit / hook_matrix.py — 把静态钩子门禁与运行期三态合并成一张
`feature x static x runtime` 表。

为什么需要这张表：`check_hook_targets.py` 能证明"类/方法存在、有人调用"，
`HookAudit` 能证明"这台设备上真的装上了几条"。两者各自绿并不等于功能有效：

  * 静态 `DEAD` + 运行期 `ok` —— 钩子装上了，但 APK 里没有任何字节调用那个方法。
    这是最危险的一格：所有门禁都是绿的，功能永远不触发。本脚本把它标成 `DEAD+OK` 并判红。
  * 静态 `OK` + 运行期 `failed` —— 方法在，但这台设备上签名/类加载对不上。
  * 静态 `OK` + 运行期 `skipped` —— 连尝试都没有（`clazzOrNull` 返回 null）。

输入：
  --targets  `check_hook_targets.py --json` 的输出（必需）
  --runtime  含 `HookCore runtime: id=ok/failed/skipped,...` 的日志/抓取文本（可选）
             不传时只输出静态半张表，并把 runtime 列写成 `-`。

    python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7130 --json work/.hook_targets.json
    adb ... logcat -d -s KdKit:I > work/runtime.log
    python3 kit/scripts/hook_matrix.py --targets work/.hook_targets.json --runtime work/runtime.log

退出码：0 = 没有 `DEAD+OK`；1 = 至少一格（可用 `--no-fail` 只报告）。
"""
import argparse
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
MODULE = os.path.join(ROOT, 'module', 'app', 'src', 'main', 'java', 'dev', 'xalor', 'kdkit')

OBJECT_RE = re.compile(r'^object\s+(\w+)\s*:\s*(?:SwitchFeature|BaseFeature)\s*\(', re.M)
ID_RE = re.compile(r'^\s*id\s*=\s*"([^"]+)"', re.M)
# 两个来源：logcat 里是 `HookCore runtime: …`；抓取文件里是 `=== runtime: …`
# （`HookCore` 被 `Capture.mark` 的 `=== ` 前缀替换掉了）。两种都是同一行内容。
RUNTIME_RE = re.compile(r'(?:HookCore runtime:|=== runtime:)\s*(.+?)\s*$', re.M)
RUNTIME_ITEM_RE = re.compile(r'([\w.-]+)=(\d+)/(\d+)/(\d+)')


def feature_ranges(module_dir=MODULE):
    """{(relpath, start_line, end_line): feature_id}。

    一个文件里可能声明多个功能（`AdFeatures.kt` 有 7 个），所以按**顶层 object 块**
    切行区间，而不是"文件 -> 一个 id"。行号与 `check_hook_targets` 的 `where` 同一套
    （1 基、指向调用点所在行）。
    """
    out = []
    for base, _dirs, files in os.walk(os.path.join(module_dir, 'features')):
        for f in files:
            if not f.endswith('.kt'):
                continue
            path = os.path.join(base, f)
            rel = os.path.relpath(path, module_dir)
            with open(path, encoding='utf-8', errors='replace') as fh:
                text = fh.read()
            starts = [(m.start(), m.group(1)) for m in OBJECT_RE.finditer(text)]
            for i, (pos, _name) in enumerate(starts):
                end = starts[i + 1][0] if i + 1 < len(starts) else len(text)
                m = ID_RE.search(text, pos, min(end, pos + 1200))
                if not m:
                    continue
                start_line = text.count('\n', 0, pos) + 1
                end_line = text.count('\n', 0, end) + 1
                out.append((rel, start_line, end_line, m.group(1)))
    return out


def feature_of(where, ranges):
    """`features/host/AntiDetect.kt:234` -> `anti_detect`。"""
    if not where or ':' not in where:
        return None
    path, _, line = where.rpartition(':')
    try:
        n = int(line)
    except ValueError:
        return None
    for rel, lo, hi, fid in ranges:
        if rel == path and lo <= n <= hi:
            return fid
    return None


def static_by_feature(rows, ranges):
    """feature -> {'targets': N, 'dead': [目标], 'weak': {verdict: N}}。"""
    out = {}
    for r in rows:
        fid = feature_of(r.get('where'), ranges)
        if fid is None:
            continue
        s = out.setdefault(fid, {'targets': 0, 'dead': [], 'weak': {}})
        s['targets'] += 1
        usage = r.get('usage') or {}
        verdict = usage.get('verdict')
        if r.get('status') == 'DEAD-TARGET' or verdict == 'DEAD':
            s['dead'].append(f"{r.get('class')}.{r.get('method')}")
        elif verdict and verdict != 'USED':
            s['weak'][verdict] = s['weak'].get(verdict, 0) + 1
    return out


def runtime_of(text):
    """最后一条 `HookCore runtime:` 行 -> {feature: (ok, failed, skipped)}。"""
    last = None
    for m in RUNTIME_RE.finditer(text):
        last = m.group(1)
    if not last:
        return {}
    return {
        fid: (int(ok), int(failed), int(skipped))
        for fid, ok, failed, skipped in RUNTIME_ITEM_RE.findall(last)
    }


def build_table(static, runtime):
    rows = []
    for fid in sorted(set(static) | set(runtime)):
        s = static.get(fid, {'targets': 0, 'dead': [], 'weak': {}})
        rt = runtime.get(fid)
        ok, failed, skipped = rt or (0, 0, 0)
        if rt is None:
            rstate = '-'
        elif ok == 0 and failed == 0 and skipped == 0:
            rstate = 'none'
        elif failed == 0 and skipped == 0:
            rstate = 'ok'
        elif ok > 0:
            rstate = 'partial'
        elif failed > 0:
            rstate = 'failed'
        else:
            rstate = 'skipped'
        dead_ok = bool(s['dead']) and rstate == 'ok'
        weak = ','.join(f'{k}:{v}' for k, v in sorted(s['weak'].items()))
        rows.append({
            'feature': fid,
            'static_targets': s['targets'],
            'static_dead': len(s['dead']),
            'static_weak': weak,
            'runtime': rstate,
            'ok': ok, 'failed': failed, 'skipped': skipped,
            'dead_ok': dead_ok,
            'dead': s['dead'],
        })
    return rows


def render(rows, markdown=False):
    out = []
    if markdown:
        out.append('| feature | static targets | static dead | static weak | runtime | ok/failed/skipped | flag |')
        out.append('|---|---|---|---|---|---|---|')
        for r in rows:
            flag = '**DEAD+OK**' if r['dead_ok'] else ''
            out.append(
                f"| `{r['feature']}` | {r['static_targets']} | {r['static_dead']} | "
                f"{r['static_weak'] or '-'} | {r['runtime']} | "
                f"{r['ok']}/{r['failed']}/{r['skipped']} | {flag} |"
            )
        return '\n'.join(out) + '\n'

    out.append(f"{'FEATURE':32s} {'STATIC':>7s} {'DEAD':>5s} {'RUNTIME':9s} "
               f"{'OK':>3s} {'FAIL':>4s} {'SKIP':>4s}  FLAG")
    for r in rows:
        flag = 'DEAD+OK  <-- 钩子装上了但没人调用' if r['dead_ok'] else ''
        out.append(
            f"{r['feature'][:32]:32s} {r['static_targets']:7d} {r['static_dead']:5d} "
            f"{r['runtime']:9s} {r['ok']:3d} {r['failed']:4d} {r['skipped']:4d}  {flag}"
        )
    return '\n'.join(out) + '\n'


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument('--targets', required=True, help='check_hook_targets.py --json 输出')
    ap.add_argument('--runtime', default=None, help='含 HookCore runtime: 的日志')
    ap.add_argument('--module', default=MODULE)
    ap.add_argument('--markdown', action='store_true')
    ap.add_argument('--no-fail', action='store_true', help='只报告，DEAD+OK 不判红')
    a = ap.parse_args(argv[1:])

    with open(a.targets, encoding='utf-8') as fh:
        data = json.load(fh)
    rows = data.get('rows') or []
    static = static_by_feature(rows, feature_ranges(a.module))
    runtime = {}
    if a.runtime:
        with open(a.runtime, encoding='utf-8', errors='replace') as fh:
            runtime = runtime_of(fh.read())
    table = build_table(static, runtime)

    sys.stdout.write(render(table, markdown=a.markdown))
    bad = [r for r in table if r['dead_ok']]
    if bad:
        print(f'[matrix] DEAD+OK: ' + ', '.join(r["feature"] for r in bad), file=sys.stderr)
        return 0 if a.no_fail else 1
    if runtime:
        print(f'[matrix] {len(table)} features, DEAD+OK 0', file=sys.stderr)
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
