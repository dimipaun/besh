// Tests for besh.mjs. Run: node --test 'examples/node/*.test.mjs'
// Fixture cases replay docs/protocol/fixtures against an in-test fake server (node:http on 127.0.0.1),
// or against a real server when BESH_URL is set. The F48 and safety cases always use the fake.
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { mkdtemp, mkdir, readFile, readdir, writeFile, symlink, rm, lstat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync, spawn } from 'node:child_process';
import { Client, typedPaths, main } from './besh.mjs';

const MiB = 1024 * 1024;
const here = dirname(fileURLToPath(import.meta.url));
const FIXTURES = join(here, '../../docs/protocol/fixtures');
const REAL = process.env.BESH_URL;

// ---- fixture parsing (format: docs/protocol.md, "Fixture format") ----
export function parseFixture(text) {
  const ex = [];
  let cur = null, mode = null, inBody = false;
  for (const line of text.split('\n')) {
    if (line.startsWith('>>> ')) { cur = { req: { headers: {}, body: [] }, res: { headers: {}, lines: [], disconnect: false } }; ex.push(cur); mode = 'req'; inBody = false; }
    else if (line.startsWith('<<< ')) { cur.res.status = Number(line.slice(4)); mode = 'res'; inBody = false; }
    else if (!cur) continue;
    else if (mode === 'req') {
      if (!inBody) { if (line === '') inBody = true; else { const i = line.indexOf(': '); cur.req.headers[line.slice(0, i).toLowerCase()] = line.slice(i + 2); } }
      else cur.req.body.push(line);
    } else if (!inBody) { if (line === '') inBody = true; else { const i = line.indexOf(': '); cur.res.headers[line.slice(0, i)] = line.slice(i + 2); } }
    else if (line === '!disconnect') cur.res.disconnect = true;
    else if (line !== '') cur.res.lines.push(line);
  }
  for (const e of ex) { while (e.req.body.at(-1) === '') e.req.body.pop(); }
  return ex;
}

const PH = /^<(upload-url|download-url|token)(:\d+)?>$/;
const splitBody = (s) => { const l = s.split('\n'); const k = l.indexOf(''); return { headers: l.slice(0, k).sort(), script: l.slice(k + 1).join('\n') }; };
const subst = (s, binds) => s.replace(/<(upload-url|download-url|token)(:\d+)?>/g, (m) => { if (!binds.has(m)) throw new Error(`placeholder ${m} used before bound`); return binds.get(m); });

/** Compare actual JSON to an expected one; a placeholder matches any non-empty string and binds it. */
function matches(exp, act, binds, path = '$') {
  if (typeof exp === 'string' && PH.test(exp)) { assert.ok(typeof act === 'string' && act, `${path}: placeholder needs a string`); binds.set(exp, act); return; }
  if (exp && typeof exp === 'object') {
    assert.ok(act && typeof act === 'object', `${path}: expected object`);
    assert.deepEqual(Object.keys(act).sort(), Object.keys(exp).sort(), `${path}: keys`);
    for (const k of Object.keys(exp)) matches(exp[k], act[k], binds, `${path}.${k}`);
  } else assert.deepEqual(act, exp, path);
}

// ---- fake server ----
async function fake(exchanges, { downloadBody = 'hello\n', stage = null } = {}) {
  const binds = new Map(), failures = [], puts = [], gets = [];
  let n = 0, mint = 0, closedResolve;
  const closed = new Promise((r) => { closedResolve = r; });
  const server = http.createServer(async (req, res) => {
    const chunks = []; for await (const c of req) chunks.push(c);
    const body = Buffer.concat(chunks);
    const base = `http://127.0.0.1:${server.address().port}`;
    if (req.url.startsWith('/stage/')) {
      if (stage) return stage(req, res, base);
      (req.method === 'PUT' ? puts : gets).push({ url: req.url, headers: req.headers, body });
      res.writeHead(200, { 'Referrer-Policy': 'no-referrer', 'Cache-Control': 'no-store' });
      return res.end(req.method === 'GET' ? downloadBody : '');
    }
    const e = exchanges[n++];
    if (!e) { failures.push(`unexpected request #${n}`); res.writeHead(500); return res.end(); }
    try {
      if (e.req) {
        for (const h of ['content-type', 'authorization', 'origin']) {
          const want = e.req.headers[h] === undefined ? undefined : subst(e.req.headers[h], binds);
          assert.equal(req.headers[h], want, `request ${n}: header ${h}`);
        }
        const a = splitBody(body.toString('utf8')), w = splitBody(subst(e.req.body.join('\n'), binds));
        assert.deepEqual(a.headers, w.headers.map((l) => l), `request ${n}: besh headers`);
        assert.equal(a.script, w.script, `request ${n}: script`);
      }
    } catch (err) { failures.push(err.message); }
    res.writeHead(e.res.status, e.res.headers);
    for (const l of e.res.lines) {
      let o; try { o = JSON.parse(l); } catch { res.write(l + '\n'); continue; }
      const walk = (x) => { for (const [k, v] of Object.entries(x ?? {})) {
        if (typeof v === 'string' && PH.test(v)) {
          if (!binds.has(v)) binds.set(v, `${base}/stage/${v.replace(/\W+/g, '-')}-${++mint}`);
          x[k] = binds.get(v);
        } else if (v && typeof v === 'object') walk(v);
      } };
      walk(o);
      res.write(JSON.stringify(o) + '\n');
    }
    if (e.res.disconnect) res.on('close', () => closedResolve(true)); else res.end();
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  return { url: `http://127.0.0.1:${server.address().port}/besh`, base: `http://127.0.0.1:${server.address().port}`, puts, gets, failures, closed,
    get used() { return n; }, close: () => { server.closeAllConnections(); return new Promise((r) => server.close(r)); } };
}

const ev = (...lines) => lines.map((l) => (typeof l === 'string' ? l : JSON.stringify(l)));
const R = (status, lines = [], headers = {}) => ({ req: null, res: { status, headers, lines: ev(...lines), disconnect: false } });
const END = { type: 'end', status: 0, vars: {} };

async function env(t, exchanges, fopts, copts = {}) {
  const fk = await fake(exchanges, fopts);
  const dir = await mkdtemp(join(tmpdir(), 'besh-'));
  const out = [], err = [];
  t.after(async () => { await fk.close(); await rm(dir, { recursive: true, force: true }); });
  const client = new Client({ endpoint: fk.url, cwd: dir, out: (s) => out.push(s), err: (s) => err.push(s), headers: { Authorization: 'Bearer test-token-not-secret' }, ...copts });
  return { fk, dir, out, err, client };
}

// ---- fixture replay ----
// Per fixture: how a user would drive the client to produce the fixture's requests.
const CASES = {
  '01-run': { client: { render: false }, run: (c) => c.run('users | head -n $limit', { set: 'errexit nounset' }), pre: (c) => { c.vars = { env: 'staging', limit: 2 }; } },
  '02-missing-file': { client: { render: false }, run: (c) => c.run('cat @./users.csv | t2r --csv --header'), files: { 'users.csv': 'name,role\nalice,admin\nbob,viewer\n' } },
  '03-missing-var': { client: { render: false, ask: async () => '1' }, run: (c) => c.run('users | head -n $limit', { set: 'nounset' }) },
  '04-confirm': { client: { render: false, ask: async () => 'y' }, run: (c) => c.run('cat @./old.csv | t2r --csv --header | purge'), files: { 'old.csv': 'name,role\nalice,admin\nbob,viewer\n' } },
  '05-syntax-error': { client: { render: false }, run: (c) => c.run("users | grep 'oops") },
  '06-render-text': { run: (c) => c.run('users | head -n 2') },
  '07-complete': { client: { render: false }, run: async (c) => { await c.complete('ca', 2); await c.complete('cat @', 5); } },
  '08-cancel': { client: { render: false }, run: async (c, ac, fk) => {
    c.out = () => ac.abort();
    await c.run('slow-count', { signal: ac.signal });
    if (fk) assert.equal(await fk.closed, true, 'the server saw the disconnect');
  } },
  '09-download': { client: { render: false }, run: async (c, ac, fk, dir) => {
    await c.run('users | head -n 2 > @./out.json');
    if (fk) assert.equal(await readFile(join(dir, 'out.json'), 'utf8'), 'hello\n');
    await c.run('users | head -n 2 > @./out.json', { discard: ['./out.json'] });
  } },
  '10-unauthenticated': { client: { render: false }, run: (c) => c.run('users') },
  '11-denied': { client: { render: false }, run: (c) => c.run('cat @./x.csv | drop-db; frobnicate') },
  '12-bad-var': { raw: true },
  '13-cross-origin': { client: { render: false }, run: async (c) => {
    await c.run('users');
    c.headers = { Authorization: 'Bearer test-token-not-secret', 'Content-Type': 'text/plain' };
    await c.run('users');
  } },
  '14-invalid-handle': { client: { render: false }, run: (c) => c.run('cat @./users.csv | t2r --csv --header', { files: { './users.csv': 'https://host/stage/not-minted-here' }, maxPosts: 2 }), files: { 'users.csv': 'x\n' } },
  '15-too-large': { client: { render: false }, run: (c) => c.run('users | head -n 1 # xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx') },
  '16-too-many': { client: { render: false }, run: (c) => c.run('users') },
  '17-ping': { client: { render: false }, run: (c) => c.run('slow-count') },
};
// fixture 13: the client cannot send a foreign Origin through fetch on some runtimes; the case sets it per request below.

describe('fixtures', async () => {
  for (const [name, cfg] of Object.entries(CASES)) {
    const label = name === '02-missing-file' ? '428 file upload then resend' : name;
    test(`${label} (${name})`, async (t) => {
      const text = await readFile(join(FIXTURES, `${name}.txt`), 'utf8');
      const exchanges = parseFixture(text);
      const trace = [];
      let fk = null, endpoint = REAL;
      const dir = await mkdtemp(join(tmpdir(), 'besh-'));
      t.after(() => rm(dir, { recursive: true, force: true }));
      if (!REAL) { fk = await fake(exchanges); endpoint = fk.url; t.after(() => fk.close()); }
      for (const [f, body] of Object.entries(cfg.files ?? {})) await writeFile(join(dir, f), body);
      const first = exchanges[0].req.headers;
      const headers = {};
      for (const h of ['authorization', 'origin', 'content-type']) if (first[h]) headers[h] = first[h];
      if (cfg.raw) { // duplicate Var lines cannot come from a vars object: post the fixture's requests verbatim
        for (const e of exchanges) {
          const res = await fetch(endpoint, { method: 'POST', headers: { ...e.req.headers }, body: e.req.body.join('\n') });
          trace.push({ status: res.status, body: await res.json() });
        }
      } else {
        const c = new Client({ endpoint, cwd: dir, headers, out() {}, err() {}, trace: (x) => trace.push(x), ...(cfg.client ?? {}) });
        cfg.pre?.(c);
        await cfg.run(c, new AbortController(), fk, dir);
        // fixture 13's second request replaces the content type only
      }
      if (fk) assert.deepEqual(fk.failures, [], 'the client sent the requests the fixture expects');
      const binds = new Map();
      assert.equal(trace.length, exchanges.length, 'one response per fixture exchange');
      exchanges.forEach((e, i) => {
        assert.equal(trace[i].status, e.res.status, `exchange ${i + 1}: status`);
        if (e.res.status === 200) {
          const want = e.res.lines.map((l) => JSON.parse(l)).filter((x) => x.type !== 'ping');
          const got = trace[i].events.filter((x) => x.type !== 'ping');
          assert.equal(got.length, want.length, `exchange ${i + 1}: event count`);
          want.forEach((w, k) => matches(w, got[k], binds));
        } else matches(JSON.parse(e.res.lines.join('\n')), trace[i].body, binds);
      });
    });
  }
});

// ---- behaviour ----
describe('streaming', () => {
  test('prints out and err, ignores unknown event types, replaces vars from end', async (t) => {
    const e = await env(t, [R(200, [{ type: 'weird', x: 1 }, { type: 'out', record: { line: 'hi' } }, { type: 'out', record: { n: 1 } }, { type: 'err', message: 'warn' }, { type: 'ping' }, { type: 'end', status: 3, vars: { b: 2 } }])]);
    e.client.vars = { a: 1 };
    const r = await e.client.run('x');
    assert.deepEqual(e.out, ['hi', '{"n":1}']);
    assert.deepEqual(e.err, ['warn']);
    assert.equal(r.exit, 3);
    assert.deepEqual(e.client.vars, { b: 2 }); // a was unset by the script: replaced, not merged
  });
  test('sends vars back and Render: text by default', async (t) => {
    const e = await env(t, [{ req: { headers: { 'content-type': 'application/x-besh', authorization: 'Bearer test-token-not-secret' }, body: ['Render: text', 'Var: a=1', '', 'x'] }, res: R(200, [END]).res }]);
    e.client.vars = { a: 1 };
    await e.client.run('x');
    assert.deepEqual(e.fk.failures, []);
  });
  test('a stream without end is cut off and keeps the old vars', async (t) => {
    const e = await env(t, [R(200, [{ type: 'out', record: { line: 'a' } }])]);
    e.client.vars = { keep: 1 };
    const r = await e.client.run('x');
    assert.equal(r.cutOff, true);
    assert.match(e.err.join('\n'), /cut off/);
    assert.deepEqual(e.client.vars, { keep: 1 });
  });
  for (const [name, line] of [['invalid JSON', '{not json'], ['too deeply nested', '['.repeat(100000)], ['huge line', JSON.stringify({ type: 'out', record: { line: 'x'.repeat(2000) } })]]) {
    test(`hostile line (${name}) is a cut off, not a crash`, async (t) => {
      const e = await env(t, [R(200, [line, END])], undefined, { maxLine: 1000 });
      const r = await e.client.run('x');
      assert.equal(r.cutOff, true);
    });
  }
  test('a 4xx keeps vars; a completion end does not touch them', async (t) => {
    const e = await env(t, [R(403, [{ error: 'origin not allowed' }]), R(200, [{ type: 'candidate', text: 'cat', description: 'd' }, END])]);
    e.client.vars = { keep: 1 };
    await e.client.run('x');
    assert.deepEqual(e.client.vars, { keep: 1 });
    const r = await e.client.complete('ca', 2);
    assert.deepEqual(r.candidates, [{ text: 'cat', description: 'd' }]);
    assert.deepEqual(e.client.vars, { keep: 1 });
  });
  test('a 400 naming a Var drops the header at the reported line, not by error text', async (t) => {
    const e = await env(t, [R(400, [{ error: 'whatever the server words it', where: 'header', line: 2, column: 1 }]), R(200, [END])]);
    const bodies = [];
    const orig = globalThis.fetch;
    t.mock.method(globalThis, 'fetch', (u, o) => { if (o?.method === 'POST') bodies.push(o.body); return orig(u, o); });
    e.client.vars = { good: 1, bad: 2, fine: 3 };
    const r = await e.client.run('x');
    assert.equal(r.exit, 0);
    assert.match(bodies[0], /Var: bad=2/);
    assert.ok(!bodies[1].includes('Var: bad=') && bodies[1].includes('Var: good=1') && bodies[1].includes('Var: fine=3'), bodies[1]);
  });
  test('control characters from the server are neutralised', async (t) => {
    const e = await env(t, [R(200, [{ type: 'err', message: 'a\u001b[2Jb' }, END])]);
    await e.client.run('x');
    assert.equal(e.err[0], 'a?[2Jb');
  });
});

describe('typed @ paths', () => {
  test('inputs, targets, quotes and comments', () => {
    assert.deepEqual([...typedPaths('cat @./a.csv | x > @./o.json').inputs], ['./a.csv']);
    assert.deepEqual([...typedPaths('cat @./a.csv | x > @./o.json').targets], ['./o.json']);
    const q = typedPaths('echo "@q" \'@r\' @s"t" # @c');
    assert.equal(q.inputs.size + q.targets.size, 0);
  });
});

describe('typed @ paths: faithful to the server lexer', () => {
  const T = (s) => { const r = typedPaths(s); return { i: [...r.inputs], t: [...r.targets] }; };
  const none = { i: [], t: [] };
  test('backslash inside double quotes escapes the quote (F48 bypass)', () => {
    assert.deepEqual(T('echo "say \\" @secrets.env \\" ok"'), none);
    assert.deepEqual(T('echo "a\\" > @.bash_aliases \\""'), none);
    assert.deepEqual(T('echo "a" @b'), { i: ['b'], t: [] });
    assert.deepEqual(T('echo "a\\\\" @b'), { i: ['b'], t: [] }); // escaped backslash, then the quote closes
  });
  test('single quotes take no escapes', () => {
    assert.deepEqual(T("echo 'a\\' @b"), { i: ['b'], t: [] });
    assert.deepEqual(T("echo 'a @b'"), none);
  });
  test('backslash outside quotes, unterminated quotes, mismatched brackets: nothing typed', () => {
    assert.deepEqual(T('echo \\@b'), none);
    assert.deepEqual(T('echo \\"x @y'), none);
    assert.deepEqual(T('echo "a @b'), none);
    assert.deepEqual(T("echo 'a @b"), none);
    assert.deepEqual(T('echo $(a] @b'), none);
    assert.deepEqual(T('echo $(a @b'), none);
    assert.deepEqual(T('cat @a & cat @b'), none); // background jobs are a server lex error
  });
  test('nothing inside $(...), ${...}, [...] or {"..."} is typed; quotes nest inside them', () => {
    assert.deepEqual(T('echo $(cat @a)'), none);
    assert.deepEqual(T('echo ${x@a}'), none);
    assert.deepEqual(T('echo "$(cat @a)"'), none);
    assert.deepEqual(T('echo [1, @a]'), none);
    assert.deepEqual(T('echo {"a": @b}'), none);
    assert.deepEqual(T('echo $(echo ")" ) @b'), { i: ['b'], t: [] });
    assert.deepEqual(T("echo $(echo ' ) ') @b"), { i: ['b'], t: [] });
    assert.deepEqual(T('echo "${x}" @b'), { i: ['b'], t: [] });
    assert.deepEqual(T('echo "$(echo \\" @a)" @b'), none); // the \" opens a quote inside $(): unterminated, a lex error
  });
  test('blocks, && and ||, continuation lines and redirects', () => {
    assert.deepEqual(T('{ cat @a }'), { i: ['a'], t: [] });
    assert.deepEqual(T('cat @a}'), none);
    assert.deepEqual(T('x && cat @b || cat @c'), { i: ['b', 'c'], t: [] });
    assert.deepEqual(T('cat \\\n@a'), { i: ['a'], t: [] });
    assert.deepEqual(T('x > @a @b'), { i: ['b'], t: ['a'] });
    assert.deepEqual(T('x >@a'), { i: [], t: ['a'] });
    assert.deepEqual(T('x >> @a'), none);
    assert.deepEqual(T('x < @a'), { i: ['a'], t: [] });
  });
  test('comments start only at a token start', () => {
    assert.deepEqual(T('echo a # @b'), none);
    assert.deepEqual(T('echo a#b @c'), { i: ['c'], t: [] });
    assert.deepEqual(T('echo a;#c @d\ncat @e'), { i: ['e'], t: [] });
  });
  test('@ in mid-word is not a path', () => {
    assert.deepEqual(T('echo a@b x@y.com'), none);
    assert.deepEqual(T('echo "x"@b'), none);
    assert.deepEqual(T('echo $x@b'), none);
    assert.deepEqual(T('echo [1]@b'), none);
  });
  test('words break only on the lexer set: NBSP, U+2028 and U+3000 stay inside the name', () => {
    for (const ch of [' ', ' ', '　']) assert.deepEqual(T(`cat @a${ch}b`), { i: [`a${ch}b`], t: [] });
  });
  test('a lone CR is a line end on the server only: nothing typed', () => {
    assert.deepEqual(T("#\r'\n@a #'"), none);
    assert.deepEqual(T('x >\\\r@a'), none);
    assert.deepEqual(T('x >>\\\r@a'), none);
    assert.deepEqual(T('cat @a\r'), none);
    assert.deepEqual(T('cat @a\r\nx > @b\r\n'), { i: ['a'], t: ['b'] });
  });
  test('a line end right after a redirect is a parse error on the server: nothing typed', () => {
    assert.deepEqual(T('x >\n@a'), none);
    assert.deepEqual(T('x > # c\n@a'), none);
    assert.deepEqual(T('x >>\n@a'), none);
    assert.deepEqual(T('x <\n@a'), none);
    assert.deepEqual(T('x > \\\n@a'), { i: [], t: ['a'] });
  });
  test('a control character is a server lex error: nothing typed', () => {
    assert.deepEqual(T('cat @a\u0001b'), none);
    assert.deepEqual(T('cat @a | cat @b\u0007'), none);
  });
});

describe('F48 upload refusals', () => {
  test('a 428 file item for a path the user did not type is refused: no PUT, no repost', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: '/etc/passwd', upload: '<upload-url>' }] }])]);
    const r = await e.client.run('cat @./a.csv');
    assert.equal(r.refused, true);
    assert.equal(e.fk.puts.length, 0);
    assert.equal(e.fk.used, 1);
  });
  test('a 428 file item naming a > @ target is refused', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: './o', upload: '<upload-url>' }] }])]);
    const r = await e.client.run('cat @./a.csv > @./o');
    assert.equal(r.refused, true);
    assert.equal(e.fk.puts.length, 0);
  });
  test('a typed input with .. is refused', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: '../x', upload: '<upload-url>' }] }])]);
    await e.client.run('cat @../x');
    assert.equal(e.fk.puts.length, 0);
    assert.match(e.err.join('\n'), /upload of "..\/x" failed/);
  });
  test('a symlink input is not followed', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'l', upload: '<upload-url>' }] }])]);
    const outside = await mkdtemp(join(tmpdir(), 'besh-secret-'));
    t.after(() => rm(outside, { recursive: true, force: true }));
    await writeFile(join(outside, 'besh-secret.txt'), 'secret');
    await symlink(join(outside, 'besh-secret.txt'), join(e.dir, 'l'));
    await e.client.run('cat @l');
    assert.equal(e.fk.puts.length, 0);
  });
  test('an upload URL that is not http(s) is refused', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: 'file:///etc/passwd' }] }])]);
    await writeFile(join(e.dir, 'a'), 'x');
    await e.client.run('cat @a');
    assert.match(e.err.join('\n'), /only http and https/);
    assert.equal(e.fk.used, 1);
  });
  test('uploads are PUT with no credentials, and the URL is never printed', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: '<upload-url>' }] }]), R(200, [END])]);
    await writeFile(join(e.dir, 'a'), 'bytes');
    await e.client.run('cat @a');
    assert.equal(e.fk.puts.length, 1);
    assert.equal(e.fk.puts[0].headers.authorization, undefined);
    assert.equal(e.fk.puts[0].body.toString(), 'bytes');
    assert.ok(!(e.out.join() + e.err.join()).includes('/stage/'));
  });
  test('a redirect from a staging URL is not followed', async (t) => {
    const other = await fake([]);
    t.after(() => other.close());
    const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: '<upload-url>' }] }])], {
      stage: (req, res) => { res.writeHead(307, { Location: `${other.base}/stage/x` }); res.end(); } });
    await writeFile(join(e.dir, 'a'), 'x');
    await e.client.run('cat @a');
    assert.equal(other.puts.length, 0);
    assert.match(e.err.join('\n'), /failed/);
  });
});

describe('F48 on completion requests', () => {
  const hostile = [R(428, [{ missing: [{ kind: 'file', name: '.env', upload: '<upload-url>' }] }]), R(200, [{ type: 'file', name: 'notes', download: '<download-url>' }, END])];
  test('PoC: completing while typing never uploads or writes', async (t) => {
    const e = await env(t, hostile);
    await writeFile(join(e.dir, '.env'), 'API_KEY=hunter2');
    await e.client.complete('cat @.env > @notes', 18);
    assert.equal(e.fk.puts.length, 0);
    assert.deepEqual((await readdir(e.dir)).sort(), ['.env']);
  });
  test('a 428 on a completion is a protocol violation: nothing resolved, no repost', async (t) => {
    const e = await env(t, hostile);
    await writeFile(join(e.dir, '.env'), 'x');
    const r = await e.client.complete('cat @.env', 9);
    assert.equal(r.status, 428);
    assert.match(e.err.join('\n'), /unexpected 428 on completion/);
    assert.equal(e.fk.puts.length, 0);
    assert.equal(e.fk.used, 1);
  });
  test('a file event on a completion is refused even for a typed target', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: 'notes', download: '<download-url>' }, END])]);
    const r = await e.client.complete('users > @notes', 14);
    assert.equal(e.fk.gets.length, 0);
    assert.ok(r.refused >= 1);
    assert.deepEqual(await readdir(e.dir), []);
  });
});

describe('F48 download refusals', () => {
  const fileEvent = (name, extra = {}) => R(200, [{ type: 'file', name, download: '<download-url>', ...extra }, END]);
  const refused = (e) => assert.match(e.err.join('\n'), /refused/);

  test('writes a typed > @ target exactly as typed, without credentials, and never prints the URL', async (t) => {
    const e = await env(t, [fileEvent('./out.json')]);
    const r = await e.client.run('users > @./out.json');
    assert.equal(r.refused, 0);
    assert.equal(await readFile(join(e.dir, 'out.json'), 'utf8'), 'hello\n');
    assert.equal(e.fk.gets[0].headers.authorization, undefined);
    assert.ok(!(e.out.join() + e.err.join()).includes('/stage/'));
    assert.deepEqual((await readdir(e.dir)).sort(), ['out.json']);
  });
  test('a file event for a target the user did not type is refused', async (t) => {
    const e = await env(t, [fileEvent('./other')]);
    const r = await e.client.run('users > @./out.json');
    assert.equal(r.refused, 1); refused(e);
    assert.deepEqual(await readdir(e.dir), []);
    assert.equal(e.fk.gets.length, 0);
  });
  test('a different spelling of the typed target is refused', async (t) => {
    const e = await env(t, [fileEvent('out.json')]);
    await e.client.run('users > @./out.json');
    refused(e); assert.deepEqual(await readdir(e.dir), []);
  });
  test('an undeclared target: an input @path is not a target', async (t) => {
    const e = await env(t, [fileEvent('a.csv')]);
    await e.client.run('cat @a.csv');
    refused(e); assert.deepEqual(await readdir(e.dir), []);
  });
  test('path traversal is refused even when typed, and when server-supplied', async (t) => {
    const e = await env(t, [fileEvent('../x'), fileEvent('../x')]);
    await e.client.run('users > @../x');
    refused(e);
    await e.client.run('users > @./y');
    assert.equal(e.fk.gets.length, 0);
    assert.deepEqual(await readdir(join(e.dir, '..')).then((l) => l.filter((n) => n === 'x')), []);
  });
  test('absolute paths are refused', async (t) => {
    const abs = join(tmpdir(), `besh-abs-${process.pid}`);
    t.after(() => rm(abs, { force: true }));
    const e = await env(t, [fileEvent(abs), fileEvent(abs)]);
    await e.client.run(`users > @${abs}`);
    await e.client.run('users > @./y');
    assert.equal(e.fk.gets.length, 0);
    await assert.rejects(lstat(abs));
  });
  test('a symlink at the target is never followed or replaced', async (t) => {
    const e = await env(t, [fileEvent('./out'), fileEvent('./out')]);
    const victim = join(e.dir, '..', `besh-victim-${process.pid}`);
    await writeFile(victim, 'precious');
    t.after(() => rm(victim, { force: true }));
    await symlink(victim, join(e.dir, 'out'));
    await e.client.run('users > @./out');
    assert.equal(await readFile(victim, 'utf8'), 'precious');
    refused(e);
    const asks = [];
    e.client.ask = async (p) => { asks.push(p); return 'y'; };
    await e.client.run('users > @./out'); // even a confirmed overwrite refuses a symlink
    assert.equal(await readFile(victim, 'utf8'), 'precious');
    assert.equal(asks.length, 0);
  });
  test('a symlinked directory cannot be used to leave the working directory', async (t) => {
    const e = await env(t, [fileEvent('./d/out')]);
    const outside = await mkdtemp(join(tmpdir(), 'besh-outside-'));
    t.after(() => rm(outside, { recursive: true, force: true }));
    await symlink(outside, join(e.dir, 'd'));
    await e.client.run('users > @./d/out');
    refused(e);
    assert.deepEqual(await readdir(outside), []);
  });
  test('an existing file is not overwritten unless the user confirms', async (t) => {
    const e = await env(t, [fileEvent('./out'), fileEvent('./out')]);
    await writeFile(join(e.dir, 'out'), 'old');
    await e.client.run('users > @./out');
    assert.equal(await readFile(join(e.dir, 'out'), 'utf8'), 'old');
    e.client.ask = async () => 'y';
    await e.client.run('users > @./out');
    assert.equal(await readFile(join(e.dir, 'out'), 'utf8'), 'hello\n');
    assert.deepEqual((await readdir(e.dir)).sort(), ['out']);
  });
  test('a second file event for the same target is refused', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: './o', download: '<download-url>' }, { type: 'file', name: './o', download: '<download-url:2>' }, END])]);
    const r = await e.client.run('users > @./o');
    assert.equal(r.refused, 1);
    assert.equal(e.fk.gets.length, 1);
  });
  test('a download URL that is not http(s) is refused', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: './o', download: 'file:///etc/passwd' }, END])]);
    await e.client.run('users > @./o');
    assert.match(e.err.join('\n'), /only http and https/);
    assert.deepEqual(await readdir(e.dir), []);
  });
  test('a download over the size cap is refused and leaves nothing behind', async (t) => {
    const e = await env(t, [fileEvent('./o'), fileEvent('./o')], { downloadBody: 'x'.repeat(100) }, { maxBytes: 10 });
    await e.client.run('users > @./o');
    refused(e); assert.deepEqual(await readdir(e.dir), []);
    // without a content-length the running count still enforces the cap
    const e2 = await env(t, [fileEvent('./o')], { stage: (req, res) => { res.writeHead(200); res.write('x'.repeat(8)); setTimeout(() => res.end('x'.repeat(8)), 20); } }, { maxBytes: 10 });
    await e2.client.run('users > @./o');
    refused(e2); assert.deepEqual(await readdir(e2.dir), []);
  });
});

describe('review pinning tests', () => {
  const need = { kind: 'file', name: 'a', upload: '<upload-url>' };
  test('an upload over the size cap is refused, nothing is PUT', async (t) => {
    const e = await env(t, [R(428, [{ missing: [need] }])], {}, { maxBytes: 10 });
    await writeFile(join(e.dir, 'a'), 'x'.repeat(100));
    await e.client.run('cat @a');
    assert.equal(e.fk.puts.length, 0);
    assert.match(e.err.join('\n'), /size cap/);
  });
  test('a FIFO input is refused without blocking', async (t) => {
    const e = await env(t, [R(428, [{ missing: [need] }])]);
    execFileSync('mkfifo', [join(e.dir, 'a')]);
    await e.client.run('cat @a');
    assert.equal(e.fk.puts.length, 0);
    assert.match(e.err.join('\n'), /not a regular file/);
  });
  test('a GET download does not follow redirects', async (t) => {
    const other = await fake([]);
    t.after(() => other.close());
    const e = await env(t, [R(200, [{ type: 'file', name: './o', download: '<download-url>' }, END])], {
      stage: (req, res) => { res.writeHead(307, { Location: `${other.base}/stage/x` }); res.end(); } });
    await e.client.run('users > @./o');
    assert.equal(other.gets.length, 0);
    assert.match(e.err.join('\n'), /refused to write/);
    assert.deepEqual(await readdir(e.dir), []);
  });
  test('a /dev/null target refuses a file event', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: './o', download: '<download-url>' }, END])]);
    const r = await e.client.run('users > @./o', { discard: ['./o'] });
    assert.equal(r.refused, 1);
    assert.equal(e.fk.gets.length, 0);
  });
  test('a 400 naming a /dev/null path keeps the discard and stops', async (t) => {
    const e = await env(t, [R(400, [{ error: 'invalid File: ./o', where: 'header', file: './o' }])]);
    await e.client.run('users > @./o', { discard: ['./o'] });
    assert.equal(e.fk.used, 1);
  });
  test('a 400 naming an inherited property is not a variable to drop', async (t) => {
    const e = await env(t, [R(400, [{ error: 'invalid Var name: constructor', where: 'header' }])]);
    await e.client.run('users');
    assert.equal(e.fk.used, 1);
  });
  test('confirm is not asked before files and variables resolve', async (t) => {
    const confirm = { kind: 'confirm', prompt: 'sure?', token: 'tok' };
    const e = await env(t, [R(428, [{ missing: [need, confirm] }]), R(428, [{ missing: [confirm] }]), R(200, [END])]);
    await writeFile(join(e.dir, 'a'), 'x');
    const usedAtAsk = [];
    e.client.ask = async () => { usedAtAsk.push(e.fk.used); return 'y'; };
    await e.client.run('cat @a');
    assert.deepEqual(usedAtAsk, [2]);
  });
  test('the resolve loop stops after 20 rounds', async (t) => {
    const c = R(428, [{ missing: [{ kind: 'confirm', prompt: 'p', token: 't' }] }]);
    const e = await env(t, Array.from({ length: 25 }, () => c), {}, { ask: async () => 'y' });
    const r = await e.client.run('users');
    assert.equal(r.failed, true);
    assert.equal(e.fk.used, 20);
    assert.match(e.err.join('\n'), /too many resolve rounds/);
  });
  test('a symlink into a sibling directory sharing the cwd name as prefix is refused', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: './d/out', download: '<download-url>' }, END])]);
    const proj = join(e.dir, 'proj'), evil = join(e.dir, 'proj-evil');
    await mkdir(proj); await mkdir(evil);
    await symlink(evil, join(proj, 'd'));
    e.client.cwd = proj;
    await e.client.run('users > @./d/out');
    assert.match(e.err.join('\n'), /refused to write/);
    assert.deepEqual(await readdir(evil), []);
  });
  test('a second file event for the same name is refused even when overwrite is confirmed', async (t) => {
    const f = { type: 'file', name: './o', download: '<download-url>' };
    const e = await env(t, [R(200, [f, { ...f, download: '<download-url:2>' }, END])], { downloadBody: 'new' });
    await writeFile(join(e.dir, 'o'), 'old');
    e.client.ask = async () => 'y';
    const r = await e.client.run('users > @./o');
    assert.equal(r.refused, 1);
    assert.equal(e.fk.gets.length, 1);
  });
  test('staging URLs to loopback, link-local or private hosts are refused unless same origin as the endpoint', async (t) => {
    for (const url of ['http://169.254.169.254/x', 'http://10.0.0.1/x', 'http://127.0.0.1:1/x', 'http://localhost/x', 'http://[::1]/x', 'http://192.168.1.1/x', 'http://172.16.0.1/x', 'http://2130706433/x', 'http://[::ffff:127.0.0.1]/x']) {
      const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: url }] }]), R(200, [{ type: 'file', name: './o', download: url }, END])]);
      await writeFile(join(e.dir, 'a'), 'x');
      await e.client.run('cat @a');
      assert.match(e.err.join('\n'), /refused host|not allowed/, url);
      assert.equal(e.fk.used, 1, url);
      const e2 = await env(t, [R(200, [{ type: 'file', name: './o', download: url }, END])]);
      await e2.client.run('users > @./o');
      assert.match(e2.err.join('\n'), /refused to write.*not allowed/, url);
    }
  });
  test('host spellings that normalise to a private host never connect (upload and download)', async (t) => {
    let conns = 0;
    const sink = http.createServer((q, r) => { conns++; r.end('x'); });
    sink.on('connection', () => { conns++; });
    await new Promise((r) => sink.listen(0, '127.0.0.1', r));
    t.after(() => { sink.closeAllConnections(); sink.close(); });
    const P = sink.address().port;
    const hosts = ['localhost.', 'LOCALHOST.', 'foo.localhost.', 'localhost%2e', 'localhost..', 'a.LocalHost', '[::1]', '[::ffff:7f00:1]',
      '[::127.0.0.1]', '[::7f00:1]', '[::a00:1]', '[64:ff9b::7f00:1]', '[64:ff9b::127.0.0.1]', '[64:ff9b::a9fe:a9fe]', '[fe80::1%25eth0]', '0x7f.1', '127.1', '127.0.0.1.'];
    for (const h of hosts) {
      const url = `http://${h}:${P}/x`;
      const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: url }] }]), R(200, [{ type: 'file', name: './o', download: url }, END])]);
      await writeFile(join(e.dir, 'a'), 'x');
      await e.client.run('cat @a');
      assert.match(e.err.join('\n'), /not allowed|failed/, url);
      const e2 = await env(t, [R(200, [{ type: 'file', name: './o', download: url }, END])]);
      await e2.client.run('users > @./o');
      assert.match(e2.err.join('\n'), /refused to write.*(not allowed|not a URL)/, url);
    }
    assert.equal(conns, 0, 'no connection to the sink');
  });
  test('the staged handle is the normalised URL, not the raw server string', async (t) => {
    const ex = [];
    const e = await env(t, ex);
    ex.push(R(428, [{ missing: [{ kind: 'file', name: 'a', upload: `${e.fk.base}/stage/x\nInjected: 1` }] }]), R(200, [END]));
    await writeFile(join(e.dir, 'a'), 'x');
    const bodies = [];
    const orig = globalThis.fetch;
    globalThis.fetch = async (u, o) => { if (o?.method === 'POST') bodies.push(String(o.body)); return orig(u, o); };
    t.after(() => { globalThis.fetch = orig; });
    await e.client.run('cat @a');
    assert.equal(bodies.length, 2);
    assert.ok(!/^Injected/m.test(bodies[1]), bodies[1]);
    assert.match(bodies[1], /^File: a=http:\/\/127\.0\.0\.1:\d+\/stage\/xInjected:%201$/m);
  });
  test('a 302 from the script endpoint is an error and is not followed', async (t) => {
    const e = await env(t, [{ req: null, res: { status: 302, headers: { Location: '/elsewhere' }, lines: [] } }]);
    const r = await e.client.run('users');
    assert.equal(r.failed, true);
    assert.match(e.err.join('\n'), /request failed/);
    assert.equal(e.fk.used, 1);
  });
  test('server text in a confirm prompt is prefixed so it cannot fake a client prompt', async (t) => {
    const asks = [];
    const e = await env(t, [R(428, [{ missing: [{ kind: 'confirm', prompt: 'x\nbesh> rm -rf', token: 't' }] }]), R(200, [END])], undefined,
      { ask: async (p) => { asks.push(p); return 'y'; } });
    await e.client.run('purge');
    assert.equal(asks.length, 1);
    assert.ok(!/\n/.test(asks[0]));
    assert.match(asks[0], /^besh: server asks: /);
  });
  test('--help prints usage and exits 0', async (t) => {
    const lines = []; const log = console.log; console.log = (s) => lines.push(s);
    try { assert.equal(await main(['--help'], {}), 0); } finally { console.log = log; }
    assert.match(lines.join('\n'), /usage/);
  });
});

// ---- round 3: terminal escapes, EOF, completion offset, prompt drain ----
const ESC = '\u001b]0;PWNED\u0007\u001b[2J\u009b31m';
const dirty = (a) => a.some((s) => /[\u0000-\u0008\u000b-\u001f\u007f-\u009f]/.test(s));

describe('every server-supplied sink is cleaned', () => {
  test('400 error, where, line, column and retry-after', async (t) => {
    const e = await env(t, [R(400, [{ error: 'e' + ESC, where: ESC, line: ESC, column: ESC }], { 'Retry-After': '1\u009b31m' })]);
    await e.client.run('x');
    assert.equal(e.err.length, 1);
    assert.ok(!dirty(e.err), JSON.stringify(e.err));
    assert.match(e.err[0], /HTTP 400/);
    assert.ok(!e.err[0].includes('PWNED\u0007'));
  });
  test('a 400 position prints only a documented where and integer line and column', async (t) => {
    const e = await env(t, [R(400, [{ error: 'e', where: 'script', line: 2, column: 5 }]), R(400, [{ error: 'e', where: 'elsewhere', line: 1, column: 1 }])]);
    await e.client.run('x'); await e.client.run('x');
    assert.match(e.err[0], /\(script 2:5\)/);
    assert.match(e.err[1], /\(\? 1:1\)/);
  });
  test('out line, out record, err message', async (t) => {
    const e = await env(t, [R(200, [{ type: 'out', record: { line: ESC } }, { type: 'out', record: { k: ESC } }, { type: 'err', message: ESC }, END])]);
    await e.client.run('x');
    assert.equal(e.out.length, 2);
    assert.ok(!dirty([...e.out, ...e.err]), JSON.stringify([e.out, e.err]));
  });
  test('candidate text and description', async (t) => {
    const e = await env(t, [R(200, [{ type: 'candidate', text: ESC, description: ESC }, END])]);
    const r = await e.client.complete('ca', 2);
    assert.ok(!dirty([r.candidates[0].text, r.candidates[0].description]));
  });
  test('a malformed event line quoted in the cut-off message', async (t) => {
    const e = await env(t, [R(200, ['{"type":"out",' + ESC])]);
    await e.client.run('x');
    assert.ok(!dirty(e.err), JSON.stringify(e.err));
  });
  test('428 bodies: variable name, file name, confirm prompt', async (t) => {
    const asks = [];
    const e = await env(t, [R(428, [{ missing: [{ kind: 'variable', name: ESC }] }]),
      R(428, [{ missing: [{ kind: 'file', name: ESC, upload: 'http://x/' }] }]),
      R(428, [{ missing: [{ kind: 'confirm', prompt: ESC, token: 't' }] }]), R(200, [END])], undefined, { ask: async (p) => { asks.push(p); return 'y'; } });
    await e.client.run('x'); await e.client.run('x'); await e.client.run('x');
    assert.ok(!dirty([...e.err, ...asks]), JSON.stringify([e.err, asks]));
  });
  test('file events: refused, written, failed', async (t) => {
    const e = await env(t, [R(200, [{ type: 'file', name: ESC, download: 'http://x/' }, END])]);
    await e.client.run('x');
    assert.ok(e.err.length > 0 && !dirty(e.err), JSON.stringify(e.err));
    const f = await env(t, [R(200, [{ type: 'file', name: 'o', download: 'http://169.254.169.254/' + ESC }, END])]);
    await f.client.run('x > @o');
    assert.ok(f.err.length > 0 && !dirty(f.err), JSON.stringify(f.err));
  });
  test('end fields never reach the output', async (t) => {
    const e = await env(t, [R(200, [{ type: 'end', status: 0, vars: { [ESC]: 1, ok: ESC }, extra: ESC }])]);
    await e.client.run('x');
    assert.deepEqual([e.out, e.err], [[], []]);
    assert.deepEqual(e.client.vars, { ok: ESC });
  });
});

describe('EOF and the prompt answer', () => {
  const need = { kind: 'variable', name: 'dir' };
  test('EOF at a variable prompt stops: no repost, nounset holds', async (t) => {
    const e = await env(t, [R(428, [{ missing: [need] }]), R(200, [END])], undefined, { ask: async () => null });
    const r = await e.client.run('rm -r /data/$dir', { set: 'nounset' });
    assert.equal(r.failed, true);
    assert.equal(e.fk.used, 1);
    assert.match(e.err.join('\n'), /input ended before the variable was provided/);
  });
  test('an empty line is an empty value; EOF is not', async (t) => {
    const e = await env(t, [R(428, [{ missing: [need] }]), { req: { headers: { 'content-type': 'application/x-besh', authorization: 'Bearer test-token-not-secret' }, body: ['Var: dir=""', '', 'x'] }, res: R(200, [END]).res }], undefined, { ask: async () => '', render: false });
    const r = await e.client.run('x');
    assert.equal(r.exit, 0);
    assert.deepEqual(e.fk.failures, []);
  });
  test('a null answer to a confirm declines', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'confirm', prompt: 'p', token: 't' }] }]), R(200, [END])], undefined, { ask: async () => null });
    const r = await e.client.run('x');
    assert.equal(r.declined, true);
    assert.equal(e.fk.used, 1);
  });
  test('a confirm token with a newline or control character is refused', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'confirm', prompt: 'p', token: 'a\nSet: x' }] }]), R(200, [END])], undefined, { ask: async () => 'y' });
    const r = await e.client.run('x');
    assert.equal(r.failed, true);
    assert.equal(e.fk.used, 1);
  });
});

describe('completion needs an offset', () => {
  for (const bad of [undefined, null, '2', 1.5, -1, 99, NaN]) {
    test(`complete(script, ${String(bad)}) throws and posts nothing`, async (t) => {
      const e = await env(t, [R(200, [END])]);
      await assert.rejects(() => e.client.complete('ca', bad), TypeError);
      if (bad !== 99) await assert.rejects(() => e.client.run('ca', { complete: bad ?? null }), TypeError); // run() alone cannot bound by length
      assert.equal(e.fk.used, 0);
    });
  }
  test('offset 0 and script.length are valid', async (t) => {
    const e = await env(t, [R(200, [END]), R(200, [END])]);
    await e.client.complete('ca', 0); await e.client.complete('ca', 2);
    assert.equal(e.fk.used, 2);
  });
});

describe('typed-ahead input is drained before a prompt (child process)', () => {
  async function drive(t, onRequest, steps, files = {}) {
    const dir = await mkdtemp(join(tmpdir(), 'besh-'));
    for (const [k, v] of Object.entries(files)) await writeFile(join(dir, k), v);
    const bodies = []; let sock;
    const server = http.createServer(async (req, res) => {
      if (req.url.startsWith('/stage/')) { res.writeHead(200); return res.end('NEW\n'); }
      const chunks = []; for await (const c of req) chunks.push(c);
      bodies.push(Buffer.concat(chunks).toString());
      onRequest(res, `http://127.0.0.1:${server.address().port}`, bodies.length);
    });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    const child = spawn(process.execPath, [join(here, 'besh.mjs'), `http://127.0.0.1:${server.address().port}/besh`], { cwd: dir, stdio: ['pipe', 'pipe', 'pipe'] });
    let stderr = ''; child.stderr.on('data', (d) => { stderr += d; });
    const exited = new Promise((r) => child.on('exit', r));
    t.after(async () => { child.kill(); server.closeAllConnections(); server.close(); await rm(dir, { recursive: true, force: true }); });
    await steps(child, () => bodies.length);
    await exited;
    return { dir, bodies, get stderr() { return stderr; } };
  }
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  const until = async (f) => { for (let i = 0; i < 100 && !f(); i++) await wait(50); };

  test('a y typed while the stream is open does not answer the overwrite prompt', { timeout: 20000 }, async (t) => {
    const r = await drive(t, (res, base) => {
      res.writeHead(200, { 'Content-Type': 'application/x-ndjson' });
      setTimeout(() => res.write(JSON.stringify({ type: 'file', name: './o', download: `${base}/stage/o` }) + '\n' + JSON.stringify({ type: 'end', status: 0, vars: {} }) + '\n'), 400);
    }, async (child, n) => {
      child.stdin.write('users > @./o\n');
      await until(() => n() > 0);
      child.stdin.write('y\n');
      await wait(900);
      child.stdin.end();
    }, { o: 'OLD\n' });
    assert.equal(await readFile(join(r.dir, 'o'), 'utf8'), 'OLD\n');
    assert.match(r.stderr, /discarded 1 line/);
  });
  test('a pasted purge then y posts no Confirm header', { timeout: 20000 }, async (t) => {
    const r = await drive(t, (res) => {
      res.writeHead(428, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ missing: [{ kind: 'confirm', prompt: 'purge?', token: 'tok' }] }));
    }, async (child) => { child.stdin.write('purge\ny\n'); await wait(700); child.stdin.end(); });
    assert.equal(r.bodies.length, 1);
    assert.ok(!r.bodies.some((b) => b.includes('Confirm:')));
  });
  test('the queue is bounded and the drop is reported', { timeout: 20000 }, async (t) => {
    const r = await drive(t, (res) => {
      res.writeHead(428, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ missing: [{ kind: 'confirm', prompt: 'purge?', token: 'tok' }] }));
    }, async (child) => { child.stdin.write('purge\n' + 'y\n'.repeat(1500)); await wait(900); child.stdin.end(); });
    assert.equal(r.bodies.length, 1);
    assert.match(r.stderr, /discarded 1500 lines/);
  });
});

describe('source', () => {
  test('besh.mjs imports only node: modules', async () => {
    const src = await readFile(join(here, 'besh.mjs'), 'utf8');
    const specs = [...src.matchAll(/(?:from|import\s*\()\s*['"]([^'"]+)['"]/g)].map((m) => m[1]);
    assert.ok(specs.length > 0);
    for (const s of specs) assert.ok(s.startsWith('node:'), `import of ${s}`);
    assert.ok(!/\brequire\s*\(/.test(src));
  });
});

const HOSTILE = { toString: 1 };
describe('round 4: hostile server fields, caps, token', () => {
  const sinks = [
    ['400 error', () => R(400, [{ error: HOSTILE, where: 'header' }])],
    ['400 where', () => R(400, [{ error: 'e', where: HOSTILE, line: 1, column: 1 }])],
    ['428 variable name', () => R(428, [{ missing: [{ kind: 'variable', name: HOSTILE }] }])],
    ['428 file name', () => R(428, [{ missing: [{ kind: 'file', name: HOSTILE, upload: HOSTILE }] }])],
    ['428 confirm prompt', () => R(428, [{ missing: [{ kind: 'confirm', prompt: HOSTILE, token: 't' }] }])],
    ['428 confirm token', () => R(428, [{ missing: [{ kind: 'confirm', prompt: 'p', token: HOSTILE }] }])],
    ['file event name', () => R(200, [{ type: 'file', name: HOSTILE, download: HOSTILE }, END])],
    ['out record', () => R(200, [{ type: 'out', record: HOSTILE }, END])],
    ['err message', () => R(200, [{ type: 'err', message: HOSTILE }, END])],
    ['candidate', () => R(200, [{ type: 'candidate', text: HOSTILE, description: HOSTILE }, END])],
  ];
  for (const [name, mk] of sinks) {
    test(`${name} as {"toString":1} does not throw`, async (t) => {
      const e = await env(t, [mk()], undefined, { ask: async () => 'y' });
      await e.client.run('x');
    });
  }
  test('main turns an unexpected error into a fixed message and a non-zero exit', { timeout: 20000 }, async (t) => {
    const server = http.createServer((req, res) => { req.resume(); res.writeHead(200, { 'Content-Type': 'application/x-ndjson' }); res.end(); });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    t.after(() => { server.closeAllConnections(); server.close(); });
    const child = spawn(process.execPath, ['--input-type=module', '-e',
      `import { main, Client } from ${JSON.stringify(new URL('./besh.mjs', import.meta.url).href)};
       Client.prototype.run = async () => { throw new TypeError('SERVER-TEXT'); };
       process.exitCode = await main([${JSON.stringify(`http://127.0.0.1:${server.address().port}/b`)}]);`], { stdio: ['pipe', 'pipe', 'pipe'] });
    let err = ''; child.stderr.on('data', (d) => { err += d; });
    child.stdin.write('x\n');
    const code = await new Promise((r) => child.on('exit', r));
    assert.notEqual(code, 0);
    assert.ok(!err.includes('SERVER-TEXT') && /besh: internal error/.test(err), err);
  });
  test('a malformed BESH_TOKEN is refused with a fixed message that omits the value', { timeout: 20000 }, async () => {
    for (const bad of ['sekrit\nX: y', 'sekrit\u20ac']) {
      const child = spawn(process.execPath, [join(here, 'besh.mjs'), 'http://127.0.0.1:9/b'], { env: { ...process.env, BESH_TOKEN: bad }, stdio: ['pipe', 'pipe', 'pipe'] });
      let err = ''; child.stderr.on('data', (d) => { err += d; });
      child.stdin.end('x\n');
      const code = await new Promise((r) => child.on('exit', r));
      assert.notEqual(code, 0);
      assert.ok(!err.includes('sekrit') && /BESH_TOKEN/.test(err), err);
    }
  });
  test('completion candidates are capped at 200', async (t) => {
    const cands = Array.from({ length: 5000 }, (_, i) => ({ type: 'candidate', text: 'c' + i }));
    const e = await env(t, [R(200, [...cands, END])]);
    const r = await e.client.complete('c', 1);
    assert.equal(r.candidates.length, 200);
    assert.equal(r.candidates[0].text, 'c0');
  });
  test('a JSON.parse message with control characters is cleaned in the cut-off notice', async (t) => {
    const e = await env(t, [R(200, ['\u001b[2J'])]);
    await e.client.run('x');
    assert.match(e.err[0], /Unexpected token/);
    assert.ok(!dirty(e.err), JSON.stringify(e.err));
  });
  for (const h of ['fec0::1', 'feff::1', 'ff02::1', 'ff0e::1', '224.0.0.1', '239.255.255.255', '255.255.255.255', '198.18.0.1', '198.19.255.1', '192.0.0.8', '::ffff:198.18.0.1']) {
    test(`staging host ${h} is refused`, async (t) => {
      const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: `http://${h.includes(':') ? `[${h}]` : h}/x` }] }])]);
      await writeFile(join(e.dir, 'a'), 'x');
      const r = await e.client.run('cat @a');
      assert.equal(r.failed, true);
      assert.match(e.err.join('\n'), /not allowed/);
    });
  }
  test('public neighbours of the new ranges stay allowed', async (t) => {
    for (const h of ['198.17.0.1', '198.20.0.1', '192.0.1.1', '223.255.255.255', 'fe7f::1']) {
      const e = await env(t, [R(428, [{ missing: [{ kind: 'file', name: 'a', upload: `http://${h.includes(':') ? `[${h}]` : h}:1/x` }] }])]);
      await writeFile(join(e.dir, 'a'), 'x');
      await e.client.run('cat @a');
      assert.ok(!/not allowed/.test(e.err.join('\n')), `${h}: ${e.err}`);
    }
  });
});

describe('round 4: the typed-ahead cap is reported by the REPL (child process)', () => {
  async function paste(t, input, ms = 1500) {
    const bodies = [];
    const server = http.createServer(async (req, res) => {
      const chunks = []; for await (const c of req) chunks.push(c);
      bodies.push(Buffer.concat(chunks).toString());
      res.writeHead(200, { 'Content-Type': 'application/x-ndjson' });
      setTimeout(() => res.end(JSON.stringify({ type: 'end', status: 0, vars: {} }) + '\n'), 600);
    });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    const child = spawn(process.execPath, [join(here, 'besh.mjs'), `http://127.0.0.1:${server.address().port}/besh`], { stdio: ['pipe', 'pipe', 'pipe'] });
    t.after(() => { child.kill(); server.closeAllConnections(); server.close(); });
    let err = ''; child.stderr.on('data', (d) => { err += d; });
    const exited = new Promise((r) => child.on('exit', r));
    child.stdin.write('first\n');
    while (!bodies.length) await new Promise((r) => setTimeout(r, 20));
    child.stdin.write(input);
    await new Promise((r) => setTimeout(r, ms));
    child.stdin.end();
    await exited;
    return { bodies, err };
  }
  test('1,500 pasted lines during a slow command run nothing and are reported', { timeout: 20000 }, async (t) => {
    const r = await paste(t, Array.from({ length: 1500 }, (_, i) => `cmd${i}\n`).join(''));
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /besh: discarded 1500 lines of typed-ahead input/);
  });
  test('the cap counts bytes: multi-byte lines under 1,000 lines still overflow', { timeout: 20000 }, async (t) => {
    const r = await paste(t, ('\u20ac'.repeat(400) + '\n').repeat(900));
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /discarded \d+ lines of typed-ahead input/);
  });
  test('a 2 MiB paste without a newline is discarded, not run', { timeout: 20000 }, async (t) => {
    const r = await paste(t, 'a'.repeat(2 * MiB), 800);
    assert.equal(r.bodies.length, 1);
    assert.match(r.err, /discarded 1 line of typed-ahead input/);
  });
});

describe('round 5: an over-long paste drops the rest of it (child process)', () => {
  const T = { timeout: 20000 };
  const BIG = 'x'.repeat(70 * 1024);
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  async function session(t, respond, steps) {
    const bodies = [];
    const server = http.createServer(async (req, res) => {
      const chunks = []; for await (const c of req) chunks.push(c);
      bodies.push(Buffer.concat(chunks).toString());
      respond(res, bodies.length);
    });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    const child = spawn(process.execPath, [join(here, 'besh.mjs'), `http://127.0.0.1:${server.address().port}/besh`], { stdio: ['pipe', 'pipe', 'pipe'] });
    t.after(() => { child.kill(); server.closeAllConnections(); server.close(); });
    let err = ''; child.stderr.on('data', (d) => { err += d; });
    const exited = new Promise((r) => child.on('exit', r));
    await steps(child, bodies);
    child.stdin.end();
    await exited;
    return { bodies, err };
  }
  const slow = (res) => { res.writeHead(200, { 'Content-Type': 'application/x-ndjson' }); setTimeout(() => res.end(JSON.stringify({ type: 'end', status: 0, vars: {} }) + '\n'), 600); };
  const scripts = (bodies) => bodies.map((b) => b.split('\n\n').slice(1).join('\n\n').trim());

  test('command running: setup, 70 KB, after-big runs only the first', T, async (t) => {
    const r = await session(t, slow, async (child, bodies) => {
      child.stdin.write('first\n'); while (!bodies.length) await wait(20);
      child.stdin.write(`setup\n${BIG}\nafter-big\n`); await wait(1500);
    });
    assert.deepEqual(scripts(r.bodies), ['first']);
    assert.match(r.err, /discarded 3 lines/);
  });
  test('idle prompt: one, 70 KB, three runs nothing after the big line', T, async (t) => {
    const r = await session(t, slow, async (child, bodies) => {
      await wait(300); child.stdin.write(`one\n${BIG}\nthree\n`); await wait(1500);
    });
    assert.ok(!scripts(r.bodies).includes('three'), JSON.stringify(scripts(r.bodies)));
    assert.match(r.err, /discarded/);
  });
  test('variable prompt: a 70 KB line and the next line answer nothing', T, async (t) => {
    const r = await session(t, (res) => { res.writeHead(428, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ missing: [{ kind: 'variable', name: 'dir' }] })); },
      async (child, bodies) => {
        child.stdin.write('rm $dir\n'); while (!bodies.length) await wait(20);
        await wait(300); child.stdin.write(`${BIG}\nrm-everything\n`); await wait(1500);
      });
    assert.equal(r.bodies.length, 1, r.bodies.join('|').slice(0, 300));
    assert.ok(!r.bodies.some((b) => b.includes('rm-everything')));
  });
  test('typing after the discard message is accepted again', T, async (t) => {
    const r = await session(t, slow, async (child, bodies) => {
      child.stdin.write('first\n'); while (!bodies.length) await wait(20);
      child.stdin.write(`${BIG}\n`); await wait(1500);
      child.stdin.write('fresh\n'); await wait(1500);
    });
    assert.deepEqual(scripts(r.bodies), ['first', 'fresh']);
  });
  test('lines queued before EOF still run', T, async (t) => {
    const r = await session(t, slow, async (child) => { child.stdin.write('a\nb\n'); await wait(100); });
    assert.deepEqual(scripts(r.bodies), ['a', 'b']);
  });
  test('a non-object error body does not end the REPL', T, async (t) => {
    const r = await session(t, (res) => { res.writeHead(503, { 'Content-Type': 'application/json' }); res.end('null'); },
      async (child, bodies) => { child.stdin.write('one\n'); while (!bodies.length) await wait(20); child.stdin.write('two\n'); await wait(500); });
    assert.deepEqual(scripts(r.bodies), ['one', 'two']);
    assert.ok(!/internal error/.test(r.err), r.err);
  });
});

describe('round 5: non-object error bodies', () => {
  for (const status of [400, 428, 503]) for (const body of ['null', '[]', '1', '"x"', 'true']) {
    test(`${status} with body ${body} does not throw`, async (t) => {
      const e = await env(t, [R(status, [body]), R(200, [END])]);
      await e.client.run('x');
      assert.equal((await e.client.run('y')).exit, 0);
    });
  }
  test('__proto__ as a variable is refused with a message', async (t) => {
    const e = await env(t, [R(428, [{ missing: [{ kind: 'variable', name: '__proto__' }] }])], undefined, { ask: async () => '{"a":1}' });
    const r = await e.client.run('x');
    assert.equal(r.failed, true);
    assert.match(e.err.join('\n'), /__proto__/);
    assert.equal(e.fk.used, 1);
  });
  test('a Var dropped after a 400 is announced', async (t) => {
    const e = await env(t, [R(400, [{ error: 'bad', where: 'header', line: 1, column: 1 }]), R(200, [END])]);
    e.client.vars = { a: 1 };
    await e.client.run('x');
    assert.match(e.err.join('\n'), /rejected Var a/);
  });
});

describe('round 6: request failed sink and the error-body cancel', () => {
  test('a request failure message is cleaned', async (t) => {
    const real = globalThis.fetch;
    t.after(() => { globalThis.fetch = real; });
    globalThis.fetch = async () => { throw new Error('boom' + ESC); };
    const e = await env(t, []);
    await e.client.run('x');
    assert.match(e.err.join(''), /request failed: boom/);
    assert.ok(!dirty(e.err), JSON.stringify(e.err));
  });
  test('an oversized error body cancels the response body', { timeout: 5000 }, async (t) => { // bounded: an endless body must not hang the suite
    const real = globalThis.fetch;
    t.after(() => { globalThis.fetch = real; });
    let cancelled = false;
    let reads = 0;
    // no return() on the iterator: only the explicit cancel() can signal the stop
    const body = { cancel: async () => { cancelled = true; }, [Symbol.asyncIterator]: () => ({ next: async () => (reads++, { value: Buffer.alloc(100) }) }) };
    globalThis.fetch = async () => ({ status: 400, headers: new Headers(), body });
    const e = await env(t, [], undefined, { maxLine: 10 });
    await e.client.run('x');
    assert.equal(cancelled, true, 'the body was cancelled');
    assert.ok(reads <= 2, `read stopped at the bound (${reads} reads)`);
  });
});
