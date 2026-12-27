// The package as a user gets it: packed, installed into an empty folder, run on the supported Node versions and compiled against.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { answer, fake } from '../support.mjs';

const CLIENT = fileURLToPath(new URL('../../', import.meta.url));
const NODES = ['22.13.0', '24.24.0', '26.15.1'];
// What the npm package `node` installs from its install script, which npm can be set to block.
const NODE_PACKAGE = `${process.platform === 'darwin' && process.arch === 'arm64' ? 'node-bin' : 'node'}-${process.platform}-${process.arch}`;

const USE = `
  assert.equal(process.versions.node, process.argv[2]);
  assert.equal(clean('a\\u0007b'), 'a?b');
  assert.equal(oneLine('a\\n b'), 'a b');
  const files = localFiles({ folder: '.' });
  assert.deepEqual([...files.typed('cat @a').inputs], ['a']);
  new BeshClient({ endpoint: process.argv[3], files });
  const seen = [];
  new BeshClient({ endpoint: process.argv[3] }).run('users', { onOut: (r) => seen.push(r) }).then((result) => {
    assert.deepEqual(seen, [{ id: 101 }]);
    assert.deepEqual(result, { kind: 'end', status: 0, vars: { n: 1 }, skippedFiles: [] });
  });
`;
const CONSUMER = `
import { BeshClient, clean, oneLine, type RunResult } from 'besh-client';
import { localFiles, type LocalFilesOptions } from 'besh-client/files';
const options: LocalFilesOptions = { folder: '.', overwrite: async (name) => name === 'a', maxBytes: 10 };
export async function use(): Promise<string> {
  const seen: unknown[] = [];
  const client = new BeshClient({ endpoint: 'http://127.0.0.1/besh', files: localFiles(options) });
  const result: RunResult = await client.run('users', { onOut: (r) => seen.push(r), confirm: (items) => items.length === 1 });
  return result.kind === 'end' ? clean(String(result.status)) : oneLine(result.kind);
}
`;

const COMPILES = {
  'commonjs with node': ['cjs', '--module', 'commonjs', '--moduleResolution', 'node'],
  'node16 as an ES module': ['esm', '--module', 'node16'],
  'node20 as CommonJS': ['cjs', '--module', 'node20'],
  'nodenext as CommonJS': ['cjs', '--module', 'nodenext'],
  bundler: ['esm', '--module', 'esnext', '--moduleResolution', 'bundler'],
  'without the DOM library': ['esm', '--module', 'nodenext', '--lib', 'ES2022', '--types', 'node', '--typeRoots', join(CLIENT, 'node_modules/@types')],
};

const exec = (file, args, options) => new Promise((resolve) => {
  execFile(file, args, { timeout: 180_000, ...options }, (error, stdout, stderr) => resolve({ error, stdout, stderr }));
});
const succeed = async (...command) => {
  const done = await exec(...command);
  assert.ok(!done.error, `${done.error?.message}\n${done.stdout}`);
  return done;
};

test('the packed package', { concurrency: true }, async (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'besh-client-pack-'));
  const put = (path, text) => { mkdirSync(join(tmp, path, '..'), { recursive: true }); writeFileSync(join(tmp, path), text); };
  const install = (folder, ...packages) => succeed('npm', ['install', '--ignore-scripts', '--no-audit', '--no-fund', ...packages], { cwd: join(tmp, folder) });

  put('nodes/package.json', '{}');
  put('app/package.json', '{}');
  const setup = [
    install('nodes', ...NODES.map((v) => `node-${v}@npm:${NODE_PACKAGE}@${v}`)),
    succeed('npm', ['pack', '--pack-destination', tmp], { cwd: CLIENT })
      .then(() => install('app', join(tmp, readdirSync(tmp).find((f) => f.endsWith('.tgz'))))),
  ];
  // When one fails, the other still writes there.
  t.after(async () => { await Promise.allSettled(setup); rmSync(tmp, { recursive: true, force: true }); });
  await Promise.all(setup);
  const node = (version, args) => succeed(join(tmp, `nodes/node_modules/node-${version}/bin/node`), args, { cwd: join(tmp, 'app'), env: {} });

  const runs = NODES.flatMap((version) => ['import', 'require'].map((how) => ({ version, how })));
  const server = await fake(runs.map(() => answer(200, [{ type: 'out', record: { id: 101 } }, { type: 'end', status: 0, vars: { n: 1 } }])));
  t.after(() => server.close());
  put('app/import.mjs', `import assert from 'node:assert/strict';\nimport { BeshClient, clean, oneLine } from 'besh-client';\nimport { localFiles } from 'besh-client/files';\n${USE}`);
  put('app/require.cjs', `const assert = require('node:assert/strict');\nconst { BeshClient, clean, oneLine } = require('besh-client');\nconst { localFiles } = require('besh-client/files');\n${USE}`);
  put('app/cjs/package.json', '{ "type": "commonjs" }');
  put('app/esm/package.json', '{ "type": "module" }');
  for (const kind of ['cjs', 'esm']) put(`app/${kind}/use.ts`, CONSUMER);
  const compile = ([kind, ...flags]) => exec(process.execPath, [join(CLIENT, 'node_modules/typescript/bin/tsc'),
    '--noEmit', '--strict', '--skipLibCheck', 'false', '--target', 'ES2022', ...flags, 'use.ts'], { cwd: join(tmp, 'app', kind) });

  await Promise.all([
    t.test('holds only what it should', () => {
      const root = join(tmp, 'app/node_modules');
      assert.deepEqual(readdirSync(root).filter((f) => !f.startsWith('.')), ['besh-client']);
      const built = readdirSync(join(CLIENT, 'src')).flatMap((f) => ['.js', '.d.ts'].map((end) => `dist/${f.replace(/\.ts$/, end)}`));
      const optional = ['README.md', 'CHANGELOG.md'].filter((f) => existsSync(join(CLIENT, f)));
      const files = readdirSync(join(root, 'besh-client'), { recursive: true }).filter((f) => f !== 'dist');
      assert.deepEqual(files.sort(), ['package.json', 'LICENSE', ...optional, ...built].sort());
    }),
    ...runs.map(({ version, how }) => t.test(`${how} on Node ${version}`, async () => {
      const { stdout, stderr } = await node(version, [how === 'import' ? 'import.mjs' : 'require.cjs', version, server.url]);
      assert.equal(stdout, '');
      assert.equal(stderr, ''); // Node before 22.13 warns about require of an ES module (F116)
    })),
    ...Object.entries(COMPILES).map(([name, settings]) => t.test(`compiles: ${name}`, async () => {
      const { error, stdout } = await compile(settings);
      assert.ok(!error, `${error?.message}\n${stdout}`);
    })),
    t.test('node16 as CommonJS fails with TS1479 only', async () => {
      const { stdout } = await compile(['cjs', '--module', 'node16']); // once for each of the two imports
      assert.deepEqual(stdout.match(/error TS\d+/g), ['error TS1479', 'error TS1479'], stdout);
    }),
  ]);
});
