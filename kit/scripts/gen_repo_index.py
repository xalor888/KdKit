#!/usr/bin/env python3
"""生成 LSPosed 模块仓库索引 `docs/modules.json`。

LSPosed 的"模块仓库"就是一个静态 JSON：
  repo.json    —— 仓库自述（name / homepage / index）
  modules.json —— 模块数组，每项带 releaseUrl / versionCode / md5 / size

为什么用脚本而不是手写：**md5 与 size 必须和发布出去的 APK 完全一致**，
手抄一次错一次；脚本直接从 CI 刚构建出的 APK 算，然后写回 docs/。

用法：python3 kit/scripts/gen_repo_index.py <apk> <versionName> <versionCode>
          [--tag <tag>] [--release-base <url>]

release tag 默认是 LSPosed 官方要求的 `VersionCode-VersionName`（如 `14-1.5.1`），
不是旧版的 `v1.5.1`。仓库里现存的历史 release 用 `v*`，但官方仓库的机器人只认
`<versionCode>-<versionName>`，索引里的 releaseUrl 必须跟着改，否则点下载 404。

`--release-base` 换掉 releaseUrl 的仓库前缀。默认指向个人仓库；发到官方仓库时传
`https://github.com/Xposed-Modules-Repo/<pkg>/releases/download`，索引与资产才对得上。
"""
import hashlib
import json
import os
import pathlib
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'python'))
from device import PKG as HOST_PKG                       # noqa: E402

PKG = "io.github.xalor888.kdkit"
NAME = "KdKit"
AUTHOR = "xalor"
HOME = "https://github.com/xalor888/KdKit"
# 作用域是**宿主**包名，不是模块包名 —— 走 `device.py` 的唯一来源，
# 否则改目标 App 时这里会静默留着旧包名，索引装上去等于没生效。
SCOPE = [HOST_PKG]
DESC = "快对去广告 / 界面 / 稳定性增强：去掉开屏、横幅、页签、弹窗、信息流与会员推销"

_GRADLE = pathlib.Path(__file__).resolve().parents[2] / "module" / "app" / "build.gradle.kts"


def _sdk(key: str) -> int:
    """从 `module/app/build.gradle.kts` 读 minSdk / targetSdk。

    之前这里写死 `TARGET_API = 37`，而清单是 `targetSdk = 36` —— 索引里报的
    目标 SDK 与 APK 实际值不一致，管理器按索引展示、按 APK 运行，排障时两边对不上。
    读唯一来源，少一处手抄。
    """
    import re
    m = re.search(rf"^\s*{key}\s*=\s*(\d+)\s*$", _GRADLE.read_text(encoding="utf-8"), re.M)
    if not m:
        raise SystemExit(f"[gen_repo_index] 读不到 {key}：{_GRADLE}")
    return int(m.group(1))


MIN_API = _sdk("minSdk")
TARGET_API = _sdk("targetSdk")


def main() -> int:
    import argparse
    ap = argparse.ArgumentParser(add_help=False)
    ap.add_argument('apk')
    ap.add_argument('version_name')
    ap.add_argument('version_code', type=int)
    ap.add_argument('--tag', default=None)
    ap.add_argument('--release-base', default=None)
    try:
        a = ap.parse_args(sys.argv[1:])
    except SystemExit:
        print(__doc__)
        return 2
    apk = pathlib.Path(a.apk)
    version_name = a.version_name
    version_code = a.version_code
    tag = a.tag or f"{version_code}-{version_name}"
    release_base = (a.release_base or f"{HOME}/releases/download").rstrip('/')
    data = apk.read_bytes()

    entry = {
        "id": PKG,
        "name": NAME,
        "author": AUTHOR,
        "description": DESC,
        "homepage": HOME,
        "version": version_name,
        "versionCode": version_code,
        "minApi": MIN_API,
        "targetApi": TARGET_API,
        "scope": SCOPE,
        "md5": hashlib.md5(data).hexdigest(),
        "size": len(data),
        "releaseUrl": f"{release_base}/{tag}/KdKit-{version_name}.apk",
    }

    out = pathlib.Path("docs/modules.json")
    existing = []
    if out.is_file():
        try:
            existing = json.loads(out.read_text(encoding="utf-8"))
        except Exception:
            existing = []
    # 同一个模块只留一条：改包名后旧 id（`dev.xalor.kdkit`）的 releaseUrl 必然 404，
    # 留在索引里等于给用户一个点了就报错的条目。按 homepage+name 认「同一个模块」。
    merged = [
        m for m in existing
        if m.get("id") != PKG
        and not (m.get("homepage") == HOME and m.get("name") == NAME)
    ] + [entry]
    out.write_text(json.dumps(merged, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out}: {version_name} ({version_code}) md5={entry['md5']} size={entry['size']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
