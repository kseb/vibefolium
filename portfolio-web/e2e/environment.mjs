import { spawn } from 'node:child_process';
import { createServer } from 'node:net';
import { createWriteStream } from 'node:fs';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { dirname, resolve, delimiter } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createOidcProvider } from './oidc-provider.mjs';
import { seed } from './seed.mjs';

const web = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const root = resolve(web, '..');
const backend = resolve(root, 'portfolio-headless');
const runtime = resolve(web, 'test-results', `environment-${Date.now()}-${process.pid}`);
const project = `portfolio-e2e-${process.pid}`;
const compose = ['compose', '-p', project, '-f', resolve(backend, 'docker-compose.e2e.yml')];
const children = new Set();
const logs = [];
let oidc;
let databaseStarted = false;
let stopping = false;
let stop;
const interrupted = new Promise(resolve => { stop = resolve; });
const startupAbort = new AbortController();
const env = { ...process.env };
// Never inherit deployment configuration, credentials or Spring overrides.
for (const name of Object.keys(env)) {
  if (/^(PORTFOLIO_|POCKET_ID_|SPRING_|SERVER_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)/.test(name)) delete env[name];
}
const java = env.JAVA_HOME ? resolve(env.JAVA_HOME, 'bin/java') : 'java';

function launch(command, args, label, options = {}) {
  const child = spawn(command, args, { cwd: web, env, stdio: ['ignore', 'pipe', 'pipe'], ...options });
  const log = createWriteStream(resolve(runtime, `${label}.log`)); logs.push(log);
  child.stdout.pipe(log); child.stderr.pipe(log);
  children.add(child);
  child.on('error', error => { console.error(`${label}: ${error.message}`); child.launchError = error; });
  child.on('exit', () => children.delete(child));
  return child;
}
async function command(command, args, label, options) {
  const child = launch(command, args, label, options);
  const code = await new Promise((resolve, reject) => { child.once('error', reject); child.once('exit', resolve); });
  if (code !== 0) throw new Error(`${label} failed (${code}); see ${runtime}/${label}.log`);
}
async function freePort(port) {
  const server = createServer();
  await new Promise((resolve, reject) => {
    server.once('error', () => reject(new Error(`Port ${port} is occupied. Existing services were left running.`)));
    server.listen(port, '127.0.0.1', resolve);
  });
  await new Promise(resolve => server.close(resolve));
}
async function ready(url, child) {
  const deadline = Date.now() + 180_000;
  while (Date.now() < deadline && !stopping) {
    if (child?.exitCode !== null || child?.launchError) throw new Error(`Service exited before ${url} became ready; see ${runtime}`);
    try { const response = await fetch(url, { signal: AbortSignal.timeout(2000) }); if (response.ok || response.status === 401) return; } catch { /* startup */ }
    await Promise.race([new Promise(resolve => setTimeout(resolve, 500)), interrupted]);
  }
  throw new Error(`Service not ready: ${url}; see ${runtime}`);
}
async function cleanup() {
  stopping = true;
  for (const child of children) child.kill('SIGTERM');
  await Promise.all([...children].map(child => new Promise(resolve => {
    child.once('exit', resolve);
    const timer = setTimeout(() => { child.kill('SIGKILL'); resolve(); }, 5000); timer.unref();
  })));
  if (oidc) await new Promise(resolve => oidc.close(resolve));
  let cleanupError;
  if (databaseStarted) {
    try { await command('docker', [...compose, 'logs', '--no-color'], 'postgres'); }
    catch (error) { console.error(`Could not collect database logs: ${error.message}`); }
    try { await command('docker', [...compose, 'down', '--volumes', '--remove-orphans'], 'cleanup'); }
    catch (error) { cleanupError = error; }
  }
  for (const log of logs) log.end();
  if (cleanupError) throw cleanupError;
}
for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => { console.log('Stopping isolated test environment…'); stopping = true; startupAbort.abort(); stop(); });

try {
  await mkdir(runtime, { recursive: true });
  await writeFile(resolve(runtime, 'control.json'), JSON.stringify({ pid: process.pid, project, composeFile: resolve(backend, 'docker-compose.e2e.yml') }, null, 2));
  console.log(`LOCAL TEST ONLY. Logs and fixtures: ${runtime}`);
  console.log(`Environment PID: ${process.pid}; disposable Docker project: ${project}`);
  for (const port of [11411, 15432, 18080, 14200]) await freePort(port);
  await command(java, ['-version'], 'java-version');
  const version = await readFile(resolve(runtime, 'java-version.log'), 'utf8');
  const javaVersion = version.match(/version "(25(?:\.\d+){0,3})"/)?.[1];
  const [, interim = 0, update = 0, patch = 0] = javaVersion?.split('.').map(Number) ?? [];
  const hasSecurityUpdate = interim > 0 || update > 5 || (update === 5 && patch >= 1);
  if (!hasSecurityUpdate) {
    throw new Error('Set JAVA_HOME to a Java 25 JDK at version 25.0.5.1 or later.');
  }
  await command('docker', ['info'], 'docker-info');
  await command('mvn', ['-nsu', '-f', resolve(backend, 'pom.xml'), 'test-compile', 'dependency:build-classpath',
    '-Dmdep.includeScope=test', '-Dmdep.outputFile=target/e2e-classpath.txt'], 'backend-build');
  if (stopping) throw new Error('Startup interrupted');
  databaseStarted = true;
  await command('docker', [...compose, 'up', '-d', '--wait', '--wait-timeout', '90'], 'database-start');
  oidc = createOidcProvider();
  await new Promise((resolve, reject) => { oidc.once('error', reject); oidc.listen(11411, '127.0.0.1', resolve); });
  const classpath = [resolve(backend, 'target/classes'), resolve(backend, 'target/test-classes'),
    (await readFile(resolve(backend, 'target/e2e-classpath.txt'), 'utf8')).trim()].join(delimiter);
  const api = launch(java, ['-cp', classpath, 'name.abuchen.portfolio.headless.BrowserTestApplication', runtime], 'backend');
  await ready('http://localhost:18080/api/auth/me', api);
  const frontend = launch(process.execPath, ['node_modules/@angular/cli/bin/ng.js', 'serve', '--host', '127.0.0.1',
    '--port', '14200', '--proxy-config', 'e2e/proxy.json'], 'frontend');
  await ready('http://127.0.0.1:14200', frontend);
  await seed(runtime, startupAbort.signal);
  if (stopping) throw new Error('Startup interrupted');
  await writeFile(resolve(runtime, 'ready'), 'ready\n');
  console.log('Ready: http://127.0.0.1:14200 — choose Test Alice or Test Bob. Ctrl+C removes this disposable database.');
  if (process.argv.includes('--run-tests')) {
    const runner = launch(process.execPath, ['node_modules/@playwright/test/cli.js', 'test', '--config=e2e/playwright.config.mjs'],
      'playwright', { env: { ...env, E2E_RUNTIME: runtime } });
    runner.stdout.on('data', chunk => process.stdout.write(chunk));
    runner.stderr.on('data', chunk => process.stderr.write(chunk));
    const code = await Promise.race([new Promise(resolve => runner.once('exit', resolve)), interrupted.then(() => 130)]);
    process.exitCode = code ?? 1;
  } else {
    for (const child of [api, frontend]) child.once('exit', () => { if (!stopping) { console.error('A service exited; inspect logs.'); process.exitCode = 1; stop(); } });
    await interrupted;
  }
} catch (error) {
  console.error(error.message); process.exitCode = 1;
} finally {
  try { await cleanup(); } catch (error) { console.error(`Cleanup failed: ${error.message}`); process.exitCode = 1; }
}
