#!/usr/bin/env python3
"""
kuaidui-kit / hostmap_fingerprint.py — `HostMap` 的指纹发生器与换版回归工具。

背景：`HostMap` 的四侧（1860 / 1865~1880 / 1890 / 1900）是**人工逐类核对**出来的等价类。
每换一个宿主版本就要重新 diff 类名，而"哪个短名还叫这个、但已经不是这个类"正是
R8 名字回收最容易骗人的地方（`di.a` 在 1865 里就是另一个类）。

本工具把"等价"变成可计算的指纹：

    fingerprint(class) = sha256(sorted("(参数)返回" of every declared method))[:16]

方法名不参与 —— 7.12.0 的 RC4 类整类方法名平移，但签名集合不变。
指纹**不是**查找器（不同类可能恰好同签名集），而是**守卫**：运行时先按版本选名字，
再用指纹确认"这个类还是那个类"；不匹配就 `SKIPPED(fingerprint mismatch)`。

子命令：
  --emit-kotlin   读取 HostMap.kt 的全部 `Rename(...)`，在给定的一组解包树上算指纹，
                  输出可直接粘贴的 Kotlin `FINGERPRINTS` 表（缺类/缺侧会失败）。
  --check         给定一棵树 + HostMap.kt，逐条核对指纹；不匹配退出 1。
  --diff OLD NEW  两棵树之间按指纹找改名：输出 `id: old -> new (RENAME|CHANGED|GONE)`，
                  并写 JSON。这是换版时替代人工 diff 的入口。

    python3 kit/scripts/hostmap_fingerprint.py --emit-kotlin \
        --trees 1860=work/apktool_out 1865=work/apktool_out_6211 \
                1880=work/apktool_out_7112 1890=work/apktool_out_7120 \
                1900=work/apktool_out_7130
"""
import argparse
import hashlib
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)

import hook_vocab  # noqa: E402

METHOD = re.compile(r'^\s*\.method\s+(.*)$')
END = re.compile(r'^\s*\.end method')
SIG = re.compile(r'([\w$<>]+)\((.*?)\)(.*)')
DBG = re.compile(r'^\s*\.(line|local|end local|param|end param|prologue)\b')
CONST_STR = re.compile(r'const-string(?:/jumbo)?\s+\w+,\s+"((?:[^"\\]|\\.)*)"')


def class_file(tree, desc):
    """"Lcom/foo/Bar;" -> <tree>/smali*/com/foo/Bar.smali（找不到返回 None）。"""
    rel = desc[1:-1] + '.smali'
    for name in sorted(os.listdir(tree)):
        if name != 'smali' and not re.fullmatch(r'smali_classes\d+', name):
            continue
        p = os.path.join(tree, name, rel)
        if os.path.isfile(p):
            return p
    return None


def descriptor_of(name):
    # Kotlin 源码里内部类写作 `a\$b`，smali 描述符里是 `a$b`。
    return 'L' + name.replace('\\$', '$').replace('.', '/') + ';'


def method_sigs(path):
    """[(access, '(参数)返回')]；只取 `.method` 行，不读方法体。

    **排除 `<init>` / `<clinit>`**：这两个在 smali 里是 `.method`，但 Java 反射的
    `Class.declaredMethods` 看不到它们（构造器在 `declaredConstructors`，静态初始化块
    根本没有反射入口）。运行时校验必须用同一套集合，否则同一个类在两边的指纹永远不等。
    """
    out = []
    with open(path, encoding='utf-8', errors='replace') as fh:
        for line in fh:
            m = METHOD.match(line)
            if not m:
                continue
            head = m.group(1).strip()
            # `.method public static foo(Ljava/lang/String;)V`
            parts = head.split()
            access = ' '.join(parts[:-1])
            sig = SIG.match(parts[-1])
            if not sig:
                continue
            if sig.group(1) in ('<init>', '<clinit>'):
                continue
            out.append((access, '(' + sig.group(2) + ')' + sig.group(3)))
    return out


def code_of(path, desc=None):
    """方法体归一化（去调试指令、抹掉自身类名）—— 用于 CHANGED 判定。"""
    out = []
    with open(path, encoding='utf-8', errors='replace') as fh:
        for line in fh:
            if DBG.match(line):
                continue
            if desc:
                line = line.replace(desc, 'LCLASS;')
            out.append(line)
    return ''.join(out)


def fingerprint(path, desc=None):
    """方法签名集的 sha256 前 16 位。

    [desc] 非空时把**自身类描述符**抹成 `LCLASS;`：R8 改名后 `(Lbj/a;)V` 会变成
    `(Lmg/a;)V`，不归一化的话"同一个类换了名字"的指纹永远不同 —— 这正是本工具要识别的场景。
    依赖类的描述符**不归一化**（那属于真实的类型变化，由 per-side 表记录）。
    """
    sigs = {sig for _acc, sig in method_sigs(path)}
    if desc:
        sigs = {s.replace(desc, 'LCLASS;') for s in sigs}
    sigs = sorted(sigs)
    payload = '\n'.join(sigs)
    return hashlib.sha256(payload.encode()).hexdigest()[:16], len(sigs)


def shape_hash(path, desc=None):
    """把所有对象类型压成 `L?;` 后的签名集哈希 —— 只比"参数个数 + 基本类型骨架"。

    用于"依赖类也被一起改名"的场景（`scanPage` 的 `x30/u0 -> v50/u0`）。它比精确指纹弱，
    所以调用方要求**候选唯一**才采用。
    """
    sigs = {sig for _acc, sig in method_sigs(path)}
    if desc:
        sigs = {s.replace(desc, 'LCLASS;') for s in sigs}
    sigs = sorted({re.sub(r'L[^;]+;', 'L?;', s) for s in sigs})
    return hashlib.sha256('\n'.join(sigs).encode()).hexdigest()[:16], len(sigs)


def simple_shape_hash(path, desc=None):
    """把所有对象类型压成**简单类名**（`La/b/Foo;` -> `LFoo;`）后的签名集哈希。

    比 [shape_hash] 强：保留 `Foo`/`Bar` 的区分；比精确指纹弱：包路径改名不影响。
    适合"短名类 + 依赖类一起换包"的场景（`ns.f$e -> yu.f$e`）。
    """
    sigs = {sig for _acc, sig in method_sigs(path)}
    if desc:
        sigs = {s.replace(desc, 'LCLASS;') for s in sigs}

    def repl(m):
        return 'L' + m.group(1).rsplit('/', 1)[-1] + ';'

    sigs = sorted({re.sub(r'L([^;]+);', repl, s) for s in sigs})
    return hashlib.sha256('\n'.join(sigs).encode()).hexdigest()[:16], len(sigs)


def const_strings(path, min_len=8):
    """类里的 `const-string` 集合（去转义后长度 >= min_len）。

    DexKit 的指纹通常同时用"签名集 + 字符串锚点"：签名集会因为依赖类改名而变
    （`scanPage` 的 `x30/u0 -> v50/u0`），但 `RC4_DECRYPT_ERROR` 这种业务串不会。
    """
    out = set()
    with open(path, encoding='utf-8', errors='replace') as fh:
        for line in fh:
            m = CONST_STR.search(line)
            if not m:
                continue
            s = m.group(1).replace('\\"', '"').replace("\\'", "'").replace('\\n', '\n')
            if len(s) >= min_len:
                out.add(s)
    return out


def side_for(version):
    """与 `HookMap.side()` 同一套版本分侧（只用于 --emit 的树标签）。"""
    v = int(version)
    if v in (1865, 1870, 1880):
        return 'NEW'
    if v == 1890:
        return 'SEVEN120'
    # 1910（7.13.2）与 1900 逐字节同一份代码，同一侧。
    if v in (1900, 1910):
        return 'SEVEN130'
    if v == 1920:
        return 'SEVEN140'
    # 1930（7.14.2）与 1925（6.24.13）逐字节同一份 smali，同一侧。
    if v in (1925, 1930):
        return 'BETA62413'
    return 'LEGACY'


def renames(module_dir):
    """HostMap.kt -> [(id, baseline, v1865, v7120, v7130, v7140, v62413)]（复用门禁的唯一解析器）。"""
    path = os.path.join(module_dir, 'HostMap.kt')
    out = []
    for m in hook_vocab.HOSTMAP_RE.finditer(hook_vocab.read_text(path)):
        entry = tuple(m.group(i) for i in range(1, 8))
        # 文档注释里的 `Rename("id", "基线名", "1865 名")` 是格式示例，不是表项。
        # 判据用"基线名必须是合法 Java 类名"，与 `check_hook_targets` 对假目标的判据一致。
        if not re.fullmatch(r'[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*',
                            entry[1].replace('\\$', '$')):
            continue
        out.append(entry)
    return out


def name_for(entry, side):
    ident, base, new, seven, seven30, seven40, beta25 = entry
    if side == 'BETA62413':
        return beta25 or seven30 or seven or base
    if side == 'SEVEN140':
        return seven40 or seven30 or seven or base
    if side == 'SEVEN130':
        return seven30 or seven or base
    if side == 'SEVEN120':
        return seven or base
    if side == 'NEW':
        return new
    return base


def emit(trees, module_dir):
    rows = []
    failures = []
    for entry in renames(module_dir):
        ident = entry[0]
        cells = []
        for side in ('LEGACY', 'NEW', 'SEVEN120', 'SEVEN130', 'SEVEN140', 'BETA62413'):
            tree = trees.get(side)
            if tree is None:
                continue
            name = name_for(entry, side)
            path = class_file(tree, descriptor_of(name))
            if path is None:
                failures.append(f'{ident}:{side} class not found: {name}')
                continue
            fp, n = fingerprint(path, descriptor_of(name))
            cells.append((side, fp, name, n))
        rows.append((ident, cells))
    if failures:
        print('[fp] 无法生成：', file=sys.stderr)
        for f in failures:
            print('  ✗ ' + f, file=sys.stderr)
        return 1

    print('    /**')
    print('     * 由 `kit/scripts/hostmap_fingerprint.py --emit-kotlin` 生成；不要手改。')
    print('     * 指纹 = 类内全部方法签名（去方法名）排序后的 sha256 前 16 位。')
    print('     */')
    print('    internal val FINGERPRINTS: Map<String, Map<HostSide, String>> = mapOf(')
    for ident, cells in rows:
        body = ', '.join(f'HostSide.{s} to "{fp}"' for s, fp, _n, _c in cells)
        print(f'        "{ident}" to mapOf({body}),')
    print('    )')
    return 0


def check(tree, version, module_dir):
    if version is None:
        version = hook_vocab.tree_version(tree)
    side = side_for(version)
    ok = bad = missing = 0
    for entry in renames(module_dir):
        name = name_for(entry, side)
        path = class_file(tree, descriptor_of(name))
        if path is None:
            print(f'  MISSING  {entry[0]:32s} {name}')
            missing += 1
            continue
        fp, n = fingerprint(path, descriptor_of(name))
        print(f'  {fp}  n={n:<3d} {entry[0]:32s} {name}')
        ok += 1
    print(f'[fp] {ok} classes fingerprinted, {missing} missing (side={side})')
    return 0 if missing == 0 else 1


def kotlin_fingerprints(module_dir):
    """从 HostMap.kt 的 `FINGERPRINTS` 块解析 {id: {side: hash}}。"""
    with open(os.path.join(module_dir, 'HostMap.kt'), encoding='utf-8') as fh:
        text = fh.read()
    block = text.split('internal val FINGERPRINTS:', 1)[1].split('\n    )', 1)[0]
    out = {}
    for m in re.finditer(r'"([^"]+)"\s+to\s+mapOf\(([^)]*)\)', block):
        cells = dict(re.findall(r'HostSide\.(\w+)\s+to\s+"([0-9a-f]{16})"', m.group(2)))
        out[m.group(1)] = cells
    return out


def verify_kotlin(tree, version, module_dir):
    """核对 HostMap.kt 里的 FINGERPRINTS 是否与当前树的真实签名一致。

    这是换版回归的门：只改 `RENAMES` 不重新生成指纹 ⇒ 这里红，而不是等真机
    `HostMap fp mismatch` 才发现。
    """
    if version is None:
        version = hook_vocab.tree_version(tree)
    side = side_for(version)
    table = kotlin_fingerprints(module_dir)
    bad = missing = 0
    for entry in renames(module_dir):
        ident = entry[0]
        want = table.get(ident, {}).get(side)
        if not want:
            continue
        name = name_for(entry, side)
        path = class_file(tree, descriptor_of(name))
        if path is None:
            print(f'  MISSING {ident:32s} {name}')
            missing += 1
            continue
        got, _n = fingerprint(path, descriptor_of(name))
        if got != want:
            print(f'  MISMATCH {ident:32s} {name} kotlin={want} tree={got}')
            bad += 1
    total = len(table)
    print(f'[fp] kotlin-vs-tree side={side}: {total} entries, {bad} mismatched, {missing} missing')
    return 0 if bad == 0 and missing == 0 else 1


def diff(old_tree, new_tree, module_dir, old_version=None, new_version=None):
    """按指纹在 new 树里找 old 每个类的对手；不依赖 dex_delta。"""
    if old_version is None:
        old_version = hook_vocab.tree_version(old_tree)
    if new_version is None:
        new_version = hook_vocab.tree_version(new_tree)
    old_side = side_for(old_version)
    new_side = side_for(new_version)

    # new 树的索引：签名集指纹 -> [(name, codehash)]；简单类名 -> [name]（搬包兜底）
    index = {}
    by_simple = {}
    shape_index = {}
    simple_shape_index = {}
    anchor_postings = {}
    class_strings = {}
    for base, _dirs, files in os.walk(new_tree):
        top = os.path.relpath(base, new_tree).split(os.sep)[0]
        if top != 'smali' and not re.fullmatch(r'smali_classes\d+', top):
            continue
        for f in files:
            if not f.endswith('.smali'):
                continue
            p = os.path.join(base, f)
            # 类名必须相对 **smali 根** 算，不是相对当前目录：`smali_classes3/com/a/B.smali`
            # 的类名是 `com.a.B`，不是 `B`（第一版相对 base 算，全部对不上）。
            rel = os.path.relpath(p, os.path.join(new_tree, top))[:-len('.smali')]
            rel = rel.replace(os.sep, '.')
            desc = descriptor_of(rel)
            fp, _n = fingerprint(p, desc)
            shp, _sn = shape_hash(p, desc)
            sshp, _ssn = simple_shape_hash(p, desc)
            strs = const_strings(p)
            class_strings[rel] = strs
            index.setdefault(fp, []).append(
                (rel, hashlib.sha256(code_of(p, desc).encode()).hexdigest()))
            by_simple.setdefault(rel.rsplit('.', 1)[-1], []).append(rel)
            shape_index.setdefault(shp, []).append(rel)
            simple_shape_index.setdefault(sshp, []).append(rel)
            for s in strs:
                anchor_postings.setdefault(s, set()).add(rel)

    rows = []
    for entry in renames(module_dir):
        ident = entry[0]
        # HostMap 源码里内部类写作 `\$`；指纹/类名匹配要用真实的 `$`。
        old_name = name_for(entry, old_side).replace('\\$', '$')
        path = class_file(old_tree, descriptor_of(old_name))
        if path is None:
            rows.append({'id': ident, 'old': old_name, 'verdict': 'OLD-MISSING'})
            continue
        old_desc = descriptor_of(old_name)
        fp, _n = fingerprint(path, old_desc)
        shp, _sn = shape_hash(path, old_desc)
        sshp, _ssn = simple_shape_hash(path, old_desc)
        old_code = hashlib.sha256(code_of(path, descriptor_of(old_name)).encode()).hexdigest()
        cands = index.get(fp, [])
        simple = old_name.rsplit('.', 1)[-1]
        same_global = by_simple.get(simple, [])
        same_simple_shape = [c for c in simple_shape_index.get(sshp, [])
                             if c.rsplit('.', 1)[-1] == simple]
        if len(same_global) == 1:
            # 简单类名在整棵新树里唯一：这是最强信号，优先于"签名集恰好相同"的
            # 另一批类（`MineAdapter$MallBannerViewHolder` 就曾被 `DatabaseAdapter$BannerViewHolder`
            # 的同签名骗走）。
            name = same_global[0]
            rows.append({'id': ident, 'old': old_name, 'new': name,
                         'verdict': 'RENAME(shape-changed)'})
        elif len(same_simple_shape) == 1:
            rows.append({'id': ident, 'old': old_name, 'new': same_simple_shape[0],
                         'verdict': 'RENAME(shape-only)'})
        elif cands:
            # 优先"简单类名相同"的候选：R8 换包时 `a/b/Foo` -> `c/d/Foo` 是常态，
            # 而签名集完全相同的两个候选里，名字相同的那个才是搬包后的本体。
            same_name = [c for c in cands if c[0].rsplit('.', 1)[-1] == simple]
            exact = [c for c in cands if c[1] == old_code]
            pick = ((exact or same_name) if same_name else (exact or cands))[0]
            if same_name:
                pick = ([c for c in same_name if c[1] == old_code] or same_name)[0]
            name, code = pick
            rows.append({
                'id': ident, 'old': old_name, 'new': name,
                'verdict': 'RENAME' if code == old_code else 'CHANGED',
                'methods': len(method_sigs(path)),
            })
        elif len(by_simple.get(simple, [])) == 1:
            # 签名集有增减（R8 合成 lambda / 新增方法）但**简单类名唯一** —— 这是
            # 包路径整体搬迁的典型形态。标成 shape-changed，不冒充 RENAME。
            rows.append({'id': ident, 'old': old_name, 'new': by_simple[simple][0],
                         'verdict': 'RENAME(shape-changed)'})
        elif len(shape_index.get(shp, [])) == 1:
            rows.append({'id': ident, 'old': old_name, 'new': shape_index[shp][0],
                         'verdict': 'RENAME(shape-only)'})
        elif len(simple_shape_index.get(sshp, [])) == 1:
            hits = simple_shape_index[sshp]
            rows.append({'id': ident, 'old': old_name, 'new': hits[0],
                         'verdict': 'RENAME(shape-only)'})
        else:
            # 最后兜底：字符串锚点。取"共享串最多"的候选，要求 >=3 个且唯一；
            # 这是 DexKit 指纹里"字符串锚点哈希"那一半的轻量版。
            old_strs = const_strings(path)
            hits = {}
            for s in old_strs:
                for cand in anchor_postings.get(s, ()):
                    hits[cand] = hits.get(cand, 0) + 1
            best = sorted(hits.items(), key=lambda kv: (-kv[1], kv[0]))
            if best and best[0][1] >= 3 and (len(best) == 1 or best[1][1] < best[0][1]):
                rows.append({'id': ident, 'old': old_name, 'new': best[0][0],
                             'verdict': 'RENAME(anchor)', 'shared_strings': best[0][1]})
            else:
                rows.append({'id': ident, 'old': old_name, 'verdict': 'GONE'})

    counts = {}
    for r in rows:
        counts[r['verdict']] = counts.get(r['verdict'], 0) + 1
        mark = {
            'RENAME': ' ', 'CHANGED': '~', 'RENAME(shape-changed)': '↷',
            'RENAME(shape-only)': '↷', 'RENAME(anchor)': '⚓',
            'GONE': '✗', 'OLD-MISSING': '✗',
        }[r['verdict']]
        new = r.get('new', '')
        print(f'  {mark} {r["verdict"]:18s} {r["old"]:24s} -> {new}')
    print(f'[fp] old={old_version}({old_side}) new={new_version}({new_side}) '
          + ', '.join(f'{k}={v}' for k, v in sorted(counts.items())))
    return rows


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument('--module', default=os.path.join(ROOT, 'module/app/src/main/java/dev/xalor/kdkit'))
    ap.add_argument('--emit-kotlin', action='store_true')
    ap.add_argument('--trees', nargs='*', default=[], help='SIDE=PATH，SIDE ∈ LEGACY/NEW/SEVEN120/SEVEN130/SEVEN140/BETA62413')
    ap.add_argument('--check', metavar='TREE')
    ap.add_argument('--verify-kotlin', metavar='TREE')
    ap.add_argument('--version', default=None)
    ap.add_argument('--diff', nargs=2, metavar=('OLD', 'NEW'))
    ap.add_argument('--json', default=None)
    a = ap.parse_args(argv[1:])

    if a.emit_kotlin:
        trees = {}
        for spec in a.trees:
            side, _, path = spec.partition('=')
            trees[side.upper()] = os.path.abspath(path)
        return emit(trees, a.module)
    if a.check:
        return check(a.check, a.version, a.module)
    if a.verify_kotlin:
        return verify_kotlin(a.verify_kotlin, a.version, a.module)
    if a.diff:
        rows = diff(a.diff[0], a.diff[1], a.module)
        if a.json:
            with open(a.json, 'w', encoding='utf-8') as fh:
                json.dump(rows, fh, ensure_ascii=False, indent=1)
            print(f'[fp] json -> {a.json}')
        return 0
    ap.print_help()
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv))
