// The package's own shape: what npm publishes and what a consumer resolves.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');

test('package.json says what the package is and how it resolves', () => {
  const pkg = JSON.parse(read('package.json'));
  assert.equal(pkg.name, 'besh-client');
  assert.match(pkg.version, /^\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$/);
  assert.equal(pkg.type, 'module');
  assert.equal(pkg.main, './dist/index.js');
  assert.equal(pkg.types, './dist/index.d.ts');
  // `default`, not `import`: with `import` alone, `require` fails.
  assert.deepEqual(pkg.exports, {
    '.': { types: './dist/index.d.ts', default: './dist/index.js' },
    './files': { types: './dist/files.d.ts', default: './dist/files.js' },
  });
  // For TypeScript with `moduleResolution: node`, which does not read `exports`.
  assert.deepEqual(pkg.typesVersions, { '*': { files: ['./dist/files.d.ts'] } });
  assert.equal(pkg.sideEffects, false);
  assert.deepEqual(pkg.engines, { node: '>=22.13' });
  assert.deepEqual(pkg.files, ['dist', 'CHANGELOG.md']);
  assert.equal(pkg.license, 'Apache-2.0');
  assert.equal(pkg.author, 'Dimi Paun');
  assert.deepEqual(pkg.repository, {
    type: 'git', url: 'git+https://github.com/dimipaun/besh.git', directory: 'client',
  });
  for (const kind of ['dependencies', 'peerDependencies', 'optionalDependencies']) assert.equal(pkg[kind], undefined);
});

test('the lock file repeats the version', () => {
  const { version } = JSON.parse(read('package.json'));
  const lock = JSON.parse(read('package-lock.json'));
  assert.equal(lock.version, version);
  assert.equal(lock.packages[''].version, version);
});

test('the licence is the one of the repository', () => {
  assert.equal(read('LICENSE'), read('../LICENSE'));
});

test('the source runs in a browser and prints nothing', () => {
  const files = readdirSync(new URL('../src/', import.meta.url), { recursive: true }).filter((f) => f.endsWith('.ts'));
  assert.ok(files.length > 0);
  // Only files.ts, the entry point for Node, may import `node:`.
  for (const file of files) assert.doesNotMatch(read(`src/${file}`), file === 'files.ts' ? /\bconsole\b/ : /['"`]node:|\bconsole\b/, file);
});

test('nothing that index.ts imports, directly or not, imports files.ts', () => {
  const reached = new Set(['index.ts']);
  for (const file of reached) { // a Set also visits what is added on the way
    for (const [, name] of read(`src/${file}`).matchAll(/['"`]\.\/([^'"`]+)\.js['"`]/g)) reached.add(`${name}.ts`);
  }
  assert.ok(reached.has('client.ts') && reached.has('text.ts'));
  assert.ok(!reached.has('files.ts'));
});

test('the code for browsers compiles without the types of Node', () => {
  // `files.ts` makes them visible to all of `src`, so the build itself accepts `Buffer` or `process` anywhere.
  const { options } = ts.getParsedCommandLineOfConfigFile(fileURLToPath(new URL('../tsconfig.json', import.meta.url)), {},
    { ...ts.sys, onUnRecoverableConfigFileDiagnostic: (problem) => assert.fail(ts.flattenDiagnosticMessageText(problem.messageText, '\n')) });
  const program = ts.createProgram([fileURLToPath(new URL('../src/index.ts', import.meta.url))], { ...options, types: [] });
  assert.deepEqual(ts.getPreEmitDiagnostics(program).map(({ file, messageText }) =>
    `${file?.fileName}: ${ts.flattenDiagnosticMessageText(messageText, '\n')}`), []);
});
