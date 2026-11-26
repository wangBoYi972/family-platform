#!/usr/bin/env node
/**
 * scripts/verify-all.mjs
 * 一条命令跑完全部质量门禁并汇总，供改动前后对比留证。
 *
 * 用法：
 *   node scripts/verify-all.mjs                       # 串行跑全部 6 项（默认）
 *   node scripts/verify-all.mjs --only=shared         # 只跑 shared 单测
 *   node scripts/verify-all.mjs --only=backend,frontend
 *   node scripts/verify-all.mjs --parallel            # 并行（内存紧张时慎用）
 *
 * 退出码：0=全绿 / 1=至少一项门禁失败 / 2=脚本自身错误(参数/工具链/锁文件/写报告) / 130=用户中断
 */
import { spawn, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(SCRIPT_DIR, '..');
const REPORT_DIR = join(SCRIPT_DIR, 'reports');

function die(msg, code = 2) {
  process.stderr.write(`[verify-all] ${msg}\n`);
  process.exit(code);
}

// ---------- 参数解析 ----------
const argv = process.argv.slice(2);
let only = null;
let parallel = false;
for (const a of argv) {
  if (a === '--parallel') parallel = true;
  else if (a.startsWith('--only=')) only = a.slice('--only='.length).trim();
  else if (a === '--help' || a === '-h') {
    process.stdout.write(
      '用法: node scripts/verify-all.mjs [--only=backend|frontend|shared|<task-id>[,<task-id>...]] [--parallel]\n' +
      '退出码: 0=全绿 1=门禁失败 2=脚本错误 130=中断\n'
    );
    process.exit(0);
  } else die(`未知参数: ${a}`);
}
if (only === '') die('--only 不能为空');

// ---------- 任务定义 ----------
// 三端 uni 产物目录为 dist/build/h5（vite 插件默认 outDir），根 index.html 为 HTML 模板、src/ 为源码根。
const TASKS = [
  { id: 'backend:verify', group: 'backend', cwd: ROOT,
    cmd: 'mvn', args: ['-B', '-ntp', '-f', 'backend/pom.xml', 'verify'], tools: ['mvn'] },
  { id: 'shared:unit', group: 'shared', cwd: join(ROOT, 'apps', 'shared'),
    cmd: 'node', args: ['--test'], tools: ['node'] },
  { id: 'admin-web:build', group: 'frontend', cwd: join(ROOT, 'apps', 'admin-web'),
    cmd: 'pnpm', args: ['build'], tools: ['pnpm', 'node'] },
  { id: 'mini-family:build:h5', group: 'frontend', cwd: join(ROOT, 'apps', 'mini-family'),
    cmd: 'pnpm', args: ['build:h5'], tools: ['pnpm', 'node'] },
  { id: 'mini-archive:build:h5', group: 'frontend', cwd: join(ROOT, 'apps', 'mini-archive'),
    cmd: 'pnpm', args: ['build:h5'], tools: ['pnpm', 'node'] },
  { id: 'mobile-app:build:h5', group: 'frontend', cwd: join(ROOT, 'apps', 'mobile-app'),
    cmd: 'pnpm', args: ['build:h5'], tools: ['pnpm', 'node'] },
];

function selectTasks() {
  if (!only) return TASKS;
  const keys = only.split(',').map((s) => s.trim()).filter(Boolean);
  const selected = TASKS.filter((t) => keys.includes(t.id) || keys.includes(t.group));
  const unknown = keys.filter((k) => !TASKS.some((t) => t.id === k || t.group === k));
  if (unknown.length) die(`--only 含未知项: ${unknown.join(', ')}`);
  if (!selected.length) die(`--only 未选中任何任务: ${only}`);
  return selected;
}

// ---------- 工具链探测 ----------
const TOOL_PROBES = {
  node: ['node', '-v'],
  pnpm: ['pnpm', '-v'],
  mvn: ['mvn', '-v'],
  java: ['java', '-version'],
  git: ['git', '--version'],
};
function probe(name) {
  const [cmd, ...args] = TOOL_PROBES[name];
  try {
    const r = spawnSync(cmd, args, { shell: true, encoding: 'utf8', windowsHide: true });
    const out = `${r.stdout || ''}${r.stderr || ''}`.trim().split(/\r?\n/)[0] || '';
    return r.status === 0 ? out : `MISSING(${out || 'exit ' + r.status})`;
  } catch (e) {
    return `MISSING(${e.message})`;
  }
}

// ---------- 单任务执行 ----------
const activeChildren = new Set();
let interrupted = false;

function base(task, full, durationMs) {
  return { name: task.id, group: task.group, cmd: full, cwd: task.cwd, exitCode: null, durationMs, passed: false };
}

function runTask(task) {
  return new Promise((resolve) => {
    const start = Date.now();
    const full = `${task.cmd} ${task.args.join(' ')}`;
    process.stdout.write(`\n=== [${task.id}] ${full} (cwd=${task.cwd}) ===\n`);
    let child;
    try {
      child = spawn(task.cmd, task.args, {
        cwd: task.cwd, shell: true, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'],
      });
    } catch (e) {
      resolve({ ...base(task, full, Date.now() - start), error: String(e) });
      return;
    }
    activeChildren.add(child);
    let tail = '';
    const relay = (chunk) => {
      const s = chunk.toString();
      tail = (tail + s).slice(-2000);
      process.stdout.write(s);
    };
    child.stdout.on('data', relay);
    child.stderr.on('data', relay);
    child.on('error', (err) => {
      activeChildren.delete(child);
      resolve({ ...base(task, full, Date.now() - start), error: String(err), tail });
    });
    child.on('close', (code) => {
      activeChildren.delete(child);
      const r = { ...base(task, full, Date.now() - start), exitCode: code };
      r.passed = code === 0;
      if (!r.passed) r.tail = tail;
      resolve(r);
    });
  });
}

// ---------- 主流程 ----------
(async () => {
  const tasks = selectTasks();

  // 锁文件预检：pnpm 任务必须有锁文件，否则 --frozen-lockfile 必然失败。
  for (const t of tasks) {
    if (t.tools.includes('pnpm')) {
      const lf = join(t.cwd, 'pnpm-lock.yaml');
      if (!existsSync(lf)) die(`缺少锁文件: ${lf}`);
    }
  }

  const toolchain = {
    node: probe('node'),
    pnpm: probe('pnpm'),
    mvn: probe('mvn'),
    java: probe('java'),
    git: probe('git'),
  };
  toolchain.commit = (() => {
    try {
      return spawnSync('git', ['rev-parse', 'HEAD'], { cwd: ROOT, shell: true, encoding: 'utf8', windowsHide: true })
        .stdout.trim() || 'unknown';
    } catch {
      return 'unknown';
    }
  })();

  // 仅对本次选中任务所需的工具做缺失预检。
  const needed = new Set(tasks.flatMap((t) => t.tools));
  for (const tool of needed) {
    if (String(toolchain[tool]).startsWith('MISSING')) die(`缺少必需工具 ${tool}: ${toolchain[tool]}`);
  }

  const startedAt = new Date().toISOString();
  const t0 = Date.now();
  let results;
  if (parallel) {
    process.stdout.write('[verify-all] 并行模式\n');
    results = await Promise.all(tasks.map(runTask));
  } else {
    results = [];
    for (const t of tasks) results.push(await runTask(t));
  }

  const failed = results.filter((r) => !r.passed);
  const overall = interrupted ? 130 : (failed.length ? 1 : 0);

  process.stdout.write('\n========== 门禁汇总 ==========\n');
  for (const r of results) {
    process.stdout.write(
      `${r.passed ? 'PASS' : 'FAIL'}  ${r.name.padEnd(24)} ${String(r.durationMs).padStart(7)}ms  exit=${r.exitCode}\n`
    );
  }
  process.stdout.write(`合计 ${results.length} 项，通过 ${results.length - failed.length}，失败 ${failed.length}。退出码=${overall}\n`);

  const report = {
    startedAt,
    finishedAt: new Date().toISOString(),
    root: ROOT,
    toolchain,
    options: { only: only || 'all', parallel },
    summary: {
      total: results.length,
      passed: results.length - failed.length,
      failed: failed.length,
      durationMs: Date.now() - t0,
    },
    results,
    exitCode: overall,
  };
  try {
    mkdirSync(REPORT_DIR, { recursive: true });
    const d = new Date();
    const p = (n) => String(n).padStart(2, '0');
    const ts = `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
    const file = join(REPORT_DIR, `verify-${ts}.json`);
    writeFileSync(file, JSON.stringify(report, null, 2), 'utf8');
    process.stdout.write(`报告: ${file}\n`);
  } catch (e) {
    die(`写入报告失败: ${e.message}`, 2);
  }

  process.exit(overall);
})().catch((e) => die(`未捕获错误: ${(e && e.stack) || e}`, 2));

process.on('SIGINT', () => {
  interrupted = true;
  for (const c of activeChildren) {
    try { c.kill(); } catch { /* noop */ }
  }
});
