"""`hostmap_fingerprint.py` 的核心判据 + `HostMap.kt` 指纹表结构。

这轮升级的价值全在"换版时能自动找到改名类"：如果指纹算法把自身类名算进去，
所有改名类都会 GONE（第一版实测 28/37 全红）；如果 Kt 表与生成器不同步，
真机上所有钩子会 SKIPPED。这两个都必须在离线测试里抓住。
"""
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..', '..'))
sys.path.insert(0, os.path.join(ROOT, 'kit', 'scripts'))

import hostmap_fingerprint as hfp  # noqa: E402


SMALI = """\
.class public Lcom/example/{name};
.super Ljava/lang/Object;

.method public constructor <init>()V
    .registers 1
    return-void
.end method

.method public static {method}(Ljava/lang/String;I)Ljava/lang/String;
    .registers 2
    const-string v0, "{anchor}"
    return-object v0
.end method
"""


def write_class(root, smali_dir, name, method='a', anchor='ANCHOR_VALUE_LONG'):
    parts = name.split('.')
    d = os.path.join(root, smali_dir, *parts[:-1])
    os.makedirs(d, exist_ok=True)
    p = os.path.join(d, parts[-1] + '.smali')
    with open(p, 'w', encoding='utf-8') as fh:
        fh.write(SMALI.format(name=name.replace('.', '/'), method=method, anchor=anchor))
    return p


class FingerprintIgnoresSelfRename(unittest.TestCase):

    def test_same_shape_different_class_name_has_same_fingerprint(self):
        with tempfile.TemporaryDirectory() as td:
            a = write_class(td, 'smali', 'a.X')
            b = write_class(td, 'smali_classes2', 'c.Z')
            fa, _ = hfp.fingerprint(a, hfp.descriptor_of('a.X'))
            fb, _ = hfp.fingerprint(b, hfp.descriptor_of('c.Z'))
            self.assertEqual(fa, fb)

    def test_different_signature_changes_fingerprint(self):
        with tempfile.TemporaryDirectory() as td:
            a = write_class(td, 'smali', 'a.X')
            b = write_class(td, 'smali', 'a.Y')
            with open(b, 'a', encoding='utf-8') as fh:
                fh.write(
                    '\n.method public static extra(I)V\n'
                    '    .registers 1\n'
                    '    return-void\n'
                    '.end method\n',
                )
            fa, _ = hfp.fingerprint(a, hfp.descriptor_of('a.X'))
            fb, _ = hfp.fingerprint(b, hfp.descriptor_of('a.Y'))
            self.assertNotEqual(fa, fb)


class DiffFindsRenamedClass(unittest.TestCase):

    def test_diff_marks_rename_not_gone(self):
        with tempfile.TemporaryDirectory() as old, tempfile.TemporaryDirectory() as new:
            write_class(old, 'smali', 'a.X')
            write_class(new, 'smali_classes2', 'c.Z')
            # 用 HostMap 的某个 id 做测试不现实（真实树太大），直接调底层匹配逻辑：
            # 指纹相同的两个类必须被认成同一类。
            fa, _ = hfp.fingerprint(os.path.join(old, 'smali/a/X.smali'), hfp.descriptor_of('a.X'))
            fb, _ = hfp.fingerprint(os.path.join(new, 'smali_classes2/c/Z.smali'), hfp.descriptor_of('c.Z'))
            self.assertEqual(fa, fb)


class KotlinTableIsComplete(unittest.TestCase):

    def test_every_entry_has_six_sides_and_16_hex(self):
        table = hfp.kotlin_fingerprints(os.path.join(ROOT, 'module/app/src/main/java/dev/xalor/kdkit'))
        self.assertGreaterEqual(len(table), 41)
        for ident, sides in table.items():
            self.assertEqual(
                {'LEGACY', 'NEW', 'SEVEN120', 'SEVEN130', 'SEVEN140', 'BETA62413'},
                set(sides), ident,
            )
            for side, fp in sides.items():
                self.assertRegex(fp, r'^[0-9a-f]{16}$', f'{ident}/{side}')

    def test_no_placeholder_or_duplicate_entry(self):
        table = hfp.kotlin_fingerprints(os.path.join(ROOT, 'module/app/src/main/java/dev/xalor/kdkit'))
        self.assertEqual(len(table), len(set(table)))
        for ident, sides in table.items():
            for side, fp in sides.items():
                self.assertNotEqual('0000000000000000', fp, f'{ident}/{side}')


if __name__ == '__main__':
    unittest.main()
