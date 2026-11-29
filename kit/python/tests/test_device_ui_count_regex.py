#!/usr/bin/env python3
"""`verify_on_device.sh` ⑤ 的计数正则必须命中设置页的**真实**副标题。

2026-11-29 实测：设置页副标题是

    subtitle = "已启用 $enabled / ${all.size} · 快对 ${HostVersion.BASELINE_VERSION_NAME}"

而门禁脚本里的正则是 `已启用 N / M 项功能`（更早的文案）⇒ **永远不命中** ⇒
⑬ 连续多轮打印 "SKIP 无障碍树里读不到功能计数（界面可能未加载完）"。
那行看起来像"设备没准备好"，实际是**门禁失明**：它已经很久没验过功能数了。

这个测试不跑设备，只做两件静态的事：

1. 从 `SettingsScreen.kt` 取出副标题模板，把 Kotlin 插值换成样例数字；
2. 从 `verify_on_device.sh` 取出 COUNT 正则，断言它命中那个样例。

再加一条反向断言：脚本里必须存在"有『已启用』词根却没有数字 ⇒ 判红"的分支，
否则下一次文案漂移又会退化成静默 SKIP。
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))

SETTINGS = os.path.join(ROOT, 'module', 'app', 'src', 'main', 'java', 'dev',
                        'xalor', 'kdkit', 'ui', 'SettingsScreen.kt')
DEVICE_SH = os.path.join(ROOT, 'module', 'scripts', 'verify_on_device.sh')

#: 模板里的 Kotlin 插值 → 无障碍树里会出现的字面量。
#:
#: **必须按长度倒序替换**：`$enabledCount` 以 `$enabled` 开头，正序替换会把它切成
#: `20Count`（2026-11-29 实测，测试因此红在 `已启用 20Count / 42`）。
SAMPLES = {
    '${HostVersion.BASELINE_VERSION_NAME}': '7.11.2',
    '$enabledCount': '20',
    '${all.size}': '43',
    '$moduleVersion': '1.5.1',
}


def read(path):
    with open(path, encoding='utf-8') as f:
        return f.read()


def subtitle_template():
    src = read(SETTINGS)
    m = re.search(r'subtitle\s*=\s*"(已启用[^"]*)"', src)
    if not m:
        raise AssertionError('SettingsScreen.kt 里找不到 `subtitle = "已启用 …"`')
    return m.group(1)


def rendered_subtitle():
    text = subtitle_template()
    for k, v in sorted(SAMPLES.items(), key=lambda kv: -len(kv[0])):
        text = text.replace(k, v)
    return text


def count_regex():
    src = read(DEVICE_SH)
    m = re.search(r'COUNT="\$\(echo "\$UI" \| grep -oE \'([^\']+)\'', src)
    if not m:
        raise AssertionError('verify_on_device.sh 里找不到 ⑤ 的 COUNT 正则')
    return m.group(1)


class CountRegexMatchesRealSubtitle(unittest.TestCase):
    def test_rendered_subtitle_is_matched(self):
        sample = rendered_subtitle()
        pat = count_regex()
        m = re.search(pat, sample)
        self.assertIsNotNone(
            m, f'⑤ 的正则 {pat!r} 不命中真实副标题 {sample!r} '
               '—— 改文案时忘了改 verify_on_device.sh')
        # 必须真的取出两个数，而不只是"匹配到一段文字"。
        self.assertRegex(m.group(0), r'已启用 \d+ / \d+')

    def test_old_wording_is_gone(self):
        """旧文案 `… 项功能` 已经不在了 —— 正则不该再依赖它。"""
        self.assertNotIn('项功能', rendered_subtitle())

    def test_drift_fails_instead_of_skipping(self):
        """有词根、没数字时必须判红，不许落回 SKIP。"""
        src = read(DEVICE_SH)
        m = re.search(r"elif echo \"\$UI\" \| grep -q '已启用'; then\n(.*?)\nelse",
                      src, re.S)
        self.assertIsNotNone(m, '⑤ 缺少"有词根没数字 ⇒ 判红"的分支')
        self.assertIn('bad ', m.group(1))


if __name__ == '__main__':
    unittest.main()
