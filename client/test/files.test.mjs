// besh-client/files against a real folder and a server that is not trusted. Cases ported from examples/node/besh.test.mjs.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import {
  chmodSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, renameSync, rmSync, statSync, symlinkSync, truncateSync, unlinkSync, utimesSync,
  writeFileSync,
} from 'node:fs';
import { open } from 'node:fs/promises';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { join, relative } from 'node:path';
import { test } from 'node:test';
import { gzipSync } from 'node:zlib';
import { localFiles } from '../dist/files.js';
import { BeshClient } from '../dist/index.js';
import { stageUrl } from '../dist/stage.js';

const AUTH = 'Bearer test-token-not-secret';
const PATH = 'the path is not allowed', BAD_URL = 'the URL is not allowed', NOT_FILE = 'it is not a regular file';
const NO_READ = 'it cannot be read', LARGE = 'it is larger than the limit', EXISTS = 'it exists already', NO_WRITE = 'it cannot be written';
const UP = 'the upload failed', DOWN = 'the download failed';
const END = { type: 'end', status: 0, vars: {} };
const T = { timeout: 10_000 };

const folder = (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'besh-files-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
};

/**
 * A folder, and a server that serves /stage/ and answers the n-th POST to /besh with `answers[n](base)`: a status and its lines.
 * `seen` holds each request to /stage/. `up` and `down` call the FileTransfer itself.
 */
async function env(t, { stage, answers = [], ...options } = {}) {
  const dir = options.folder ?? folder(t), seen = [], posts = [];
  const server = http.createServer(async (req, res) => {
    const chunks = [];
    try { for await (const chunk of req) chunks.push(chunk); } catch { return; }
    const body = Buffer.concat(chunks);
    if (req.url === '/besh') {
      const [status, lines] = answers[posts.push(body.toString()) - 1](base);
      res.writeHead(status, { 'Content-Type': status === 200 ? 'application/x-ndjson' : 'application/json' });
      res.end(lines.map((line) => `${JSON.stringify(line)}\n`).join(''));
      return;
    }
    seen.push({ method: req.method, url: req.url, headers: req.headers, body });
    if (stage) stage(req, res);
    else res.end(req.method === 'GET' ? 'hello\n' : '');
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}`;
  const files = localFiles({ folder: dir, ...options });
  const context = { endpoint: `${base}/besh`, signal: new AbortController().signal };
  const url = `${base}/stage/test-url-not-secret`;
  return {
    dir, seen, posts, base, files, url,
    at: (name) => join(dir, name),
    up: (name, more) => files.upload(name, more?.url ?? url, { ...context, ...more }),
    down: (name, more) => files.download(name, more?.url ?? url, { ...context, ...more }),
    client: (more) => new BeshClient({ endpoint: context.endpoint, files, ...more }),
  };
}
const missing = (name) => (base) => [428, [{ missing: [{ kind: 'file', name, upload: `${base}/stage/test-url-not-secret` }] }]];
const offered = (...names) => (base) => [200, [...names.map((name) => ({ type: 'file', name, download: `${base}/stage/test-url-not-secret` })), END]];
const mode = (path) => statSync(path).mode & 0o7777;

test('localFiles checks its options', () => {
  for (const options of [{}, { folder: '' }, { folder: 1 }, { folder: ['.'] }, { folder: null }]) assert.throws(() => localFiles(options), TypeError);
  for (const maxBytes of [0, -1, NaN, null, '10']) assert.throws(() => localFiles({ folder: '.', maxBytes }), TypeError);
  for (const overwrite of [null, true, 'yes']) assert.throws(() => localFiles({ folder: '.', overwrite }), TypeError);
});

test('a relative folder is the one it was at the start', async (t) => {
  const cwd = process.cwd();
  t.after(() => process.chdir(cwd));
  const dir = folder(t);
  process.chdir(dir);
  const e = await env(t, { folder: '.' });
  process.chdir(cwd);
  assert.equal(await e.down('out'), undefined);
  assert.equal(readFileSync(join(dir, 'out'), 'utf8'), 'hello\n');
});

// ---- through the client ----

test('an upload and a download through the client, without credentials', async (t) => {
  const e = await env(t, { answers: [missing('./a'), offered('./out.json')] });
  writeFileSync(e.at('a'), 'bytes');
  const result = await e.client({ headers: { Authorization: AUTH } }).run('cat @./a > @./out.json');
  assert.deepEqual(result, { kind: 'end', status: 0, vars: {}, skippedFiles: [], files: [{ name: './out.json', saved: true }] });
  assert.deepEqual(e.seen.map(({ method, body }) => [method, body.toString()]), [['PUT', 'bytes'], ['GET', '']]);
  for (const { headers } of e.seen) assert.deepEqual([headers.authorization, headers.cookie], [undefined, undefined]);
  assert.equal(readFileSync(e.at('out.json'), 'utf8'), 'hello\n');
  assert.equal(mode(e.at('out.json')), 0o600);
  assert.deepEqual(readdirSync(e.dir).sort(), ['a', 'out.json']);
});

test('a path the script does not name exactly is neither sent nor written', async (t) => {
  for (const [script, name] of [['cat @./a', '/etc/passwd'], ['cat @./a > @./o', './o'], ['cat @./a', 'a']]) {
    const e = await env(t, { answers: [missing(name)] });
    writeFileSync(e.at('a'), 'x');
    assert.equal((await e.client().run(script)).kind, 'fileFailed');
    assert.deepEqual([e.seen, e.posts.length], [[], 1]);
  }
  for (const [script, name] of [['users > @./o', './other'], ['users > @./o', 'o'], ['cat @a', 'a'], ['users > @./o', '../x']]) {
    const e = await env(t, { answers: [offered(name)] });
    assert.deepEqual((await e.client().run(script)).skippedFiles, [name]);
    assert.deepEqual([e.seen, readdirSync(e.dir)], [[], []]);
  }
});

test('a second event for a saved file is not fetched, also when overwriting', async (t) => {
  const e = await env(t, { answers: [offered('./o', './o')], overwrite: () => true });
  writeFileSync(e.at('o'), 'old');
  assert.deepEqual((await e.client().run('users > @./o')).files, [{ name: './o', saved: true }]);
  assert.equal(e.seen.length, 1);
});

test('the headers and fetch of the client are not used for file URLs', async (t) => {
  const e = await env(t, { answers: [missing('a'), offered('out')] });
  writeFileSync(e.at('a'), 'x');
  const own = [];
  const { fetch } = globalThis;
  const real = t.mock.method(globalThis, 'fetch');
  const client = e.client({
    headers: { Authorization: AUTH, 'X-Own': '1' }, credentials: 'include',
    fetch: (url, init) => { own.push(url); return fetch(url, init); },
  });
  assert.equal((await client.run('cat @a > @out')).files[0].saved, true);
  assert.deepEqual(own, Array(2).fill(`${e.base}/besh`));
  assert.equal(real.mock.callCount(), 2);
  const headers = [undefined, { 'Accept-Encoding': 'identity' }]; // of the upload and of the download: nothing else
  real.mock.calls.forEach(({ arguments: [url, init] }, i) => {
    assert.equal(url, e.url);
    assert.deepEqual([init.redirect, init.credentials, init.headers], ['error', 'omit', headers[i]]);
  });
  for (const { headers } of e.seen) assert.deepEqual([headers.authorization, headers['x-own']], [undefined, undefined]);
});

test('an error of overwrite makes run reject', async (t) => {
  const error = new Error('mine');
  for (const overwrite of [() => { throw error; }, () => Promise.reject(error)]) {
    const e = await env(t, { answers: [offered('out')], overwrite });
    writeFileSync(e.at('out'), 'old');
    await assert.rejects(e.client().run('users > @out'), (thrown) => thrown === error);
    assert.deepEqual([e.seen, readdirSync(e.dir), readFileSync(e.at('out'), 'utf8')], [[], ['out'], 'old']);
  }
});

test('no reason, result or rejection holds a file URL', async (t) => {
  const failing = [
    ['a refusing server', { stage: (req, res) => { res.statusCode = 403; res.end(`${req.url} is refused`); } }],
    ['a broken connection', { stage: (req, res) => res.destroy() }],
    ['a redirect', { stage: (req, res) => { res.writeHead(302, { Location: req.url }); res.end(); } }],
    ['a small limit', { maxBytes: 1 }],
  ];
  for (const [what, options] of failing) {
    const e = await env(t, { ...options, answers: [missing('a'), offered('out')] });
    writeFileSync(e.at('a'), 'bytes');
    const client = e.client();
    for (const script of ['cat @a', 'users > @out']) {
      const text = JSON.stringify(await client.run(script));
      assert.match(text, /"reason":"[a-z ]+"/, what);
      assert.doesNotMatch(text, /not-secret|stage|127\.0/, what);
    }
  }
  const names = [];
  const e = await env(t, { answers: [offered('out')], overwrite: (name) => { names.push(name); throw new Error(`no ${name}`); } });
  writeFileSync(e.at('out'), 'old');
  await assert.rejects(e.client().run('users > @out'), (error) => !/not-secret|stage|127\.0/.test(`${error.stack}${JSON.stringify(error)}${error.cause}`));
  assert.deepEqual(names, ['out']);
});

// ---- paths ----

test('a path that leaves the folder is refused', async (t) => {
  const e = await env(t, { overwrite: () => true });
  const outside = folder(t);
  writeFileSync(join(outside, 'x'), 'secret');
  mkdirSync(e.at('d'));
  const up = relative(e.dir, join(outside, 'x'));
  for (const name of ['', '.', '..', '../x', up, `d/../${up}`, 'd/..', 'd/', 'd\\', '..\\x', 'd\\..\\..\\x', join(outside, 'x'), '/etc/passwd', '\\x', '\\\\h\\x',
    'C:x', 'C:\\x', 'a\0b', 'a\nb', 'a\u001bb']) {
    assert.equal(await e.up(name), PATH, name);
    assert.equal(await e.down(name), PATH, name);
  }
  assert.deepEqual([e.seen, readdirSync(e.dir), readFileSync(join(outside, 'x'), 'utf8')], [[], ['d'], 'secret']);
});

test('a folder that is missing cannot be read or written', async (t) => {
  const e = await env(t);
  writeFileSync(e.at('file'), 'x');
  for (const name of ['none/x', 'file/x']) assert.deepEqual([await e.up(name), await e.down(name)], [NO_READ, NO_WRITE]);
  assert.equal(await e.up('none'), NO_READ);
  assert.deepEqual(e.seen, []);
});

test('files in a folder inside the folder, and under a root folder, work', async (t) => {
  const e = await env(t);
  mkdirSync(e.at('d'));
  symlinkSync(e.at('d'), e.at('inside'));
  assert.deepEqual([await e.down('d/a'), await e.up('./d/a'), await e.down('inside/b')], [undefined, undefined, undefined]);
  assert.deepEqual(readdirSync(e.at('d')), ['a', 'b']);
  const root = await env(t, { folder: '/' });
  assert.equal(await root.up(e.at('d/a').slice(1)), undefined);
});

test('a symlink is never followed or replaced', async (t) => {
  let asked = 0;
  const e = await env(t, { overwrite: () => { asked++; return true; } });
  const victim = join(folder(t), 'victim');
  writeFileSync(victim, 'precious');
  symlinkSync(victim, e.at('l'));
  symlinkSync(join(e.dir, 'nothing'), e.at('dangling'));
  for (const name of ['l', 'dangling']) assert.deepEqual([await e.up(name), await e.down(name)], [NOT_FILE, NOT_FILE]);
  assert.deepEqual([e.seen, asked, readFileSync(victim, 'utf8'), readdirSync(e.dir)], [[], 0, 'precious', ['dangling', 'l']]);
});

test('a symlinked folder does not lead outside, also to a sibling with the same prefix', async (t) => {
  const top = folder(t), dir = join(top, 'proj');
  for (const other of ['proj-evil', 'other']) {
    rmSync(dir, { recursive: true, force: true });
    mkdirSync(dir);
    mkdirSync(join(top, other));
    writeFileSync(join(top, other, 'in'), 'secret');
    symlinkSync(join(top, other), join(dir, 'd'));
    const e = await env(t, { folder: dir });
    assert.deepEqual([await e.up('./d/in'), await e.down('./d/out')], [PATH, PATH]);
    assert.deepEqual([e.seen, readdirSync(join(top, other))], [[], ['in']]);
  }
});

test('a folder that becomes a symlink during the prompt or before the headers does not lead outside', async (t) => {
  for (const when of ['question', 'headers']) {
    for (const existing of when === 'question' ? [true] : [true, false]) {
      const outside = folder(t);
      const swap = () => { renameSync(e.at('d'), e.at('moved')); symlinkSync(outside, e.at('d')); };
      const e = await env(t, {
        overwrite: () => { if (when === 'question') swap(); return true; },
        stage: (req, res) => { if (when === 'headers') swap(); res.end('mine'); },
      });
      mkdirSync(e.at('d'));
      if (existing) writeFileSync(e.at('d/out'), 'old');
      assert.equal(await e.down('d/out'), PATH, when);
      assert.deepEqual([readdirSync(outside), readdirSync(e.dir)], [[], ['d', 'moved']]);
      assert.deepEqual(readdirSync(e.at('moved')), existing ? ['out'] : []);
      if (existing) assert.equal(readFileSync(e.at('moved/out'), 'utf8'), 'old');
    }
  }
});

test('a FIFO or a folder is refused without blocking', T, async (t) => {
  const e = await env(t, { overwrite: () => assert.fail('overwrite') });
  execFileSync('mkfifo', [e.at('fifo')]);
  mkdirSync(e.at('d'));
  for (const name of ['fifo', 'd']) assert.deepEqual([await e.up(name), await e.down(name)], [NOT_FILE, NOT_FILE]);
  assert.deepEqual(e.seen, []);
});

// ---- URLs ----

const PRIVATE = ['169.254.169.254', '10.0.0.1', '127.0.0.1:1', 'localhost', '[::1]', '192.168.1.1', '172.16.0.1', '172.31.255.255', '2130706433',
  '[::ffff:127.0.0.1]', 'localhost.', 'LOCALHOST.', 'foo.localhost.', 'localhost%2e', 'localhost..', 'a.LocalHost', '[::ffff:7f00:1]', '[::127.0.0.1]',
  '[::7f00:1]', '[::a00:1]', '[64:ff9b::7f00:1]', '[64:ff9b::127.0.0.1]', '[64:ff9b::a9fe:a9fe]', '[fe80::1%25eth0]', '[fe80::1]', '0x7f.1', '127.1',
  '127.0.0.1.', '127.0.0.1..', '0.0.0.0', '[::]', '100.64.0.1', '100.127.255.255', '[fc00::1]', '[fd12:3456::1]', '[fec0::1]', '[feff::1]', '[ff02::1]',
  '[ff0e::1]', '224.0.0.1', '239.255.255.255', '255.255.255.255', '198.18.0.1', '198.19.255.1', '192.0.0.8', '[::ffff:198.18.0.1]',
  // Not in the example: other IPv6 forms that carry an IPv4 address to a translator or a tunnel.
  '[::ffff:0:127.0.0.1]', '[64:ff9b:1::a00:1]', '[2002:7f00:1::]', '[2002:a9fe:a9fe::1]', '[2001::1]', '[2001:0:1::1]'];
const PUBLIC = ['198.17.0.1', '198.20.0.1', '192.0.1.1', '223.255.255.255', '[fe7f::1]', '11.0.0.1', '126.0.0.1', '128.0.0.1', '169.253.0.1', '172.15.0.1',
  '172.32.0.1', '192.167.0.1', '100.63.0.1', '100.128.0.1', '[2606:4700::1111]', '[2001:4860:4860::8888]', '[64:ff9b::808:808]', '[::ffff:8.8.8.8]',
  'h.example', 'localhost.example', 'fd.example', 'fe80.example'];

test('a URL to a private host, in any spelling, is refused without a request', async (t) => {
  const e = await env(t);
  writeFileSync(e.at('a'), 'x');
  const fetch = t.mock.method(globalThis, 'fetch', async () => new Response('x'));
  for (const host of PRIVATE) {
    const url = `http://${host}/test-url-not-secret`;
    assert.deepEqual([await e.up('a', { url }), await e.down('o', { url })], [BAD_URL, BAD_URL], host);
  }
  assert.deepEqual([fetch.mock.callCount(), readdirSync(e.dir)], [0, ['a']]);
});

test('public neighbours of the private ranges stay allowed', async (t) => {
  const e = await env(t, { overwrite: () => true });
  writeFileSync(e.at('a'), 'x');
  const fetch = t.mock.method(globalThis, 'fetch', async () => new Response('x'));
  for (const host of PUBLIC) {
    const url = `https://${host}/x`;
    assert.deepEqual([await e.up('a', { url }), await e.down('o', { url })], [undefined, undefined], host);
  }
  assert.equal(fetch.mock.callCount(), 2 * PUBLIC.length);
});

test('a URL that is not plain http or https is refused, also on the origin of the server', async (t) => {
  const e = await env(t);
  writeFileSync(e.at('a'), 'x');
  const host = e.base.slice('http://'.length);
  for (const url of ['', '/stage/x', 'file:///etc/passwd', 'ftp://h.example/x', 'data:,x', `blob:${e.base}/x`, `http://u@${host}/x`, `http://u:p@${host}/x`, 'https://:p@h.example/']) {
    assert.deepEqual([await e.up('a', { url }), await e.down('o', { url })], [BAD_URL, BAD_URL], url);
    assert.throws(() => stageUrl(url, `${e.base}/besh`), (error) => error.message === BAD_URL && error.cause === undefined);
  }
  assert.deepEqual([e.seen, readdirSync(e.dir)], [[], ['a']]);
});

test('only the exact origin of the endpoint may be private', () => {
  assert.equal(stageUrl('http://127.0.0.1:81/x', 'http://127.0.0.1:81/besh').href, 'http://127.0.0.1:81/x');
  for (const url of ['http://127.0.0.1:82/x', 'https://127.0.0.1:81/x', 'http://localhost:81/x']) {
    assert.throws(() => stageUrl(url, 'http://127.0.0.1:81/besh'), url);
  }
});

test('a redirect is not followed', async (t) => {
  const other = await env(t);
  const e = await env(t, { stage: (req, res) => { res.writeHead(307, { Location: other.url }); res.end(); } });
  writeFileSync(e.at('a'), 'x');
  assert.deepEqual([await e.up('a'), await e.down('o')], [UP, DOWN]);
  assert.deepEqual([e.seen.length, other.seen, readdirSync(e.dir)], [2, [], ['a']]);
});

// ---- content ----

test('an empty file goes up and comes down', async (t) => {
  const e = await env(t, { stage: (req, res) => res.end() });
  writeFileSync(e.at('a'), '');
  assert.deepEqual([await e.up('a'), await e.down('o')], [undefined, undefined]);
  assert.deepEqual([e.seen[0].method, e.seen[0].headers['content-length'], e.seen[0].body.length], ['PUT', '0', 0]);
  assert.equal(readFileSync(e.at('o')).length, 0);
});

test('only a 200 is a complete download, while any 2xx ends an upload', async (t) => {
  for (const status of [201, 202, 203, 204, 205, 206]) {
    const e = await env(t, { overwrite: () => true, stage: (req, res) => { res.statusCode = status; res.end(status === 204 || status === 205 ? undefined : 'part'); } });
    writeFileSync(e.at('old'), 'old');
    assert.deepEqual([await e.up('old'), await e.down('old'), await e.down('new')], [undefined, DOWN, DOWN], String(status));
    assert.deepEqual([readdirSync(e.dir), readFileSync(e.at('old'), 'utf8')], [['old'], 'old']);
  }
});

test('a compressed download is not asked for and is refused', async (t) => {
  const zipped = gzipSync('x'.repeat(100_000));
  let encoding, body;
  const e = await env(t, { stage: (req, res) => { res.setHeader('Content-Encoding', encoding); res.end(body); } });
  for ([encoding, body] of [['gzip', zipped.subarray(0, -20)], ['gzip', zipped], ['GZIP', zipped], ['identity, gzip', zipped], ['unknown', 'x']]) {
    assert.equal(await e.down('out'), DOWN, encoding);
    assert.deepEqual(readdirSync(e.dir), []);
  }
  [encoding, body] = ['Identity', 'plain'];
  assert.equal(await e.down('out'), undefined);
  assert.equal(readFileSync(e.at('out'), 'utf8'), 'plain');
  for (const { headers } of e.seen) assert.equal(headers['accept-encoding'], 'identity');
});

test('a file of several blocks keeps its bytes', async (t) => {
  const bytes = Buffer.from(Array.from({ length: 300_001 }, (_, i) => i * 7 % 251));
  const e = await env(t, { maxBytes: bytes.length, stage: (req, res) => res.end(req.method === 'GET' ? bytes : '') });
  writeFileSync(e.at('a'), bytes);
  // A write may take only a part of its bytes.
  const handle = await open(e.at('a'));
  const { prototype } = handle.constructor;
  await handle.close();
  const write = prototype.write;
  t.mock.method(prototype, 'write', function short(chunk) { return write.call(this, chunk.subarray(0, 1)); });
  assert.deepEqual([await e.up('a'), await e.down('o')], [undefined, undefined]);
  assert.ok(e.seen[0].body.equals(bytes));
  assert.ok(readFileSync(e.at('o')).equals(bytes));
});

test('a file over the limit is refused', async (t) => {
  const e = await env(t, { maxBytes: 10, stage: (req, res) => {
    if (req.url.endsWith('chunked')) { res.write('x'.repeat(8)); setTimeout(() => res.end('x'.repeat(3)), 20); } else res.end('x'.repeat(11));
  } });
  writeFileSync(e.at('a'), 'x'.repeat(11));
  assert.deepEqual([await e.up('a'), e.seen], [LARGE, []]);
  assert.deepEqual([await e.down('o'), await e.down('o', { url: `${e.url}-chunked` })], [LARGE, LARGE]);
  assert.deepEqual(readdirSync(e.dir), ['a']);
});

test('the limit is 50 MiB when none is given', async (t) => {
  const e = await env(t, { stage: (req, res) => { res.writeHead(200, { 'Content-Length': 52_428_801 }); res.write('x'); } });
  writeFileSync(e.at('a'), '');
  truncateSync(e.at('a'), 52_428_801);
  assert.deepEqual([await e.up('a'), await e.down('o')], [LARGE, LARGE]);
  assert.equal(e.seen.length, 1);
  truncateSync(e.at('a'), 52_428_800);
  t.mock.method(globalThis, 'fetch', async (url, { body }) => new Response(null, { status: body.length === 52_428_800 ? 200 : 500 }));
  assert.equal(await e.up('a'), undefined);
});

test('a body that is not read to its end is cancelled', async (t) => {
  const e = await env(t, { maxBytes: 10 });
  writeFileSync(e.at('a'), 'x');
  let answer;
  t.mock.method(globalThis, 'fetch', async () => answer);
  for (const [method, status, headers, reason] of [['up', 500, {}, UP], ['up', 200, {}, undefined], ['down', 404, {}, DOWN],
    ['down', 206, {}, DOWN], ['down', 200, { 'Content-Encoding': 'gzip' }, DOWN],
    ['down', 200, { 'Content-Length': '11' }, LARGE], ['down', 200, {}, LARGE], ['down', 200, {}, NO_WRITE]]) {
    if (reason === NO_WRITE && process.getuid?.() === 0) continue; // root can write anywhere
    let cancelled = false;
    answer = new Response(new ReadableStream({ pull: (stream) => stream.enqueue(Buffer.from('x')), cancel() { cancelled = true; } }), { status, headers });
    if (reason === NO_WRITE) chmodSync(e.dir, 0o500);
    assert.equal(await e[method](method === 'up' ? 'a' : 'o'), reason);
    chmodSync(e.dir, 0o700);
    assert.ok(cancelled, `${method} ${status} ${reason}`);
    assert.deepEqual(readdirSync(e.dir), ['a']);
  }
});

test('a refused upload or download leaves no file open', async (t) => {
  const e = await env(t, { maxBytes: 10 });
  writeFileSync(e.at('a'), 'x'.repeat(11));
  t.mock.method(globalThis, 'fetch', async () => new Response('x'.repeat(11)));
  const count = () => readdirSync('/dev/fd').length;
  await e.up('a');
  const before = count();
  for (let i = 0; i < 20; i++) assert.deepEqual([await e.up('a'), await e.down('o')], [LARGE, LARGE]);
  assert.ok(count() < before + 10, `${before} files were open, now ${count()}`);
});

test('a file that cannot be read is refused', { skip: process.getuid?.() === 0 }, async (t) => {
  const e = await env(t);
  writeFileSync(e.at('a'), 'x', { mode: 0 });
  assert.deepEqual([await e.up('a'), e.seen], [NO_READ, []]);
});

// ---- existing files ----

test('an overwrite that is missing, false or "yes" keeps the file and fetches nothing', async (t) => {
  for (const overwrite of [undefined, () => false, () => 'yes', async () => 1, () => {}]) {
    const e = await env(t, { overwrite });
    writeFileSync(e.at('out'), 'old');
    assert.equal(await e.down('./out'), EXISTS);
    assert.deepEqual([e.seen, readdirSync(e.dir), readFileSync(e.at('out'), 'utf8')], [[], ['out'], 'old']);
  }
});

test('overwrite is called on the options object', async (t) => {
  const e = await env(t);
  writeFileSync(e.at('out'), 'old');
  const options = { folder: e.dir, answer: true, overwrite() { return this.answer; } };
  const signal = new AbortController().signal;
  assert.equal(await localFiles(options).download('out', e.url, { endpoint: `${e.base}/besh`, signal }), undefined);
});

test('overwrite gets the name on one line, before anything is fetched, and only for a file that exists', async (t) => {
  const names = [];
  const e = await env(t, { overwrite: async (name) => { names.push([name, e.seen.length]); return true; } });
  const name = './o\u0085\u202e  x';
  assert.equal(await e.down(name), undefined);
  assert.equal(await e.down(name), undefined);
  assert.deepEqual(names, [['./o?? x', 1]]);
});

test('an overwrite keeps the mode 0640', async (t) => {
  const e = await env(t, { overwrite: () => true });
  writeFileSync(e.at('out'), 'old');
  for (const [before, after] of [[0o640, 0o640], [0o666, 0o666], [0o4755, 0o755]]) {
    chmodSync(e.at('out'), before);
    assert.equal(await e.down('out'), undefined);
    assert.equal(mode(e.at('out')), after);
  }
  assert.deepEqual([readdirSync(e.dir), readFileSync(e.at('out'), 'utf8')], [['out'], 'hello\n']);
});

test('a target created during the download is not replaced', async (t) => {
  for (const create of [(path) => writeFileSync(path, 'theirs'), (path) => symlinkSync('theirs', path), (path) => mkdirSync(path)]) {
    const e = await env(t, { overwrite: () => true, stage: (req, res) => { create(e.at('out')); res.end('mine'); } });
    assert.equal(await e.down('out'), EXISTS);
    assert.deepEqual(readdirSync(e.dir), ['out']);
    const stat = statSync(e.at('out'), { throwIfNoEntry: false });
    if (stat?.isFile()) assert.equal(readFileSync(e.at('out'), 'utf8'), 'theirs');
  }
});

test('a target that changed after overwrite was asked is not replaced', async (t) => {
  const changes = {
    written: (path) => writeFileSync(path, 'theirs'),
    'written with the same size': (path) => writeFileSync(path, 'new'),
    'replaced by a file of the same size and time': (path) => {
      const { atime, mtime } = statSync(path);
      writeFileSync(`${path}2`, 'new');
      utimesSync(`${path}2`, atime, mtime);
      renameSync(`${path}2`, path);
    },
    'replaced by a file': (path) => { writeFileSync(`${path}2`, 'theirs'); renameSync(`${path}2`, path); },
    'replaced by a symlink': (path) => { unlinkSync(path); symlinkSync('/etc/hosts', path); },
    'replaced by a folder': (path) => { unlinkSync(path); mkdirSync(path); },
  };
  for (const [what, change] of Object.entries(changes)) {
    for (const when of ['question', 'download']) {
      const e = await env(t, {
        overwrite: () => { if (when === 'question') change(e.at('out')); return true; },
        stage: (req, res) => { if (when === 'download') change(e.at('out')); res.end('mine'); },
      });
      writeFileSync(e.at('out'), 'old');
      utimesSync(e.at('out'), 1e9, 1e9); // whole seconds, which a copy of the times keeps
      assert.equal(await e.down('out'), EXISTS, `${what}, ${when}`);
      assert.deepEqual(readdirSync(e.dir), ['out']);
      const stat = statSync(e.at('out'));
      if (stat.isFile()) assert.notEqual(readFileSync(e.at('out'), 'utf8'), 'mine');
    }
  }
});

test('a target that was removed or got another mode after overwrite was asked is written', async (t) => {
  for (const [change, after] of [[unlinkSync, 0o600], [(path) => chmodSync(path, 0o600), 0o600]]) {
    const e = await env(t, { overwrite: () => true, stage: (req, res) => { change(e.at('out')); res.end('mine'); } });
    writeFileSync(e.at('out'), 'old');
    chmodSync(e.at('out'), 0o644);
    assert.equal(await e.down('out'), undefined);
    assert.deepEqual([readdirSync(e.dir), readFileSync(e.at('out'), 'utf8'), mode(e.at('out'))], [['out'], 'mine', after]);
  }
});

// ---- failures and cancelling ----

test('a failed or cancelled download leaves no temporary file', T, async (t) => {
  const controller = new AbortController();
  let during;
  const e = await env(t, { overwrite: () => true, stage: (req, res) => {
    if (req.url.endsWith('404')) { res.statusCode = 404; res.end('x'); return; }
    res.writeHead(200, { 'Content-Length': 100 });
    res.write('part');
    setTimeout(() => {
      during = readdirSync(e.dir);
      if (req.url.endsWith('cancel')) controller.abort(); else res.destroy();
    }, 50);
  } });
  writeFileSync(e.at('old'), 'old');
  for (const name of ['new', 'old']) {
    assert.equal(await e.down(name, { url: `${e.url}-404` }), DOWN);
    assert.equal(await e.down(name), DOWN);
    assert.equal(during.length, 2); // the temporary file was there
    assert.deepEqual(readdirSync(e.dir), ['old']);
  }
  assert.equal(await e.down('new', { url: `${e.url}-cancel`, signal: controller.signal }), DOWN);
  assert.equal(during.length, 2);
  assert.deepEqual([readdirSync(e.dir), readFileSync(e.at('old'), 'utf8')], [['old'], 'old']);
});

test('a cancel after the last byte puts no file in place', async (t) => {
  const e = await env(t, { overwrite: () => true });
  writeFileSync(e.at('old'), 'old');
  let controller;
  t.mock.method(globalThis, 'fetch', async () => new Response(new ReadableStream({
    pull(stream) { stream.enqueue(Buffer.from('mine')); stream.close(); controller.abort(); },
  }, { highWaterMark: 0 })));
  for (const name of ['new', 'old']) {
    controller = new AbortController();
    assert.equal(await e.down(name, { signal: controller.signal }), DOWN);
    assert.deepEqual([readdirSync(e.dir), readFileSync(e.at('old'), 'utf8')], [['old'], 'old']);
  }
});

test('after a cancel, overwrite is not asked and its answer changes nothing', async (t) => {
  let asked = 0;
  const controller = new AbortController();
  const e = await env(t, { overwrite: () => { asked++; controller.abort(); return true; } });
  writeFileSync(e.at('out'), 'old');
  assert.equal(await e.down('out', { signal: AbortSignal.abort() }), DOWN);
  assert.equal(asked, 0);
  assert.equal(await e.down('out', { signal: controller.signal }), DOWN);
  assert.deepEqual([asked, e.seen, readdirSync(e.dir), readFileSync(e.at('out'), 'utf8')], [1, [], ['out'], 'old']);
});

test('a cancelled upload is a failed upload', T, async (t) => {
  const controller = new AbortController();
  const e = await env(t, { stage: () => controller.abort() });
  writeFileSync(e.at('a'), 'x');
  assert.equal(await e.up('a', { signal: controller.signal }), UP);
});
