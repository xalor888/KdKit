"""`hook_matrix.py` 的合并语义 + `module_report.py` 的台账解析。

两个都守"报告不撒谎"：
  * 合并表把 `DEAD` 与"运行期 ok"放在同一行才有意义；分开看两边都是绿的。
  * `HookCore audit` 的格式这一轮从两态变三态（加 `/ N skipped`），
    旧解析器在新格式上**静默返回空**，报告会写"本版未输出"而不报错。
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..', '..'))
sys.path.insert(0, os.path.join(ROOT, 'kit', 'scripts'))

import hook_matrix  # noqa: E402
import module_report  # noqa: E402


class MatrixMergesBothSides(unittest.TestCase):

    def test_dead_plus_runtime_ok_is_flagged(self):
        static = {'alpha': {'targets': 2, 'dead': ['a.A.m'], 'weak': {}}}
        runtime = {'alpha': (2, 0, 0)}
        row = hook_matrix.build_table(static, runtime)[0]
        self.assertTrue(row['dead_ok'])
        self.assertIn('DEAD+OK', hook_matrix.render([row]))

    def test_dead_but_runtime_failed_is_not_flagged(self):
        static = {'alpha': {'targets': 2, 'dead': ['a.A.m'], 'weak': {}}}
        runtime = {'alpha': (0, 1, 0)}
        row = hook_matrix.build_table(static, runtime)[0]
        self.assertFalse(row['dead_ok'])
        self.assertEqual('failed', row['runtime'])

    def test_static_only_row_has_no_runtime(self):
        static = {'beta': {'targets': 1, 'dead': [], 'weak': {'TYPE-ONLY': 1}}}
        row = hook_matrix.build_table(static, {})[0]
        self.assertEqual('-', row['runtime'])
        self.assertEqual((0, 0, 0), (row['ok'], row['failed'], row['skipped']))

    def test_runtime_parses_last_line_only(self):
        text = (
            'HookCore runtime: old=1/0/0\n'
            'HookCore runtime: anti_detect=33/0/0,exit_guard=0/1/2\n'
        )
        self.assertEqual(
            {'anti_detect': (33, 0, 0), 'exit_guard': (0, 1, 2)},
            hook_matrix.runtime_of(text),
        )

    def test_runtime_parses_capture_prefix(self):
        text = '=== runtime: anti_detect=4/0/0\n'
        self.assertEqual({'anti_detect': (4, 0, 0)}, hook_matrix.runtime_of(text))


class AuditLineIsParsed(unittest.TestCase):

    def _parse(self, line):
        return module_report.AUDIT_RE.findall(line)

    def test_three_state_line(self):
        got = self._parse('HookCore audit: ready 48/50 features, hooks 181 ok / 0 failed / 3 skipped')
        self.assertEqual(1, len(got))
        ready, total, ok, failed, skipped, _bad, _sk, _ff = got[0]
        self.assertEqual(('48', '50', '181', '0', '3'), (ready, total, ok, failed, skipped))

    def test_old_two_state_line_still_parses(self):
        got = self._parse('HookCore audit: ready 48/50 features, hooks 181 ok / 0 failed')
        self.assertEqual(1, len(got))
        self.assertEqual('', got[0][4])

    def test_named_failures_and_feature_failures(self):
        got = self._parse(
            'HookCore audit: ready 47/50 features, hooks 180 ok / 1 failed / 2 skipped'
            ' -> failed: a.B.m -> skipped: x.C, y.D -> features failed: exit_guard',
        )[0]
        self.assertEqual('a.B.m', got[5])
        self.assertEqual('x.C, y.D', got[6])
        self.assertEqual('exit_guard', got[7])


class FeatureOwnership(unittest.TestCase):

    def test_hook_line_maps_to_the_enclosing_object(self):
        ranges = hook_matrix.feature_ranges()
        self.assertEqual('anti_detect', hook_matrix.feature_of('features/host/AntiDetect.kt:234', ranges))
        self.assertEqual('rm_splash', hook_matrix.feature_of('features/ads/AdFeatures.kt:26', ranges))

    def test_unknown_path_is_none(self):
        self.assertIsNone(hook_matrix.feature_of('features/nope.kt:1', hook_matrix.feature_ranges()))


if __name__ == '__main__':
    unittest.main()
