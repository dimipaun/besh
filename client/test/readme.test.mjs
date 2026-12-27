// The two examples of README.md are complete, short, and the Node one runs. T51's browser test runs the other one.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { answer, fake } from './support.mjs';

const readme = readFileSync(new URL('../README.md', import.meta.url), 'utf8');

/** The only block of the README in that language. */
function example(language) {
  const blocks = [...readme.matchAll(new RegExp(`^\`\`\`${language}\\n(.*?)^\`\`\`$`, 'gms'))];
  assert.equal(blocks.length, 1, `${language} blocks`);
  const code = blocks[0][1];
  assert.ok(code.split('\n').length - 1 < 60, `the ${language} example has 60 lines or more`);
  assert.doesNotMatch(code, /\bfetch\b|\b428\b|\bmissing\b|JSON\.parse|x-besh/, 'an example leaves the protocol to the client');
  return code;
}

test('the Node example streams, asks and starts a background job', { timeout: 20_000 }, async (t) => {
  const END = { type: 'end', status: 0, vars: {} };
  const fk = await fake([
    answer(200, [{ type: 'out', record: { n: 1 } }, { type: 'err', message: 'half\u009bway' }, { type: 'out', record: { n: 2 } }, END]),
    answer(428, [{ missing: [{ kind: 'confirm', name: 'company', prompt: 'Remove company 101?', token: 'token-1' }] }]),
    answer(200, [{ type: 'out', record: { removed: 101 } }, END]),
    answer(200, [{ type: 'detached', id: 'job-1' }, END]),
  ]);
  t.after(() => fk.close());
  // From the package's own folder, `besh-client` is the package itself.
  const run = promisify(execFile)(process.execPath, ['--input-type=module', '--eval', example('js')], {
    cwd: fileURLToPath(new URL('..', import.meta.url)),
    env: { ...process.env, BESH_URL: fk.url, BESH_TOKEN: 'test-token-not-secret' },
  });
  run.child.stdin.end('y\n');
  const { stdout, stderr } = await run;

  assert.deepEqual(fk.failures, []);
  assert.deepEqual(fk.posts.map(({ body }) => body),
    ['\nslow-count', '\ncompany --remove 101', 'Confirm: token-1\n\ncompany --remove 101', 'Detach: true\n\nslow-count']);
  assert.ok(fk.posts.every(({ headers }) => headers.authorization === 'Bearer test-token-not-secret'));
  assert.match(stdout, /\{"n":1\}\n\{"n":2\}\n[^]*Remove company 101\?[^]*\{"removed":101\}\n[^]*job-1/);
  assert.equal(stderr, 'half?way\n');
});

test('the browser example has the parts its test replaces and uses', () => {
  const html = example('html');
  for (const part of [/^<!doctype html>/i, /"besh-client": "[^"]+"/g, /data-endpoint="[^"]+"/g, /id="token"/g, /id="run"/g, /id="output"/g,
    /id="script"[^>]* value="company --remove 101"/g, /window\.confirm\(/g]) {
    assert.equal(html.match(part)?.length, 1, String(part));
  }
  assert.match(html, /\.textContent/);
  assert.doesNotMatch(html, /innerHTML|insertAdjacentHTML|document\.write/);
});
