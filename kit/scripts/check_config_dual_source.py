#!/usr/bin/env python3
"""
kuaidui-kit / check_config_dual_source.py — 模块的两份配置**必须是同一集合**。

为什么需要（2026-11-09 实测）
────────────────────────────
配置有两份，读的人不一样：

| 路径 | 谁读 | 用途 |
|---|---|---|
| `/data/data/io.github.xalor888.kdkit/shared_prefs/kdkit.xml` | **模块自己的设置页**（`KdConfig.isOn`） | 决定界面显示 |
| `/data/adb/lspd/config/modules_config.db` 的 `configs` 表 | **宿主进程**（`getRemotePreferences()` → 框架 Binder） | 决定功能是否生效 |

只写后者时，设置页显示"**0 项布尔** / 已启用 13/38"，而宿主侧 `HookCore gates` 是
**effective-on 18** —— 两个人对同一台设备的描述差 5 个功能，而且**没有门禁能发现**。
（`set_config.sh` 的回读校验只验"我推的条目在发布目录里"，它不看设置页那一份。）

1.5.0 起配置通道从 XSharedPreferences 发布文件迁到 libxposed 远程 prefs，
发布目录 `/data/misc/*/prefs/…` **不再存在**；旧路径保留为回退，老设备仍可比。
远程 prefs 的 `data` 列是 Java `ObjectOutputStream` 序列化 blob（`ACED0005…`），
这里用最小解析取出 `Boolean` / `String`，不引入 JVM 依赖。

判据（可以一眼看懂的等式）
  * 两份配置的 **(kind, name, value) 集合逐条相等**；
  * 无设备 / 无 root ⇒ 退出码 **2**（"测不了"，不算通过也不算失败 —— verify 用 `--accept " 0 2 "`）。

    python3 kit/scripts/check_config_dual_source.py
    python3 kit/scripts/check_config_dual_source.py --adb emulator-5558

覆盖边界：只比**条目集合**，不比文件字节（两边由不同序列化器写出，声明行格式本来就不同）。
"""
import argparse
import struct
import re
import subprocess
import sys

ENTRY = re.compile(r'<(boolean|string)\s+name="([^"]+)"[^>]*>?([^<]*)')
PKG = 'io.github.xalor888.kdkit'


def adb(serial, cmd):
    # 裸 `su` 在部分设备上会停在授权 UI（Vector/Magisk 首次弹窗），60s 后超时；
    # PATH 里的 `su` 也可能指向一个会等待的包装脚本。用绝对路径 + 显式 uid 0。
    #
    # 必须整条命令作为一个 shell 字符串传：`adb shell a b c d` 会把参数用空格拼起来，
    # 设备端再解析一次 ⇒ `sh -c cat /path` 里 `sh -c` 只拿到 `cat`，路径变成 $0，
    # 输出为空但不报错（踩过一次：门禁报"读不到 prefs"，其实是命令没执行）。
    quoted = cmd.replace("'", "'\\''")
    # `su` 的绝对路径**不能写死**：Magisk 在 `/system/bin/su`，旧教程的
    # `/system/xbin/su` 在 2026-12 这台 HyperOS 设备上不存在 ⇒ 门禁把
    # "工具找不到" 报成 "设置页 0 项"（两种红长得一样，修法完全不同）。
    # 逐个探，找到第一个可执行的再用；都没有才退回 `su`（让 shell 报错）。
    for su in ('/system/bin/su', '/system/xbin/su', 'su'):
        r = subprocess.run(['adb'] + (['-s', serial] if serial else []) +
                           ['shell', f"{su} 0 sh -c '{quoted}'"],
                           capture_output=True, text=True, errors='replace', timeout=60)
        if 'inaccessible or not found' not in (r.stderr or ''):
            return r
    return r


def entries(text):
    out = set()
    for m in ENTRY.finditer(text):
        kind, name, rest = m.group(1), m.group(2), m.group(3)
        val = rest.strip()
        if not val:
            v = re.search(r'value="([^"]*)"', m.group(0))
            val = v.group(1) if v else ''
        out.add((kind, name, val))
    return out


def _java_value(buf, i):
    """从 Java 序列化流里读一个值，返回 (kind, value, next_index)。"""
    if buf[i:i + 2] == b'\xac\xed':          # 嵌套的新流头（极少见）
        i += 4
    tc = buf[i]
    i += 1
    if tc == 0x70:                            # TC_NULL
        return None, None, i
    if tc == 0x71:                            # TC_REFERENCE
        return None, None, i + 4
    if tc == 0x73:                            # TC_OBJECT → TC_CLASSDESC
        assert buf[i] == 0x72, f'expected TC_CLASSDESC at {i}'
        i += 1
        n = struct.unpack('>H', buf[i:i + 2])[0]
        i += 2 + n                            # class name
        i += 8                                # serialVersionUID
        flags = buf[i]
        i += 1
        nf = struct.unpack('>H', buf[i:i + 2])[0]
        i += 2
        for _ in range(nf):
            t = buf[i]
            i += 1
            ln = struct.unpack('>H', buf[i:i + 2])[0]
            i += 2 + ln                       # field name
            if t in (b'L', b'['):
                # TC_STRING(0x74) + u2 长度 + 类名（含 ';'）
                i += 3 + struct.unpack('>H', buf[i + 1:i + 3])[0]
        i += 1                                # TC_ENDBLOCKDATA
        if buf[i] == 0x70:                    # TC_NULL：无父类描述符
            i += 1
        # 字段值有两种写法：
        #  * 标准：TC_BLOCKDATA(0x77) + u1 长度 + 数据，数据首字节是字段类型签名（Z / L）；
        #  * LSPosed/Vector 写 Boolean 时省掉块头，直接跟 1 字节原始值（00 / 01）。
        # 两种都要认，否则 `pk_mock=false` 会被静默漏掉（踩过）。
        if buf[i] == 0x77:
            ln = buf[i + 1]
            body, end, raw = buf[i + 2:i + 2 + ln], i + 2 + ln, False
        else:
            body, end, raw = buf[i:], len(buf), True
        if not flags & 0x02:                  # 非 SC_SERIALIZABLE：没有可读字段
            return None, None, end
        if raw:
            if body[:1] in (b'\x00', b'\x01'):
                return 'boolean', 'true' if body[:1] == b'\x01' else 'false', end
            if body[:1] == b'\x74':           # TC_STRING
                s = _java_value(body, 0)
                return 'string', s[1], end
            return None, None, end
        if body[:1] == b'Z':
            return 'boolean', 'true' if body[1:2] not in (b'', b'\x00') else 'false', end
        if body[:1] == b'L':
            s = _java_value(body, 1)
            return 'string', s[1], end
        return None, None, end
    if tc == 0x74:                            # TC_STRING
        n = struct.unpack('>H', buf[i:i + 2])[0]
        return 'string', buf[i + 2:i + 2 + n].decode('utf-8', 'replace'), i + 2 + n
    raise ValueError(f'unexpected TC 0x{tc:02x} at {i - 1}')


def remote_entries(serial):
    """读 libxposed 远程 prefs（LSPosed/Vector 的 modules_config.db）。"""
    sql = (f'select "group",key,hex(data) from configs '
           f'where module_pkg_name="{PKG}"')
    r = adb(serial, f'sqlite3 /data/adb/lspd/config/modules_config.db \'{sql}\'')
    out = set()
    for line in r.stdout.splitlines():
        parts = line.split('|')
        if len(parts) != 3:
            continue
        group, key, hexdata = parts
        if group != 'kdkit':
            continue
        try:
            kind, val, _ = _java_value(bytes.fromhex(hexdata), 0)
        except Exception:
            continue
        if kind:
            out.add((kind, key, val))
    return out


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument('--adb', default=None, help='设备序列号（省略则取第一台）')
    a = ap.parse_args(argv[1:])

    dev = a.adb
    if not dev:
        r = subprocess.run(['adb', 'devices'], capture_output=True, text=True, timeout=20)
        for ln in r.stdout.splitlines()[1:]:
            if '\tdevice' in ln:
                dev = ln.split('\t')[0]
                break
    if not dev:
        print('[dual] 没有设备 ⇒ 测不了（既不算通过也不算失败）')
        return 2

    app = adb(dev, f'cat /data/data/{PKG}/shared_prefs/kdkit.xml 2>/dev/null')
    if not app.stdout.strip():
        print('[dual] 读不到模块 App 的 prefs ⇒ 设置页会显示"0 项"（这正是这道门禁要抓的形态）')
        return 1

    A = remote_entries(dev)
    source = '远程 prefs'
    if not A:
        legacy = adb(dev, 'cat /data/misc/*/prefs/io.github.xalor888.kdkit/kdkit.xml 2>/dev/null')
        if legacy.stdout.strip():
            A, source = entries(legacy.stdout), '发布目录（旧通道）'
    if not A:
        print(f'[dual] 读不到宿主侧配置（{dev}）：远程 prefs 与旧发布目录都为空')
        print('[dual] 常见原因：没有 root / 模块从未在宿主里注入过 / 设置页从未同步')
        return 2

    B = entries(app.stdout)
    print(f'[dual] {source} {len(A)} 条 / App prefs {len(B)} 条')
    only_pub = sorted(A - B)
    only_app = sorted(B - A)
    if only_pub or only_app:
        print('[dual] **两份配置不是同一集合**：')
        for k, n, v in only_pub[:10]:
            print(f'   ✗ 只在宿主侧：{k} {n}={v}')
        for k, n, v in only_app[:10]:
            print(f'   ✗ 只在 App prefs：{k} {n}={v}')
        print('[dual] 修法：`bash kit/scripts/set_config.sh --adb <serial> --profile regular`'
              '（它现在会双写两份）')
        return 1
    print('[dual] 双源一致 ✓（设置页与宿主读的是同一批配置）')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
