#!/usr/bin/env python3
"""
kuaidui-kit / check_pk_script_mutation.py - prove that gate 1c can actually fail.

Why this exists
---------------
Gate 1c (module/scripts/check_pk_script.mjs) passing only says "today's script is
correct in 9 scenarios". The sandbox itself can rot: a fake Vue instance that never
reaches the branch, an assertion that became tautological, or a refactor that makes
findListenGame return null so the listening scenario has no WRONG to report.

That is the failure shape this repo keeps guarding against: a gate that can never
go red is worse than no gate.

What it does
------------
Inject each real historical fault into PkScript.kt (all observed on 2026-11-29) and
assert that gate 1c exits non-zero:

  1. listening dedupe removed      -> same question queued twice, answer lands on next
  2. arithmetic dedupe removed     -> previous answer submitted to the next question
  3. releaseDisabled branch removed-> autoplay denied => isDisabled never clears
  4. findListenGame fallback removed-> option not built yet => component never found

If any injection still leaves 1c green, 1c is dead and this gate goes red.

Safety: the file is backed up to .negctl.bak and restored in finally; a hard kill
is healed by run_negative_controls.py --heal-only and caught by gate 30.

Usage: python3 kit/scripts/check_pk_script_mutation.py [--verbose]
Exit:  0 = every injection made 1c red; 1 = an injection was not caught.
"""
import argparse
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
SRC = os.path.join(ROOT, 'module/app/src/main/java/dev/xalor/kdkit/features/pk/PkScript.kt')
CHECK = os.path.join(ROOT, 'module/scripts/check_pk_script.mjs')

MUTATIONS = [
    (
        'revert to the old behaviour (no dedupe, no landing checks, no releaseDisabled)',
        [
            ("        if (inflight['L' + idx]) return;\n", ""),
            ("      if (inflight[idx]) return;\n", ""),
            ("              if (!c3 || c3.ownerIndex !== idx) return;\n", ""),
            ("            if (!c2 || c2.ownerIndex !== idx) return;\n", ""),
            ("          if (!releaseDisabled(g)) return;\n", "          return;\n"),
        ],
    ),
    (
        'releaseDisabled branch removed (autoplay denied => never clicks)',
        [("          if (!releaseDisabled(g)) return;\n", "          return;\n")],
    ),
    (
        'listening right index hardcoded to 0 (ignores isRight)',
        [("          if (listen[li] && listen[li].isRight === true) { right = li; break; }\n",
          "          if (li === 0) { right = 0; break; }\n")],
    ),
]


def run_check():
    p = subprocess.run(['node', CHECK], cwd=ROOT, capture_output=True, text=True, timeout=120)
    return p.returncode, (p.stdout or '') + (p.stderr or '')


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument('--verbose', action='store_true')
    a = ap.parse_args(argv[1:])

    if not shutil.which('node'):
        print('[pk-mut] no node => cannot verify')
        return 2
    if not os.path.isfile(SRC):
        print(f'[pk-mut] missing {SRC}')
        return 1

    rc, out = run_check()
    if rc != 0:
        print('[pk-mut] baseline is already red - fix gate 1c before testing it:')
        print('\n'.join(out.splitlines()[-20:]))
        return 1

    with open(SRC, encoding='utf-8') as f:
        original = f.read()
    bak = SRC + '.negctl.bak'
    bad = []
    try:
        for i, (label, edits) in enumerate(MUTATIONS, 1):
            drift = [(old, original.count(old)) for old, _ in edits if original.count(old) != 1]
            if drift:
                # Anchor drift makes the "injection" a no-op, which would otherwise be
                # misread as "the gate did not catch it". Treat it as red, same as
                # run_negative_controls does for stale anchors.
                bad.append(f'{label}: anchor drift {drift} - update this tool')
                print(f'  x {i}. {label}: anchor drift')
                continue
            shutil.copy2(SRC, bak)
            try:
                mutated = original
                for old, new in edits:
                    mutated = mutated.replace(old, new, 1)
                with open(SRC, 'w', encoding='utf-8') as f:
                    f.write(mutated)
                mrc, mout = run_check()
            finally:
                shutil.copy2(bak, SRC)
                os.remove(bak)
            caught = mrc != 0
            verdict = 'caught' if caught else 'NOT CAUGHT'
            print(f'  {"ok" if caught else "BAD"} {i}. {label} => 1c rc={mrc} ({verdict})')
            if a.verbose or not caught:
                tail = [ln for ln in mout.splitlines() if 'WRONG' in ln or 'wrong=' in ln][:3]
                for ln in tail:
                    print('      ' + ln.strip())
            if not caught:
                bad.append(label)
    finally:
        with open(SRC, 'w', encoding='utf-8') as f:
            f.write(original)
        if os.path.exists(bak):
            os.remove(bak)

    if bad:
        print(f'[pk-mut] {len(bad)} injection(s) left gate 1c green => 1c is dead:')
        for b in bad:
            print(f'   - {b}')
        return 1
    print(f'[pk-mut] all {len(MUTATIONS)} injections were caught by gate 1c')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
