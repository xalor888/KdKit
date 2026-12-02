import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';

import { runCli } from './watch-kuaidui-upstream.mjs';

const BASELINE = { version: '7.11.2', versionCode: 1880 };
const FIXED_NOW = new Date('2026-12-02T01:02:03.000Z');
const UPSTREAM_URL = 'https://upstream.invalid/appdetail/com.kuaiduizuoye.scan';

function capture() {
  let value = '';
  return {
    write(chunk) {
      value += String(chunk);
      return true;
    },
    toString() {
      return value;
    },
  };
}

async function temporaryDirectory(t) {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'kdkit-upstream-watch-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  return directory;
}

function response(body, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    async text() {
      return body;
    },
  };
}

function page(version, versionCode) {
  return `<html><body>快对 versionName=${version} versionCode=${versionCode}</body></html>`;
}

async function execute(t, { body, fetchImpl, extraArgs = [], extractor, temp, now = FIXED_NOW }) {
  const directory = temp ?? (await temporaryDirectory(t));
  const stdout = capture();
  const stderr = capture();
  const statusPath = path.join(directory, 'upstream-status.json');

  const exitCode = await runCli(
    ['--url', UPSTREAM_URL, '--status', statusPath, ...extraArgs],
    {
      fetchImpl: fetchImpl ?? (async () => response(body)),
      extractor,
      stdout,
      stderr,
      baseline: BASELINE,
      now: () => now,
    },
  );

  return {
    exitCode,
    stdout: stdout.toString(),
    stderr: stderr.toString(),
    statusPath,
  };
}

test('new version writes status and prints NEW_VERSION', async (t) => {
  const result = await execute(t, { body: page('7.12.0', 1890) });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^NEW_VERSION 7\.12\.0$/m);
  assert.match(result.stdout, /^UPSTREAM_VERSION_CODE 1890$/m);
  assert.match(result.stdout, /^STATUS_WRITTEN /m);

  const status = JSON.parse(await readFile(result.statusPath, 'utf8'));
  assert.deepEqual(status, {
    version: '7.12.0',
    versionCode: 1890,
    firstSeenAt: FIXED_NOW.toISOString(),
    lastSeenAt: FIXED_NOW.toISOString(),
    source: UPSTREAM_URL,
  });
});

test('same version is UP_TO_DATE and writes no status', async (t) => {
  const result = await execute(t, { body: page('7.11.2', 1880) });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^UP_TO_DATE 7\.11\.2$/m);
  await assert.rejects(readFile(result.statusPath, 'utf8'), (error) => error.code === 'ENOENT');
});

test('version regression is not treated as new', async (t) => {
  const result = await execute(t, { body: page('7.10.2', 1860) });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^UP_TO_DATE 7\.11\.2$/m);
  assert.match(result.stdout, /^UPSTREAM_VERSION 7\.10\.2 \(1860\)$/m);
  assert.doesNotMatch(result.stdout, /^NEW_VERSION /m);
  await assert.rejects(readFile(result.statusPath, 'utf8'), (error) => error.code === 'ENOENT');
});

test('changed page structure is unconfirmed, non-fatal, and manual', async (t) => {
  const result = await execute(t, { body: '<html><body>the page no longer has a version token</body></html>' });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^UNCONFIRMED versionName not found in page/m);
  assert.match(result.stdout, /^ACTION manual check required/m);
  assert.doesNotMatch(result.stdout, /^NEW_VERSION /m);
  await assert.rejects(readFile(result.statusPath, 'utf8'), (error) => error.code === 'ENOENT');
});

test('network failure is unconfirmed with a readable reason and exit 0', async (t) => {
  const failingFetch = async () => {
    const cause = Object.assign(new Error('getaddrinfo ENOTFOUND upstream.invalid'), {
      code: 'ENOTFOUND',
    });
    throw new TypeError('fetch failed', { cause });
  };
  const result = await execute(t, { fetchImpl: failingFetch });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^UNCONFIRMED network error: fetch failed/m);
  assert.match(result.stdout, /ENOTFOUND/);
  assert.match(result.stdout, /^ACTION manual check required/m);
  assert.equal(result.stderr, '');
});

test('dry run reports a new version without writing status', async (t) => {
  const result = await execute(t, {
    body: page('7.12.1', 1891),
    extraArgs: ['--dry-run'],
  });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^NEW_VERSION 7\.12\.1$/m);
  assert.match(result.stdout, /^DRY_RUN status file not written$/m);
  await assert.rejects(readFile(result.statusPath, 'utf8'), (error) => error.code === 'ENOENT');
});

test('extractor is replaceable', async (t) => {
  let called = false;
  const extractor = (body) => {
    called = true;
    assert.match(body, /data-app-version="7\.13\.0"/);
    return { version: '7.13.0', versionCode: 1900 };
  };
  const result = await execute(t, {
    body: '<div data-app-version="7.13.0" data-app-code="1900"></div>',
    extractor,
  });

  assert.equal(called, true);
  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^NEW_VERSION 7\.13\.0$/m);
});

test('HTTP error is unconfirmed and exit 0', async (t) => {
  const result = await execute(t, {
    fetchImpl: async () => response('blocked', 403),
  });

  assert.equal(result.exitCode, 0);
  assert.match(result.stdout, /^UNCONFIRMED HTTP 403 from upstream$/m);
  assert.match(result.stdout, /^ACTION manual check required/m);
});

test('repeated new version keeps firstSeenAt and refreshes lastSeenAt', async (t) => {
  const temp = await temporaryDirectory(t);
  await execute(t, { temp, body: page('7.12.0', 1890) });

  const later = new Date('2026-12-03T04:05:06.000Z');
  const second = await execute(t, { temp, body: page('7.12.0', 1890), now: later });
  assert.equal(second.exitCode, 0);

  const status = JSON.parse(await readFile(second.statusPath, 'utf8'));
  assert.equal(status.firstSeenAt, FIXED_NOW.toISOString());
  assert.equal(status.lastSeenAt, later.toISOString());
});
