// Tests for besh.mjs, each driving the program as a child process against a fake server. Run in this folder: npm ci && node --test
// The protocol, the file guards and the URL rules are besh-client's, and so are their tests: client/test.
// With BESH_URL set, the program also runs against that server (the demo host).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { answer, fake, loadFixtures } from '../../client/test/support.mjs';

const here = fileURLToPath(new URL('.', import.meta.url));
const REAL = process.env.BESH_URL;
const T = { timeout: 30_000 };
const MiB = 1024 * 1024;
const TOKEN = 'test-token-not-secret';

const END = { type: 'end', status: 0, vars: {} };
const ends = () => answer(200, [END]);
const missing = (...items) => answer(428, [{ missing: items }]);
const confirmItem = { kind: 'confirm', name: 'purge', prompt: 'purge?', token: 'tok' };
const variableItem = { kind: 'variable', name: 'dir' };
const fileItem = (name) => ({ kind: 'file', name, upload: '<upload-url>' });
const fileEvent = (name) => ({ type: 'file', name, download: '<download-url>' });
const lines = (...events) => events.map((e) => `${JSON.stringify(e)}\n`).join('');
/** Holds the response open for a while: what is typed meanwhile is typed ahead. */
const slow = () => answer(200, (async function* () { yield ''; await wait(600); yield lines(END); })());
const held = (sent = '') => answer(200, (async function* () { yield sent; await new Promise(() => {}); })());

/** Starts the program with a fake server that gives `exchanges`, in a new folder that holds `files`. */
async function start(t, exchanges, { args = [], env = {}, files = {}, download, endpoint } = {}) {
  const fk = await fake(exchanges, download);
  const dir = await mkdtemp(join(tmpdir(), 'besh-'));
  for (const [name, text] of Object.entries(files)) await writeFile(join(dir, name), text);
  const child = spawn(process.execPath, [join(here, 'besh.mjs'), ...args, ...(endpoint === undefined ? [fk.url] : endpoint)],
    { cwd: dir, env: { ...process.env, BESH_URL: '', BESH_TOKEN: TOKEN, ...env }, stdio: ['pipe', 'pipe', 'pipe'] });
  const exited = new Promise((r) => child.on('close', r));
  t.after(async () => { child.kill('SIGKILL'); await exited; await fk.close(); await rm(dir, { recursive: true, force: true }); });
  let out = '', err = '', seen = 0;
  child.stdout.setEncoding('utf8').on('data', (d) => { out += d; });
  child.stderr.setEncoding('utf8').on('data', (d) => { err += d; });
  child.stdin.on('error', () => {}); // the program may exit before it reads its input
  return {
    fk,
    type: (text) => child.stdin.write(text),
    interrupt: () => child.kill('SIGINT'),
    /** Waits until stderr shows `pattern` after what an earlier call found. */
    async sees(pattern) {
      for (const deadline = Date.now() + 15_000; ; await wait(10)) {
        const m = pattern.exec(err.slice(seen));
        if (m) { seen += m.index + m[0].length; return; }
        assert.ok(Date.now() < deadline && child.exitCode === null, `${pattern} is not in ${JSON.stringify(err.slice(seen).slice(-2000))}`);
      }
    },
    posted: async (n) => { for (let i = 0; i < 1000 && fk.posts.length < n; i++) await wait(10); assert.equal(fk.posts.length, n); },
    /** Ends the input, waits for the exit and gives what is left. */
    async end() {
      child.stdin.end();
      const code = await exited;
      const names = (await readdir(dir)).sort();
      return {
        code, out, err, bodies: fk.posts.map(({ body }) => body),
        folder: Object.fromEntries(await Promise.all(names.map(async (name) => [name, await readFile(join(dir, name), 'utf8')]))),
      };
    },
  };
}
/** Types `input` at once and ends it: the lines still run one after the other. */
async function pipe(t, exchanges, input, options) {
  const p = await start(t, exchanges, options);
  p.type(input);
  const r = await p.end();
  assert.deepEqual(p.fk.failures, []);
  return r;
}
const scripts = (bodies) => bodies.map((b) => b.split('\n\n').slice(1).join('\n\n').trim());

describe('arguments', () => {
  test('--help prints usage and exits 0', T, async (t) => {
    const r = await pipe(t, [], '', { args: ['--help'] });
    assert.match(r.out, /usage/);
    assert.equal(r.code, 0);
  });
  test('without an endpoint, or with an unknown flag, nothing runs', T, async (t) => {
    const none = await pipe(t, [], 'x\n', { endpoint: [] });
    assert.deepEqual([none.code, /^usage/.test(none.err)], [2, true]);
    const flag = await pipe(t, [], 'x\n', { args: ['--set', 'errexit other'] });
    assert.deepEqual([flag.code, flag.err], [2, 'besh: --set takes errexit, nounset, pipefail\n']);
  });
  test('--max-bytes that is not a number above 0 ends at the start', T, async (t) => {
    for (const args of [['--max-bytes', '-5'], ['--max-bytes', '0'], ['--max-bytes', 'x'], ['--max-bytes', '']]) {
      const r = await pipe(t, [], 'x\n', { args });
      assert.deepEqual([r.code, r.err], [2, 'besh: --max-bytes takes a number above 0\n'], args[1]);
    }
    const last = await start(t, [], { endpoint: ['http://127.0.0.1:9/besh', '--max-bytes'] }); // without a value
    assert.equal((await last.end()).code, 2);
  });
  test('a malformed BESH_TOKEN is refused with a fixed message that omits the value', T, async (t) => {
    for (const bad of ['sekrit\nX: y', 'sekrit\u20ac']) {
      const r = await pipe(t, [], 'x\n', { env: { BESH_TOKEN: bad } });
      assert.notEqual(r.code, 0);
      assert.ok(!r.err.includes('sekrit') && /BESH_TOKEN/.test(r.err), r.err);
    }
  });
  test('sends Render: text by default, the token, and vars back', T, async (t) => {
    const p = await start(t, [answer(200, [{ ...END, vars: { a: 1 } }]), answer(200, [{ ...END, vars: { b: 2 } }]), ends()]);
    p.type('x\ny\nz\n');
    const r = await p.end();
    // `a` was unset by the second script: replaced, not merged
    assert.deepEqual(r.bodies, ['Render: text\n\nx', 'Var: a=1\nRender: text\n\ny', 'Var: b=2\nRender: text\n\nz']);
    for (const { headers } of p.fk.posts) assert.equal(headers.authorization, `Bearer ${TOKEN}`);
    assert.equal(r.code, 0);
  });
  test('--raw and --set change the request', T, async (t) => {
    const r = await pipe(t, [ends()], 'x\n', { args: ['--raw', '--set', 'errexit pipefail'] });
    assert.deepEqual(r.bodies, ['Set: errexit pipefail\n\nx']);
  });
  test('--max-bytes caps an upload and a download', T, async (t) => {
    const r = await pipe(t, [missing(fileItem('a')), answer(200, [fileEvent('o'), END])], 'cat @a\nusers > @o\n',
      { args: ['--max-bytes', '10'], files: { a: 'x'.repeat(11) }, download: 'x'.repeat(11) });
    assert.match(r.err, /besh: upload of "a" failed: it is larger than the limit\n/);
    assert.match(r.err, /besh: refused to write "o": it is larger than the limit\n/);
    assert.deepEqual(Object.keys(r.folder), ['a']);
  });
});

describe('output', () => {
  test('prints out and err, ignores unknown event types', T, async (t) => {
    const r = await pipe(t, [answer(200, [{ type: 'weird', x: 1 }, { type: 'out', record: { line: 'hi' } }, { type: 'out', record: { n: 1 } },
      { type: 'out', record: { line: 'a', n: 1 } }, { type: 'err', message: 'warn' }, { type: 'ping' }, { ...END, status: 3 }])], 'x\n');
    assert.equal(r.out, 'hi\n{"n":1}\n{"line":"a","n":1}\n');
    assert.equal(r.err, 'besh> warn\nbesh> ');
  });
  test('a stream without end is cut off, may have run, and keeps the old vars', T, async (t) => {
    const r = await pipe(t, [answer(200, [{ ...END, vars: { keep: 1 } }]), answer(200, [{ type: 'out', record: { line: 'a' } }]), ends()], 'x\ny\nz\n');
    assert.match(r.err, /besh: response cut off \(.+\); any results are partial\nbesh: the script may have run: check before you run it again\n/);
    assert.match(r.bodies[2], /^Var: keep=1$/m);
  });
  test('a script that ends in & prints the id of its job, cleaned', T, async (t) => {
    const r = await pipe(t, [answer(200, [{ type: 'detached', id: 'job-1' }, END]), answer(200, [{ type: 'detached', id: '\u001b[2Jj\nbesh> fake' }, END])], 'x &\ny &\n');
    assert.deepEqual(r.bodies, ['Render: text\n\nx &', 'Render: text\n\ny &']);
    assert.match(r.err, /^besh> besh: runs in the background as job-1\nbesh> besh: runs in the background as [^\n\u001b]*j besh> fake\nbesh> $/);
    assert.equal(r.out, '');
  });
  test('a refusal shows its position and when to retry; only a 5xx may have run', T, async (t) => {
    const r = await pipe(t, [answer(400, [{ error: 'e', where: 'script', line: 2, column: 5 }]), answer(400, [{ error: 'e', where: 'elsewhere', line: 1, column: 1 }]),
      answer(429, [{ error: 'busy' }], { 'Retry-After': '7' }), answer(500)], 'a\nb\nc\nd\n');
    assert.equal(r.err, 'besh> besh: HTTP 400: e (script 2:5)\nbesh> besh: HTTP 400: e (? 1:1)\nbesh> besh: HTTP 429: busy, retry after 7s\n'
      + 'besh> besh: HTTP 500: error\nbesh: the script may have run: check before you run it again\nbesh> ');
  });
  test('a variable the server rejects stops the run and is forgotten; the others stay as they are', T, async (t) => {
    const r = await pipe(t, [answer(200, ['{"type":"end","status":0,"vars":{"good":9007199254740993,"bad":2,"fine":1.0}}']),
      answer(400, [{ error: 'e', where: 'header', line: 2, column: 1 }]), ends()], 'x\ny\nz\n', { args: ['--raw'] });
    // `y` is not sent again without it
    assert.deepEqual(r.bodies.slice(1), ['Var: good=9007199254740993\nVar: bad=2\nVar: fine=1.0\n\ny', 'Var: good=9007199254740993\nVar: fine=1.0\n\nz']);
    assert.match(r.err, /HTTP 400: e \(header 2:1\)\nbesh: server rejected Var bad and it was forgotten; run the script again if you do not need it\n/);
  });
  test('every server-supplied sink is cleaned', T, async (t) => {
    const ESC = '\u001b]0;PWNED\u0007\u001b[2J\u009b31m\u202e';
    const HOSTILE = { toString: 1 };
    const exchanges = [
      answer(400, [{ error: `e${ESC}\nbesh> fake`, where: ESC, line: ESC, column: ESC }]),
      answer(400, [{ error: HOSTILE, where: HOSTILE, line: 1, column: 1 }]),
      answer(200, [{ type: 'out', record: { line: ESC } }, { type: 'out', record: { k: ESC, [ESC]: 1 } }, { type: 'err', message: ESC }, END]),
      answer(200, [{ type: 'out', record: HOSTILE }, { type: 'out', record: { line: HOSTILE } }, END]),
      answer(200, [{ type: 'err', message: HOSTILE }, END]),
      answer(200, [`{"type":"out",${ESC}`]),
      answer(200, [{ ...END, vars: { [ESC]: 1, ok: ESC }, extra: ESC }]),
      answer(200, [{ type: 'file', name: ESC, download: `http://169.254.169.254/${ESC}` }, END]),
      missing({ kind: 'file', name: ESC, upload: 'http://h.example/' }),
      missing({ kind: 'variable', name: ESC }),
      missing({ kind: ESC, name: ESC }),
      missing({ ...confirmItem, token: ESC }),
      missing({ ...confirmItem, prompt: `${ESC}\nbesh> rm -rf` }),
    ];
    const p = await start(t, exchanges);
    for (let i = 0; i < exchanges.length; i++) p.type(`x${i}\n`);
    const r = await p.end();
    assert.equal(r.bodies.length, exchanges.length);
    for (const text of [r.out, r.err]) assert.doesNotMatch(text, /[\u0000-\u0008\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/);
    assert.doesNotMatch(r.err, /^besh> (fake|rm)/m); // in a notice or a prompt, server text does not start a line like the client's own prompt
    assert.ok(!r.err.includes('169.254'), r.err);
    assert.match(r.err, /^besh> besh: server asks: .*PWNED.* besh> rm -rf \[y\/N\] /m);
    assert.equal(r.code, 0);
  });
  test('a non-object error body does not end the REPL', T, async (t) => {
    const all = [400, 428, 503].flatMap((status) => ['null', '[]', '1', '"x"', 'true'].map((body) => answer(status, [body])));
    const r = await pipe(t, [...all, ends()], 'x\n'.repeat(all.length + 1));
    assert.equal(r.bodies.length, all.length + 1);
    assert.equal(r.err.match(/besh: HTTP (400|428|503): /g).length, all.length);
    assert.equal(r.code, 0);
  });
  test('an unexpected error gives a fixed message and a non-zero exit', T, async (t) => {
    const child = spawn(process.execPath, ['--input-type=module', '-e', `import { BeshClient } from 'besh-client';
      import { main } from './besh.mjs';
      BeshClient.prototype.run = async () => { throw new TypeError('SERVER-TEXT'); };
      process.exitCode = await main(['http://127.0.0.1:9/b'], {});`], { cwd: here, stdio: ['pipe', 'pipe', 'pipe'] });
    t.after(() => child.kill());
    let err = '';
    child.stderr.on('data', (d) => { err += d; });
    child.stdin.write('x\n');
    assert.equal(await new Promise((r) => child.on('close', r)), 1);
    assert.equal(err, 'besh> besh: internal error\n');
  });
});

describe('files', () => {
  for (const [name, exchanges, files, typed, saves] of [
    ['02-missing-file', 2, { 'users.csv': 'name,role\n' }],
    ['04-confirm', 3, { 'old.csv': 'name,role\n' }, [/Delete every listed user\? \[y\/N\] /, 'y\n']],
    ['03-missing-var', 2, {}, [/value for \$limit \(JSON or text\): /, '1\n']],
    ['09-download', 1, {}, undefined, { 'out.json': 'hello\n' }],
  ]) {
    test(`the program sends the requests of ${name}`, T, async (t) => {
      const all = loadFixtures().get(name).slice(0, exchanges);
      const { body } = all[0].req, set = body.find((l) => l.startsWith('Set: '));
      const p = await start(t, all, { args: ['--raw', ...(set ? ['--set', set.slice(5)] : [])], files, download: 'hello\n' });
      await p.sees(/besh> /);
      p.type(`${body.slice(body.indexOf('') + 1).join('\n')}\n`);
      if (typed) { await p.sees(typed[0]); p.type(typed[1]); }
      await p.sees(/besh> /);
      const r = await p.end();
      assert.deepEqual([p.fk.failures, r.bodies.length], [[], exchanges]);
      assert.deepEqual(p.fk.stage, [...Object.values(files).map((text) => `PUT ${text}`), ...(saves ? ['GET '] : [])]);
      assert.deepEqual(r.folder, { ...files, ...saves });
      assert.equal(/besh: wrote \.\/out\.json\n/.test(r.err), !!saves);
      assert.ok(!(r.out + r.err).includes('/stage/')); // the URLs are secrets
    });
  }
  test('files the user did not type are refused, and nothing is sent or written', T, async (t) => {
    const p = await start(t, [missing(fileItem('.env')), answer(200, [fileEvent('other'), END])], { files: { '.env': 'x' } });
    p.type('cat @a > @.env\nusers > @o\n');
    const r = await p.end();
    assert.match(r.err, /besh: upload of "\.env" failed: the script does not name it as an input\n/);
    assert.match(r.err, /besh: refused to write "other": the script does not name it as a target\n/);
    assert.deepEqual([p.fk.stage, r.folder], [[], { '.env': 'x' }]);
  });
  test('an existing file is not overwritten unless the user confirms', T, async (t) => {
    for (const [typed, content] of [['y', 'NEW\n'], ['YES', 'NEW\n'], ['n', 'OLD\n'], ['', 'OLD\n'], ['yep', 'OLD\n']]) {
      const p = await start(t, [answer(200, [fileEvent('./o'), END])], { files: { o: 'OLD\n' }, download: 'NEW\n' });
      p.type('users > @./o\n');
      await p.sees(/besh: \.\/o exists\. Overwrite\? \[y\/N\] /);
      p.type(`${typed}\n`);
      await p.sees(content === 'NEW\n' ? /besh: wrote \.\/o\n/ : /besh: refused to write "\.\/o": it exists already\n/);
      assert.deepEqual((await p.end()).folder, { o: content });
    }
  });
  test('a file saved before the answer breaks off is reported', T, async (t) => {
    const r = await pipe(t, [answer(200, [fileEvent('o')])], 'users > @o\n', { download: 'x' });
    assert.match(r.err, /besh: wrote o\nbesh: response cut off/);
    assert.deepEqual(r.folder, { o: 'x' });
  });
});

describe('prompts', () => {
  test('EOF at a variable prompt stops: no repost, nounset holds', T, async (t) => {
    const r = await pipe(t, [missing(variableItem)], 'rm -r /data/$dir\n', { args: ['--set', 'nounset'] });
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /value for \$dir \(JSON or text\): besh: input ended before the variable was provided\nbesh> $/);
  });
  test('an empty line is an empty value; JSON is JSON and the rest is text', T, async (t) => {
    for (const [typed, sent] of [['', '""'], ['[1]', '[1]'], ['a b', '"a b"'], ['1e400', '"1e400"']]) {
      const p = await start(t, [missing(variableItem), ends()], { args: ['--raw'] });
      p.type('x\n');
      await p.sees(/JSON or text\): /);
      p.type(`${typed}\n`);
      await p.sees(/besh> /);
      assert.equal((await p.end()).bodies[1], `Var: dir=${sent}\n\nx`);
    }
  });
  test('JSON of any depth typed at a variable prompt does not end the program', T, async (t) => {
    const arrays = (n) => '['.repeat(n) + ']'.repeat(n);
    const objects = (n) => `${'{"a":'.repeat(n)}1${'}'.repeat(n)}`;
    // 1000 levels are the most the package sends as JSON; the longest ones fill the 64 KiB a line may have
    for (const [typed, isJson] of [[arrays(1000), true], [arrays(1001), false], [arrays(5000), false], [arrays(32 * 1024), false],
      [objects(1000), true], [objects(1001), false], [objects(10_922), false]]) {
      const p = await start(t, [missing(variableItem), ends(), ends()], { args: ['--raw'] });
      p.type('x\n');
      await p.sees(/JSON or text\): /);
      p.type(`${typed}\n`);
      await p.sees(/besh> /);
      p.type('next\n');
      await p.sees(/besh> /);
      const r = await p.end();
      assert.ok(r.bodies[1] === `Var: dir=${isJson ? typed : JSON.stringify(typed)}\n\nx`, `${typed.length} characters: ${r.bodies[1].slice(0, 40)}`);
      assert.deepEqual([r.bodies.length, r.code], [3, 0]);
    }
  });
  test('EOF at a confirm prompt declines', T, async (t) => {
    const r = await pipe(t, [missing(confirmItem)], 'purge\n');
    assert.equal(r.bodies.length, 1);
    assert.equal(r.err, 'besh> besh: server asks: purge? [y/N] besh> ');
  });
  test('every confirm prompt is asked, and one no declines all', T, async (t) => {
    for (const second of ['y', 'n']) {
      const p = await start(t, [missing(confirmItem, { ...confirmItem, prompt: 'drop?' }), ends()]);
      p.type('purge\n');
      await p.sees(/besh: server asks: purge\? \[y\/N\] /);
      p.type('y\n');
      await p.sees(/besh: server asks: drop\? \[y\/N\] /);
      p.type(`${second}\n`);
      await p.sees(/besh> /);
      const { bodies } = await p.end();
      assert.deepEqual(bodies.slice(1), second === 'y' ? ['Render: text\nConfirm: tok\n\npurge'] : []);
    }
  });
  test('a server that keeps asking is given up on', T, async (t) => {
    const p = await start(t, Array.from({ length: 6 }, () => missing(confirmItem)));
    p.type('purge\n');
    for (let i = 0; i < 4; i++) { await p.sees(/\[y\/N\] /); p.type('y\n'); }
    await p.sees(/besh: too many resolve rounds\n/);
    assert.equal((await p.end()).bodies.length, 5);
  });
});

describe('Ctrl-C', () => {
  test('closes the connection and says that the script may have run; the next script runs', T, async (t) => {
    const p = await start(t, [held(lines({ type: 'err', message: 'working' })), ends()]);
    p.type('slow\n');
    await p.sees(/working\n/);
    p.interrupt();
    await p.sees(/besh: the script may have run: check before you run it again\nbesh> /);
    assert.equal(await p.fk.closed, true);
    p.type('next\n');
    await p.sees(/besh> /);
    const r = await p.end();
    assert.deepEqual([scripts(r.bodies), r.code], [['slow', 'next'], 0]);
  });
  test('at a prompt sends nothing, and the next line is a script, not the answer', T, async (t) => {
    for (const [exchange, prompt] of [[missing(confirmItem), /\[y\/N\] /], [missing(variableItem), /JSON or text\): /],
      [answer(200, [fileEvent('o'), END]), /Overwrite\? \[y\/N\] /]]) {
      const p = await start(t, [exchange, ends()], { files: { o: 'OLD' }, download: 'NEW' });
      p.type('first > @o\n');
      await p.sees(prompt);
      p.interrupt();
      await p.sees(/besh> /);
      p.type('y\n');
      await p.sees(/besh> /);
      const r = await p.end();
      assert.deepEqual([scripts(r.bodies), r.folder], [['first > @o', 'y'], { o: 'OLD' }]);
      assert.ok(!/input ended/.test(r.err), r.err);
    }
  });
});

describe('typed-ahead input is drained before a prompt', () => {
  test('a typed-ahead y does not answer the overwrite prompt', T, async (t) => {
    const r = await pipe(t, [answer(200, [fileEvent('./o'), END])], 'users > @./o\ny\n', { files: { o: 'OLD\n' }, download: 'NEW\n' });
    assert.deepEqual(r.folder, { o: 'OLD\n' });
    assert.match(r.err, /discarded 1 line of typed-ahead input\nbesh: \.\/o exists/);
  });
  test('nor the variable prompt', T, async (t) => {
    const r = await pipe(t, [missing(variableItem)], 'rm $dir\n/\n');
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /discarded 1 line/);
  });
  test('a pasted purge then y posts no Confirm header', T, async (t) => {
    const r = await pipe(t, [missing(confirmItem)], 'purge\ny\n');
    assert.equal(r.bodies.length, 1);
    assert.ok(!r.bodies.some((b) => b.includes('Confirm:')));
    assert.match(r.err, /discarded 1 line/);
  });
  test('the queue is bounded and the drop is reported', T, async (t) => {
    const r = await pipe(t, [missing(confirmItem)], `purge\n${'y\n'.repeat(1500)}`);
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /discarded 1500 lines/);
  });
});

describe('the typed-ahead cap', () => {
  const BIG = 'x'.repeat(70 * 1024);
  /** Types `input` while the first command runs, and waits for `pattern` and the prompt after it. */
  async function paste(t, input, pattern) {
    const p = await start(t, [slow(), slow()]);
    p.type('first\n');
    await p.posted(1);
    p.type(input);
    await p.sees(pattern);
    await p.sees(/besh> /);
    return p;
  }
  test('1,500 pasted lines during a slow command run nothing and are reported', T, async (t) => {
    const p = await paste(t, Array.from({ length: 1500 }, (_, i) => `cmd${i}\n`).join(''), /besh: discarded 1500 lines of typed-ahead input/);
    assert.equal((await p.end()).bodies.length, 1);
  });
  test('the cap counts bytes: multi-byte lines under 1,000 lines still overflow', T, async (t) => {
    const p = await paste(t, `${'\u20ac'.repeat(400)}\n`.repeat(900), /discarded \d+ lines of typed-ahead input/);
    assert.equal((await p.end()).bodies.length, 1);
  });
  test('a 2 MiB paste without a newline is discarded, not run', T, async (t) => {
    const p = await start(t, [slow()]);
    p.type('first\n');
    await p.posted(1);
    p.type('a'.repeat(2 * MiB));
    await wait(800);
    const r = await p.end();
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /discarded 1 line of typed-ahead input/);
  });
  test('command running: setup, 70 KB, after-big runs only the first', T, async (t) => {
    const p = await paste(t, `setup\n${BIG}\nafter-big\n`, /discarded 3 lines/);
    assert.deepEqual(scripts((await p.end()).bodies), ['first']);
  });
  test('idle prompt: one, 70 KB, three runs nothing after the big line', T, async (t) => {
    const p = await start(t, [slow(), slow()]);
    await p.sees(/besh> /);
    p.type(`one\n${BIG}\nthree\n`);
    await wait(1500);
    const r = await p.end();
    assert.ok(!scripts(r.bodies).includes('three'), JSON.stringify(scripts(r.bodies)));
    assert.match(r.err, /discarded/);
  });
  test('variable prompt: a 70 KB line and the next line answer nothing', T, async (t) => {
    const p = await start(t, [missing(variableItem), ends()]);
    p.type('rm $dir\n');
    await p.sees(/JSON or text\): /);
    p.type(`${BIG}\nrm-everything\n`);
    await wait(1500);
    const r = await p.end();
    assert.equal(r.bodies.length, 1, r.bodies.join('|').slice(0, 300));
    assert.ok(!r.bodies.some((b) => b.includes('rm-everything')));
  });
  test('typing after the discard message is accepted again', T, async (t) => {
    const p = await paste(t, `${BIG}\n`, /discarded 1 line/);
    p.type('fresh\n');
    await p.sees(/besh> /);
    assert.deepEqual(scripts((await p.end()).bodies), ['first', 'fresh']);
  });
  test('lines queued before EOF still run', T, async (t) => {
    const r = await pipe(t, [slow(), slow()], 'a\nb\n');
    assert.deepEqual(scripts(r.bodies), ['a', 'b']);
  });
});

test('the one dependency is besh-client, from the npm registry', async () => {
  const read = async (name) => JSON.parse(await readFile(join(here, name), 'utf8'));
  assert.deepEqual(Object.keys((await read('package.json')).dependencies), ['besh-client']);
  const { '': _, ...packages } = (await read('package-lock.json')).packages;
  assert.deepEqual(Object.keys(packages), ['node_modules/besh-client']);
  const { resolved, integrity } = packages['node_modules/besh-client'];
  assert.match(resolved, /^https:\/\/registry\.npmjs\.org\/besh-client\//);
  assert.match(integrity, /^sha512-/);
});

test('against a real server: a script, an upload, a download, a background job and a confirmation', { ...T, skip: REAL ? false : 'BESH_URL is not set' }, async (t) => {
  const CSV = 'name,role\nzoë,admin\nyan,viewer\n'; // not the demo's own users
  const p = await start(t, [], { env: { BESH_URL: REAL }, endpoint: [], files: { 'users.csv': CSV } });
  await p.sees(/besh> /);
  for (const script of ['users | head -n 1', 'cat @./users.csv | t2r --csv --header', 'cat @./users.csv | t2r --csv --header > @./out.json']) {
    p.type(`${script}\n`);
    await p.sees(/besh> /);
  }
  p.type('time users | head -n 1 &\n');
  await p.sees(/besh> /);
  p.type('company --remove 101\n');
  await p.sees(/besh: server asks: Remove company 101\? \[y\/N\] /);
  p.type('y\n');
  await p.sees(/besh> /);
  const r = await p.end();
  assert.equal(r.err, 'besh> besh> besh> besh: wrote ./out.json\nbesh> besh: runs in the background as job-1\nbesh> besh: server asks: Remove company 101? [y/N] besh> ');
  assert.match(r.out, /^name +role\nalice +admin\n[^]*zoë +admin\nyan +viewer\n[^]*101\n$/);
  assert.equal(r.code, 0);
  assert.deepEqual(r.folder, { 'users.csv': CSV, 'out.json': '{"name":"zoë","role":"admin"}\n{"name":"yan","role":"viewer"}\n' });
  const denied = await pipe(t, [], 'users\n', { env: { BESH_URL: REAL, BESH_TOKEN: 'wrong' }, endpoint: [] });
  assert.match(denied.err, /besh: HTTP 401: authentication required\n/);
});
