#!/usr/bin/env python3
"""
kuaidui-kit / check_version_delta_documented.py — 版本差异必须**被写进文档**，否则不算适配完成。

为什么需要
────────────
`work/dex_delta_*.json` 只说"哪些类在这两版之间增删了"，它不会告诉你**它们是谁**。
7.9.0→7.10.0 的实测：116 个"新增"里 91 个只是换 dex 分包（`classes3/4/6 → classes7`），
真新增只有 15 个（`work/reverse710/NEW-CLASSES.md`）。**不做这一步的后果是**：
下一次适配的人会照着 diff 的数字去找 116 个新类，找完发现 91 个是幻觉。

判据（硬、可测、不需要人读）
  * 对 `rename_match.json` 里每一条 `NEW` / `GONE`，取它的**路径形式**（`pkg/Class`）
    与**点分全名**（`pkg.Class`）；
  * 这两个形式至少有一个出现在 `module/MIGRATION-*.md` 或 `work/reverse*/**/*.md` 里；
  * 少一条 ⇒ 红，并点名缺哪几条。

覆盖边界：只查"真增删"（`NEW`/`GONE`）。`RENAME` 有 81 条，逐条写进文档没有价值 ——
它们由 `class_rename_match.py` 的 JSON 覆盖，文档只需说明"其余是改名"。

**整表重排的例外（`vdoc-bulk`）**
────────────────────────────────
7.10.2→7.11.0 的 R8 是**整表洗牌**：4295 NEW / 3216 GONE，其中绝大多数是同一个类
换了短名，`rename_match` 只在"方法数+形状"都对不上时才判 NEW/GONE。
要求逐条写进文档，等于要求抄 7500 行噪音 —— 而抄下来的清单没人会读，
真正的那几条反而被埋掉。

所以文档里可以写一行**机器可核对的声明**：

    <!-- vdoc-bulk: work/reverse7110/rename_match.json NEW=4295 GONE=3216
         reason=整表 R8 洗牌，逐条无意义；产品相关变化见 §4 -->

* 路径必须与 JSON 相对 `ROOT` 的路径**完全一致**；
* `NEW` / `GONE` 必须与 JSON 实际计数**完全一致**（多一条少一条都红）——
  这条声明不是"免检通行证"，而是"我核对过总数，并为此负责"；
* `reason` 不能为空。

声明只对**它点名的那个文件**生效；没有声明的文件仍然逐条查。

    python3 kit/scripts/check_version_delta_documented.py
    python3 kit/scripts/check_version_delta_documented.py --json work/reverse710/rename_match.json
"""
import argparse
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

DOC_PATTERNS = (
    os.path.join(ROOT, 'module', 'MIGRATION-*.md'),
    os.path.join(ROOT, 'work', 'reverse*', '**', '*.md'),
)

#: `<!-- vdoc-bulk: <json 相对路径> NEW=<n> GONE=<n> reason=<非空> -->`
#: 允许跨行（文档里为了可读性会折行），所以 `[^>]*` 而不是 `[^\n]*`。
BULK_RE = re.compile(
    r'<!--\s*vdoc-bulk:\s*(?P<path>[^\s]+)\s+NEW=(?P<new>\d+)\s+GONE=(?P<gone>\d+)'
    r'\s+reason=(?P<reason>[^>]*?)\s*-->',
    re.S)


def load_docs():
    text = []
    for pat in DOC_PATTERNS:
        for f in glob.glob(pat, recursive=True):
            with open(f, encoding='utf-8', errors='replace') as fh:
                text.append(fh.read())
    return '\n'.join(text)


def bulk_declarations(docs):
    """解析整表声明 → `{json 相对路径: (NEW 数, GONE 数, reason)}`。"""
    out = {}
    for m in BULK_RE.finditer(docs):
        out[m.group('path').strip()] = (int(m.group('new')), int(m.group('gone')),
                                        m.group('reason').strip())
    return out


def counts_of(rows):
    """JSON 里 NEW / GONE 的**实际**条数（按 verdict，不看顺序）。"""
    new = sum(1 for r in rows if r['verdict'] == 'NEW')
    gone = sum(1 for r in rows if r['verdict'] == 'GONE')
    return new, gone


def forms(relpath_or_desc, desc=None):
    """返回该类的两种可搜形式：`pkg/Class`（路径）与 `pkg.Class`（点分）。"""
    d = desc or relpath_or_desc
    if not d.startswith('L'):
        # 从 smali 路径推描述符：smali_classesN/com/foo/Bar.smali -> Lcom/foo/Bar;
        d = 'L' + relpath_or_desc.split('/', 1)[1][:-len('.smali')] + ';'
    inner = d[1:-1]
    return [inner, inner.replace('/', '.')]


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument('--json', nargs='*', default=None,
                    help='rename_match.json 路径（默认自动找 work/reverse*/*.json）')
    ap.add_argument('--quiet', action='store_true')
    a = ap.parse_args(argv[1:])

    files = a.json or sorted(glob.glob(os.path.join(ROOT, 'work', 'reverse*', 'rename_match*.json'),
                                       recursive=True))
    if not files:
        print('[vdoc] 没有 rename_match.json ⇒ 无法验证（不算通过，也不算失败）')
        return 2

    docs = load_docs()
    if not docs.strip():
        print('[vdoc] 没有任何 MIGRATION-*.md / work/reverse*/**/*.md 可查')
        return 1

    declared = bulk_declarations(docs)
    missing = []
    stale = []
    checked = 0
    skipped_files = []
    for f in files:
        with open(f, encoding='utf-8') as fh:   # ㉧：循环里不许裸 open
            rows = json.load(fh)
        rel = os.path.relpath(f, ROOT)
        if rel in declared:
            want_new, want_gone, reason = declared[rel]
            got_new, got_gone = counts_of(rows)
            if not reason:
                stale.append((rel, want_new, want_gone, got_new, got_gone, 'reason 为空'))
                continue
            if (want_new, want_gone) != (got_new, got_gone):
                stale.append((rel, want_new, want_gone, got_new, got_gone, '数字不符'))
                continue
            skipped_files.append((rel, got_new, got_gone, reason))
            checked += got_new + got_gone
            continue
        for r in rows:
            if r['verdict'] not in ('NEW', 'GONE'):
                continue
            checked += 1
            side = r.get('new') or r.get('old')
            desc = r.get('new_desc') or r.get('old_desc')
            cand = forms(side, desc)
            if not any(c in docs for c in cand):
                missing.append((r['verdict'], side))

    print(f'[vdoc] 检查 {checked} 条真增删（NEW/GONE），文档来源 '
          f'{len([p for pat in DOC_PATTERNS for p in glob.glob(pat, recursive=True)])} 份')
    for rel, n_new, n_gone, reason in skipped_files:
        print(f'[vdoc] 整表声明已核对：{rel} NEW={n_new} GONE={n_gone} —— {reason}')
    # 声明指向不存在的 JSON ⇒ 它永远匹配不到任何文件，等于一张**永久空白通行证**。
    # 删掉 JSON 或改名后必须同步删声明，否则门禁看着"核对过"，实际什么也没核对。
    # 只在**全量扫描**时查孤儿：`--json` 是刻意缩小范围（例如只复核一份），
    # 这时其它声明当然不在 `files` 里，不该因此判红。
    orphans = [] if a.json else sorted(
        set(declared) - {os.path.relpath(f, ROOT) for f in files})
    if orphans:
        print(f'[vdoc] **{len(orphans)} 条整表声明指向不存在的 JSON**：')
        for rel in orphans:
            print(f'   ✗ {rel}')
        print('[vdoc] 修法：删掉这条声明，或把路径改成实际存在的 rename_match.json。')
        return 1
    if stale:
        print(f'[vdoc] **{len(stale)} 条整表声明与 JSON 对不上**：')
        for rel, wn, wg, gn, gg, why in stale:
            print(f'   ✗ {rel}（{why}）：文档写 NEW={wn} GONE={wg}，JSON 实际 NEW={gn} GONE={gg}')
        print('[vdoc] 修法：声明里的数字必须来自本次 JSON 的实际计数。'
              '抄错一个数字，这份声明就变成了"看起来核对过"的假证据。')
        return 1
    if missing:
        print(f'[vdoc] **{len(missing)} 条没被写进文档**：')
        for v, side in missing[:20]:
            print(f'   ✗ {v:5s} {side}')
        print('[vdoc] 修法：把这几条写进 module/MIGRATION-<版本>.md 或 work/reverse<版本>/*.md')
        print('[vdoc]   理由：下一次适配的人会照着 delta 的数字去找它们；没写清楚就等于让他们找幻觉')
        return 1
    if not a.quiet:
        print('[vdoc] 真增删全部有出处 ✓')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
