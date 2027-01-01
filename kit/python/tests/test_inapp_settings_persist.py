#!/usr/bin/env python3
"""Regression guards for 2.0.4 single/dual-package no-root config persistence.

2026-12-27 实测 2.0.3:
  1. 单包内置设置页只写宿主 shared_prefs/kdkit.xml，冷启动读的是 kdkit_host.xml
     ⇒ 开关重启后丢失（rm_splash=false 重启又变 true，block_ad_sdk=true 重启后又关）。
  2. 双包装了独立 KdKit 后设置页仍走内置对话框：宿主 manifest 的 <queries> 没有
     <package io.github.xalor888.kdkit>，getPackageInfo() 被 Android 11+ 包可见性拒绝；
     但宿主已有 MAIN/LAUNCHER intent 查询，可用 queryIntentActivities 看见。
  3. 配置异步读取在 HookCore 装完钩子之后才落内存，非热开关（hot=false）的启停
     必须等配置到位再补一次 reconcile。
"""
import os
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..', '..'))
SRC = os.path.join(ROOT, 'module', 'app', 'src', 'main', 'java', 'dev', 'xalor', 'kdkit')


def read(rel):
    with open(os.path.join(SRC, rel), encoding='utf-8') as fh:
        return fh.read()


class SinglePackagePersistence(unittest.TestCase):

    def test_inapp_toggle_persists_to_host_prefs(self):
        text = read('features/host/InAppSettings.kt')
        # 2.0.6：内置页不再直接写某一个通道，而是统一走 KdConfigBridge.writeValues；
        # 内置模式由它落到 KdConfigPush.setValuesInHost（写当前宿主实例的 kdkit_host）。
        self.assertIn('KdConfigBridge.writeValues(ctx, mapOf(id to on))', text)
        self.assertIn('setFeature(ctx, f.id, v)', text)
        # 旧实现直接 KdConfig.setApp 写 kdkit 文件，不是冷启动读的 kdkit_host
        self.assertNotIn('                            KdConfig.setApp(ctx, f.id, v)', text)
        bridge = read('config/KdConfigBridge.kt')
        self.assertIn('KdConfigPush.setValuesInHost(ctx, values) == values.size', bridge)

    def test_inapp_recommended_uses_recommended_set_and_persists(self):
        text = read('features/host/InAppSettings.kt')
        self.assertIn('f.id in SettingsCopy.recommendedOn', text)
        self.assertIn('KdConfigBridge.writeValues(ctx, values)', text)

    def test_embedded_mode_forces_inapp_entry_not_standalone(self):
        """2.0.6：LSPatch/Zygisk 无框架通道，设置入口必须先走宿主内设置页，
        不能因独立 KdKit 应用已安装而跳过去（数据独立双开时独立应用对当前实例无效）。"""
        entry = read('features/host/SettingsEntry.kt')
        open_from = entry.split('private fun openFrom', 1)[1].split('// **先查模块包在不在**', 1)[0]
        self.assertIn('KdConfigBridge.isEmbeddedLocal()', open_from)
        self.assertIn('InAppSettings.showFrom(ctx)', open_from)
        mode = read('config/ConfigMode.kt')
        self.assertIn('lower.contains("lspatch")', mode)
        self.assertIn('lower.contains("kdkit zygisk")', mode)
        self.assertIn('ConfigChannel.EMBEDDED_LOCAL', mode)
        bridge = read('config/KdConfigBridge.kt')
        self.assertIn('ConfigMode.channelFor(framework)', bridge)
        self.assertIn('config channel=EMBEDDED_LOCAL', bridge)

    def test_set_values_in_host_writes_host_prefs_and_notifies(self):
        text = read('config/KdConfigPush.kt')
        block = text.split('fun setValuesInHost', 1)[1].split('\n    }.onFailure', 1)[0]
        self.assertIn('getSharedPreferences(HOST_PREFS', block)
        self.assertIn('ed.putBoolean', block)
        self.assertIn('notifyConfigLoaded()', block)
        self.assertIn('var onConfigLoaded', text)


class DualPackageEntryVisibility(unittest.TestCase):

    def test_settings_entry_uses_query_intent_activities(self):
        text = read('features/host/SettingsEntry.kt')
        block = text.split('private fun isModuleInstalled', 1)[1].split('\n    }.getOrDefault(false)', 1)[0]
        self.assertIn('queryIntentActivities', block)
        self.assertIn('Intent.CATEGORY_LAUNCHER', block)
        self.assertIn('setPackage(KdConfig.MODULE_PKG)', block)
        self.assertNotIn('getPackageInfo(KdConfig.MODULE_PKG', block)


class ColdConfigReconcile(unittest.TestCase):
    def test_hookcore_reconciles_non_hot_after_config_loaded(self):
        core = read('HookCore.kt')
        self.assertIn('KdConfigPush.onConfigLoaded =', core)
        self.assertIn('afterConfigLoaded()', core)
        self.assertIn('if (f.hot) continue', core)
        self.assertIn('f.disable()', core)
        base = read('features/BaseFeature.kt')
        self.assertIn('fun disable()', base)
        self.assertIn('Xp.unhookAll(id)', base)


class SettingsEntryJsBridge(unittest.TestCase):
    """2026-12-27 实测：点设置入口后返回，宿主 WebView 停在 kdkit://open-settings 的
    ERR_UNKNOWN_URL_SCHEME 错误页，注入的行也消失。改为 JS 桥直连原生，页面不导航。"""

    def test_settings_script_prefers_js_bridge(self):
        text = read('features/host/SettingsEntry.kt')
        self.assertIn('window.kdkitNative.openSettings()', text)
        self.assertIn('addJavascriptInterface(JsBridge(wv.context), BRIDGE_NAME)', text)
        self.assertIn('@JavascriptInterface', text)
        # 回退分支仍然保留（老页面 / 桥被禁时）
        self.assertIn("location.href = '$SCHEME'", text)

    def test_webinjector_attaches_bridge_even_when_payload_blank(self):
        text = read('features/web/WebInjector.kt')
        self.assertIn('SettingsEntry.attachBridge(wv)', text)
        self.assertIn('if (code.isBlank() && !wantBridge) return', text)


if __name__ == '__main__':
    unittest.main()
