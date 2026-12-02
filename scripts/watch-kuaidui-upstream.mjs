#!/usr/bin/env node

import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(SCRIPT_DIR, '..');

export const DEFAULT_PATHS = Object.freeze({
  root: REPO_ROOT,
  config: path.join(REPO_ROOT, 'module', 'UPSTREAM.example.json'),
  baseline: path.join(
    REPO_ROOT,
    'module',
    'app',
    'src',
    'main',
    'java',
    'dev',
    'xalor',
    'kdkit',
    'HostVersion.kt',
  ),
  status: path.join(REPO_ROOT, 'module', 'upstream-status.json'),
});

const VERSION_PATTERN = /\bversionName\\?["']?\s*[:=]\s*\\?["']?(\d+(?:\.\d+)+)/i;
const VERSION_CODE_PATTERN = /\bversionCode\\?["']?\s*[:=]\s*\\?["']?(\d+)/i;
const DEFAULT_TIMEOUT_MS = 15_000;

const USAGE = `Usage: node scripts/watch-kuaidui-upstream.mjs [options]

Options:
  --config <path>       Upstream config JSON (default: module/UPSTREAM.example.json)
  --url <url>           Override the configured upstream URL
  --baseline <path>     HostVersion.kt to read (default: module/.../HostVersion.kt)
  --status <path>       Status output (default: module/upstream-status.json)
  --timeout-ms <ms>     Fetch timeout (default: 15000)
  --dry-run             Check and print, but do not write upstream-status.json
  -h, --help            Show this help
`;

/**
 * Default extractor. Deliberately only looks for versionName/versionCode
 * tokens in the page; it does not understand any site-specific page schema.
 */
export function extractVersionWithRegex(body) {
  if (typeof body !== 'string' || body.trim() === '') {
    return { ok: false, reason: 'empty response body' };
  }

  const versionMatch = body.match(VERSION_PATTERN);
  if (!versionMatch) {
    return {
      ok: false,
      reason: 'versionName not found in page (page structure may have changed)',
    };
  }

  const codeMatch = body.match(VERSION_CODE_PATTERN);
  const versionCode = codeMatch ? Number.parseInt(codeMatch[1], 10) : undefined;
  return {
    ok: true,
    version: versionMatch[1],
    ...(Number.isSafeInteger(versionCode) ? { versionCode } : {}),
  };
}

function parseVersionSegments(value) {
  if (typeof value !== 'string') return null;
  const text = value.trim().replace(/^v/i, '');
  if (!/^\d+(?:\.\d+)+$/.test(text)) return null;
  return text.split('.').map((part) => Number.parseInt(part, 10));
}

export function compareVersionStrings(left, right) {
  const a = parseVersionSegments(left);
  const b = parseVersionSegments(right);
  if (!a || !b) return null;

  const length = Math.max(a.length, b.length);
  for (let index = 0; index < length; index += 1) {
    const av = a[index] ?? 0;
    const bv = b[index] ?? 0;
    if (av !== bv) return av > bv ? 1 : -1;
  }
  return 0;
}

function normalizeVersionCode(value) {
  if (value === undefined || value === null || value === '') return undefined;
  const number = typeof value === 'number' ? value : Number.parseInt(String(value), 10);
  return Number.isSafeInteger(number) && number >= 0 ? number : undefined;
}

function normalizeBaseline(value) {
  if (!value || typeof value !== 'object') return null;
  if (!parseVersionSegments(value.version)) return null;

  const versionCode = normalizeVersionCode(value.versionCode);
  if (value.versionCode !== undefined && value.versionCode !== null && versionCode === undefined) {
    return null;
  }

  return {
    version: value.version.trim(),
    ...(versionCode === undefined ? {} : { versionCode }),
  };
}

export async function readHostBaseline(baselinePath = DEFAULT_PATHS.baseline) {
  let source;
  try {
    source = await readFile(baselinePath, 'utf8');
  } catch (error) {
    return { ok: false, reason: `cannot read ${baselinePath}: ${formatError(error)}` };
  }

  const versionMatch = source.match(/BASELINE_VERSION_NAME\s*=\s*"([^"]+)"/);
  const codeMatch = source.match(/BASELINE_VERSION_CODE\s*=\s*(\d+)(?:L)?/);
  if (!versionMatch || !codeMatch) {
    return {
      ok: false,
      reason:
        `${baselinePath} has no BASELINE_VERSION_NAME/BASELINE_VERSION_CODE ` +
        '(baseline format changed?)',
    };
  }

  const baseline = normalizeBaseline({
    version: versionMatch[1],
    versionCode: Number.parseInt(codeMatch[1], 10),
  });
  if (!baseline) {
    return { ok: false, reason: `invalid baseline in ${baselinePath}` };
  }

  return { ok: true, ...baseline, source: baselinePath };
}

function normalizeExtraction(value) {
  if (!value || typeof value !== 'object') {
    return { ok: false, reason: 'extractor returned no result' };
  }
  if (value.ok === false) {
    return {
      ok: false,
      reason: typeof value.reason === 'string' && value.reason ? value.reason : 'extract failed',
    };
  }

  const version = typeof value.version === 'string' ? value.version.trim() : '';
  if (!parseVersionSegments(version)) {
    return { ok: false, reason: `extractor returned invalid version: ${version || '<empty>'}` };
  }

  const versionCode = normalizeVersionCode(value.versionCode);
  if (value.versionCode !== undefined && value.versionCode !== null && versionCode === undefined) {
    return { ok: false, reason: `extractor returned invalid versionCode: ${value.versionCode}` };
  }

  return {
    ok: true,
    version,
    ...(versionCode === undefined ? {} : { versionCode }),
  };
}

function formatError(error) {
  const message =
    error instanceof Error ? error.message : typeof error === 'string' ? error : String(error);
  const cause = error && typeof error === 'object' ? error.cause : null;
  const causeDetail =
    cause && typeof cause === 'object' ? cause.code ?? cause.message : cause;
  const suffix =
    causeDetail && !message.includes(String(causeDetail)) ? ` (${String(causeDetail)})` : '';
  return `${message || 'unknown error'}${suffix}`.replace(/\s+/g, ' ').slice(0, 600);
}

async function fetchPage(url, fetchImpl, timeoutMs) {
  if (typeof fetchImpl !== 'function') {
    return { ok: false, reason: 'no fetch implementation available' };
  }

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  timer.unref?.();

  try {
    const response = await fetchImpl(url, {
      headers: {
        accept: 'text/html,application/xhtml+xml,application/json;q=0.8,*/*;q=0.5',
        'user-agent': 'KdKit-upstream-watcher/1.0',
      },
      redirect: 'follow',
      signal: controller.signal,
    });

    if (!response || typeof response.text !== 'function') {
      return { ok: false, reason: 'fetch returned a response without text()' };
    }
    if (response.ok === false) {
      return { ok: false, reason: `HTTP ${response.status ?? 'error'} from upstream` };
    }

    const body = await response.text();
    if (typeof body !== 'string') {
      return { ok: false, reason: 'upstream response body is not text' };
    }
    return { ok: true, body };
  } catch (error) {
    if (controller.signal.aborted || error?.name === 'AbortError') {
      return { ok: false, reason: `fetch timed out after ${timeoutMs} ms` };
    }
    return { ok: false, reason: `network error: ${formatError(error)}` };
  } finally {
    clearTimeout(timer);
  }
}

async function readStatus(statusPath) {
  try {
    const text = await readFile(statusPath, 'utf8');
    const value = JSON.parse(text);
    return value && typeof value === 'object' ? value : null;
  } catch {
    return null;
  }
}

async function writeStatus(statusPath, value) {
  await mkdir(path.dirname(statusPath), { recursive: true });
  const temporaryPath = `${statusPath}.tmp-${process.pid}`;
  try {
    await writeFile(temporaryPath, `${JSON.stringify(value, null, 2)}\n`, 'utf8');
    await rename(temporaryPath, statusPath);
  } finally {
    await rm(temporaryPath, { force: true }).catch(() => {});
  }
}

function timestamp(now) {
  const value = now();
  const date = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(date.getTime())) throw new Error('clock returned an invalid date');
  return date.toISOString();
}

/**
 * Run one check. Fetch and extraction failures are returned as {ok:false}
 * instead of thrown; local status write failures still throw.
 */
export async function checkUpstream({
  url,
  baseline,
  fetchImpl = globalThis.fetch,
  extractor = extractVersionWithRegex,
  timeoutMs = DEFAULT_TIMEOUT_MS,
  statusPath = DEFAULT_PATHS.status,
  dryRun = false,
  now = () => new Date(),
} = {}) {
  if (typeof url !== 'string' || url.trim() === '') {
    return { ok: false, reason: 'upstream URL is not configured' };
  }

  const currentBaseline = normalizeBaseline(baseline);
  if (!currentBaseline) {
    return { ok: false, reason: 'baseline version is missing or invalid' };
  }

  const fetched = await fetchPage(url.trim(), fetchImpl, timeoutMs);
  if (!fetched.ok) return fetched;

  let extracted;
  try {
    extracted = await extractor(fetched.body, { url: url.trim() });
  } catch (error) {
    return { ok: false, reason: `extractor failed: ${formatError(error)}` };
  }

  const upstream = normalizeExtraction(extracted);
  if (!upstream.ok) return upstream;

  const comparison = compareVersionStrings(upstream.version, currentBaseline.version);
  if (comparison === null) {
    return {
      ok: false,
      reason: `cannot compare versions: ${upstream.version} vs ${currentBaseline.version}`,
    };
  }

  const newerVersionName = comparison > 0;
  const newerVersionCode =
    comparison === 0 &&
    upstream.versionCode !== undefined &&
    currentBaseline.versionCode !== undefined &&
    upstream.versionCode > currentBaseline.versionCode;
  const isNew = newerVersionName || newerVersionCode;

  if (!isNew) {
    return {
      ok: true,
      verdict: 'up_to_date',
      version: upstream.version,
      ...(upstream.versionCode === undefined ? {} : { versionCode: upstream.versionCode }),
      baseline: currentBaseline,
    };
  }

  const nowIso = timestamp(now);
  let statusRecord = null;
  if (!dryRun) {
    const existing = await readStatus(statusPath);
    const existingCode = normalizeVersionCode(existing?.versionCode) ?? null;
    const upstreamCode = upstream.versionCode ?? null;
    const sameRelease =
      existing?.version === upstream.version && existingCode === upstreamCode;
    const firstSeenAt =
      sameRelease && typeof existing.firstSeenAt === 'string' ? existing.firstSeenAt : nowIso;

    statusRecord = {
      version: upstream.version,
      versionCode: upstreamCode,
      firstSeenAt,
      lastSeenAt: nowIso,
      source: url.trim(),
    };
    await writeStatus(statusPath, statusRecord);
  }

  return {
    ok: true,
    verdict: 'new',
    version: upstream.version,
    ...(upstream.versionCode === undefined ? {} : { versionCode: upstream.versionCode }),
    baseline: currentBaseline,
    dryRun,
    ...(statusRecord === null ? {} : { statusRecord, statusPath }),
  };
}

function parseArgs(argv) {
  const args = { dryRun: false, help: false };

  for (let index = 0; index < argv.length; index += 1) {
    const argument = argv[index];
    const takeValue = () => {
      index += 1;
      if (index >= argv.length) throw new Error(`${argument} needs a value`);
      return argv[index];
    };

    if (argument === '--dry-run') {
      args.dryRun = true;
    } else if (argument === '--help' || argument === '-h') {
      args.help = true;
    } else if (argument === '--url') {
      args.url = takeValue();
    } else if (argument.startsWith('--url=')) {
      args.url = argument.slice('--url='.length);
    } else if (argument === '--config') {
      args.config = takeValue();
    } else if (argument.startsWith('--config=')) {
      args.config = argument.slice('--config='.length);
    } else if (argument === '--baseline') {
      args.baseline = takeValue();
    } else if (argument.startsWith('--baseline=')) {
      args.baseline = argument.slice('--baseline='.length);
    } else if (argument === '--status') {
      args.status = takeValue();
    } else if (argument.startsWith('--status=')) {
      args.status = argument.slice('--status='.length);
    } else if (argument === '--timeout-ms') {
      args.timeoutMs = Number.parseInt(takeValue(), 10);
    } else if (argument.startsWith('--timeout-ms=')) {
      args.timeoutMs = Number.parseInt(argument.slice('--timeout-ms='.length), 10);
    } else {
      throw new Error(`unknown argument: ${argument}`);
    }
  }

  if (
    args.timeoutMs !== undefined &&
    (!Number.isSafeInteger(args.timeoutMs) || args.timeoutMs <= 0)
  ) {
    throw new Error('--timeout-ms must be a positive integer');
  }
  return args;
}

async function loadConfig(configPath) {
  let text;
  try {
    text = await readFile(configPath, 'utf8');
  } catch (error) {
    throw new Error(`cannot read config ${configPath}: ${formatError(error)}`);
  }

  let config;
  try {
    config = JSON.parse(text);
  } catch (error) {
    throw new Error(`invalid JSON in ${configPath}: ${formatError(error)}`);
  }

  if (!config || typeof config !== 'object' || Array.isArray(config)) {
    throw new Error(`${configPath} must contain a JSON object`);
  }
  if (typeof config.url !== 'string' || config.url.trim() === '') {
    throw new Error(`${configPath}: "url" must be a non-empty string`);
  }
  if (
    config.timeoutMs !== undefined &&
    (!Number.isSafeInteger(config.timeoutMs) || config.timeoutMs <= 0)
  ) {
    throw new Error(`${configPath}: "timeoutMs" must be a positive integer`);
  }
  return config;
}

function displayPath(filePath) {
  const relative = path.relative(process.cwd(), filePath);
  return relative.startsWith('..') || path.isAbsolute(relative) ? filePath : relative;
}

export async function runCli(
  argv = process.argv.slice(2),
  {
    fetchImpl = globalThis.fetch,
    extractor = extractVersionWithRegex,
    stdout = process.stdout,
    stderr = process.stderr,
    baseline: baselineOverride,
    now = () => new Date(),
  } = {},
) {
  let args;
  try {
    args = parseArgs(argv);
  } catch (error) {
    stderr.write(`ARGUMENT_ERROR ${formatError(error)}\n${USAGE}`);
    return 2;
  }

  if (args.help) {
    stdout.write(USAGE);
    return 0;
  }

  let config = {};
  if (!args.url || args.config) {
    const configPath = args.config ?? DEFAULT_PATHS.config;
    try {
      config = await loadConfig(configPath);
    } catch (error) {
      stderr.write(`CONFIG_ERROR ${formatError(error)}\n`);
      return 2;
    }
  }

  const url = args.url ?? config.url;
  const timeoutMs = args.timeoutMs ?? config.timeoutMs ?? DEFAULT_TIMEOUT_MS;

  let baseline;
  if (baselineOverride !== undefined) {
    baseline = normalizeBaseline(baselineOverride);
    if (!baseline) {
      stderr.write('BASELINE_ERROR injected baseline is missing or invalid\n');
      return 2;
    }
  } else {
    const baselinePath = args.baseline ?? DEFAULT_PATHS.baseline;
    const loaded = await readHostBaseline(baselinePath);
    if (!loaded.ok) {
      stderr.write(`BASELINE_ERROR ${loaded.reason}\n`);
      return 2;
    }
    baseline = loaded;
  }

  const statusPath = args.status ?? DEFAULT_PATHS.status;

  try {
    const result = await checkUpstream({
      url,
      baseline,
      fetchImpl,
      extractor,
      timeoutMs,
      statusPath,
      dryRun: args.dryRun,
      now,
    });

    if (!result.ok) {
      stdout.write(`UNCONFIRMED ${result.reason}\n`);
      stdout.write('ACTION manual check required; status file not written\n');
      return 0;
    }

    if (result.verdict === 'new') {
      stdout.write(`NEW_VERSION ${result.version}\n`);
      stdout.write(`UPSTREAM_VERSION_CODE ${result.versionCode ?? 'unknown'}\n`);
      stdout.write(
        `BASELINE_VERSION ${result.baseline.version} (${result.baseline.versionCode ?? 'unknown'})\n`,
      );
      stdout.write(
        args.dryRun
          ? 'DRY_RUN status file not written\n'
          : `STATUS_WRITTEN ${displayPath(result.statusPath)}\n`,
      );
      return 0;
    }

    stdout.write(`UP_TO_DATE ${result.baseline.version}\n`);
    stdout.write(
      `UPSTREAM_VERSION ${result.version}` +
        `${result.versionCode === undefined ? '' : ` (${result.versionCode})`}\n`,
    );
    return 0;
  } catch (error) {
    stderr.write(`ERROR ${formatError(error)}\n`);
    return 1;
  }
}

function isMainModule() {
  if (!process.argv[1]) return false;
  try {
    return path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
  } catch {
    return false;
  }
}

if (isMainModule()) {
  process.exitCode = await runCli();
}
