import { spawnSync } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { createServer } from 'node:net';
import { fileURLToPath } from 'node:url';

const frontend = resolve(fileURLToPath(new URL('..', import.meta.url)));
const root = resolve(frontend, '..');
const compose = resolve(root, 'compose.e2e.yml');
const project = `ckp-e2e-${randomUUID().slice(0, 12)}`;
const dir = await mkdtemp(join(tmpdir(), 'ckp-e2e-'));
const envFile = join(dir, 'e2e.env');
const portProbe = createServer();
await new Promise((resolveListen, reject) => portProbe.once('error', reject).listen(0, '127.0.0.1', resolveListen));
const e2ePort = portProbe.address().port;
await new Promise(resolveClose => portProbe.close(resolveClose));
const adminUser = `e2e-admin-${randomBytes(5).toString('hex')}`;
const adminPassword = `E2e-${randomBytes(24).toString('base64url')}-A9!`;
const variables = {
  DATABASE_PASSWORD: randomBytes(30).toString('base64url'),
  E2E_ADMIN_USER: adminUser,
  E2E_ADMIN_PASSWORD: adminPassword,
  E2E_PORT: String(e2ePort),
};
await writeFile(envFile, Object.entries(variables).map(([key, value]) => `${key}=${value}`).join('\n'), { mode: 0o600 });

const logDir = process.env.E2E_LOG_DIR ?? join(process.env.LOCALAPPDATA ?? tmpdir(), 'Temp', 'opencode');
await (await import('node:fs/promises')).mkdir(logDir, { recursive: true });
const logPath = join(logDir, `${project}.log`);
const docker = (args) => spawnSync('docker', ['compose', '-f', compose, '-p', project, '--env-file', envFile, ...args], {
  cwd: root,
  encoding: 'utf8',
  timeout: 240_000,
});
const record = (label, result) => {
  const { appendFileSync } = awaitableFs;
  appendFileSync(logPath, `\n## ${label}\n${result.stdout ?? ''}${result.stderr ?? ''}`);
};
const awaitableFs = await import('node:fs');
let exitCode = 1;
try {
  await writeFile(logPath, `Playwright E2E project=${project}\n`);
  const up = docker(['up', '-d', '--build', '--wait', '--wait-timeout', '180', 'postgres', 'backend', 'frontend']);
  record('docker compose up', up);
  if (up.error || up.status !== 0) throw new Error(`Isolated Compose startup failed; details in ${logPath}`);
  const baseURL = `http://127.0.0.1:${e2ePort}`;
  const playwright = spawnSync(process.execPath, ['node_modules/@playwright/test/cli.js', 'test'], {
    cwd: frontend,
    encoding: 'utf8',
    timeout: 240_000,
    env: {
      ...process.env,
      E2E_BASE_URL: baseURL,
      E2E_ADMIN_USER: adminUser,
      E2E_ADMIN_PASSWORD: adminPassword,
      E2E_ARTIFACT_DIR: join(logDir, project),
    },
  });
  record('playwright test', playwright);
  process.stdout.write(`${playwright.stdout ?? ''}${playwright.stderr ?? ''}`);
  if (playwright.error) throw playwright.error;
  exitCode = playwright.status ?? 1;
} catch (error) {
  console.error(error.message);
} finally {
  const down = docker(['down', '--volumes', '--remove-orphans']);
  record('docker compose down', down);
  await rm(dir, { recursive: true, force: true });
}
console.log(`E2E Compose log: ${logPath}`);
process.exitCode = exitCode;
