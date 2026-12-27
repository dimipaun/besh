// Tests for support.mjs. Run: node --test client/test/support.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { answer, fake, loadFixtures, matches } from './support.mjs';

const TYPE = { 'Content-Type': 'application/x-besh' };
const post = (url, body = '\nx', init = {}) => fetch(url, { method: 'POST', headers: TYPE, body, ...init });
const start = async (t, exchanges) => { const fk = await fake(exchanges); t.after(() => fk.close()); return fk; };
const wanted = (body, headers = {}) => ({ ...answer(200, []), req: { headers: { 'content-type': TYPE['Content-Type'], ...headers }, body } });
const gate = () => { let open; const opened = new Promise((r) => { open = r; }); return { open, opened }; };

test('the parser reads every part of a fixture', () => {
  const fixtures = loadFixtures();
  assert.ok(fixtures.size >= 19, `${fixtures.size} fixtures`);
  assert.deepEqual(fixtures.get('08-cancel'), [{
    req: { headers: { 'content-type': 'application/x-besh', authorization: 'Bearer test-token-not-secret' }, body: ['', 'slow-count'] },
    res: { status: 200, headers: { 'Content-Type': 'application/x-ndjson' }, lines: ['{"type":"out","record":{"n":1}}'], disconnect: true },
  }]);
  assert.deepEqual(fixtures.get('18-confirm-option').map((e) => e.res.status), [200, 428, 200, 400]);
});

for (const [name, exchanges] of loadFixtures()) {
  test(`the fake replays ${name}`, async (t) => {
    const fk = await start(t, exchanges);
    const binds = new Map();
    for (const { req, res } of exchanges) {
      const body = req.body.join('\n').replace(/<[a-z-]+(:\d+)?>/g, (m) => binds.get(m) ?? m);
      const ac = new AbortController();
      const r = await post(fk.url, body, { headers: req.headers, signal: ac.signal });
      assert.equal(r.status, res.status);
      if (res.disconnect) {
        await r.body.getReader().read();
        ac.abort();
        assert.equal(await fk.closed, true);
      } else {
        const got = (await r.text()).trimEnd().split('\n');
        assert.equal(got.length, res.lines.length);
        res.lines.forEach((l, i) => matches(JSON.parse(l), JSON.parse(got[i]), binds));
      }
    }
    assert.deepEqual(fk.failures, []);
    assert.equal(fk.posts.length, exchanges.length);
  });
}

test('a POST is recorded, and Besh header lines match in any order', async (t) => {
  const fk = await start(t, [wanted(['Var: a=1', 'Set: errexit', '', 'x'])]);
  await post(fk.url, 'Set: errexit\nVar: a=1\n\nx');
  assert.deepEqual(fk.failures, []);
  assert.equal(fk.posts[0].headers['content-type'], 'application/x-besh');
  assert.equal(fk.posts[0].body, 'Set: errexit\nVar: a=1\n\nx');
});

for (const [name, exchange, body, init] of [
  ['another script', wanted(['', 'x']), '\ny'],
  ['another Besh header', wanted(['Var: a=1', '', 'x']), 'Var: a=2\n\nx'],
  ['no blank line before the script', wanted(['', 'x']), 'x'],
  ['a missing HTTP header', wanted(['', 'x'], { authorization: 'Bearer test-token-not-secret' }), '\nx'],
  ['a placeholder that no response bound', wanted(['Confirm: <token>', '', 'x']), 'Confirm: t\n\nx'],
  ['another method', answer(200, []), undefined, { method: 'PUT' }],
]) {
  test(`a wrong request is a failure: ${name}`, async (t) => {
    const fk = await start(t, [exchange]);
    await post(fk.url, body, init);
    assert.equal(fk.failures.length, 1);
  });
}

/** A fake whose first POST gave an upload and a download URL. */
async function staged(t) {
  const fk = await fake([answer(200, [{ up: '<upload-url>', down: '<download-url>' }])], 'content');
  t.after(() => fk.close());
  return { fk, ...await (await post(fk.url)).json() };
}

test('the fake takes an upload and gives a download at the URLs it made', async (t) => {
  const { fk, up, down } = await staged(t);
  assert.equal((await fetch(up, { method: 'PUT', body: 'bytes' })).status, 204);
  assert.equal(await (await fetch(down)).text(), 'content');
  assert.deepEqual([fk.stage, fk.failures, fk.posts.length], [['PUT bytes', 'GET '], [], 1]);
});

test('a wrong request for a file is a failure', async (t) => {
  const { fk, up, down } = await staged(t);
  for (const [url, init] of [[up], [down, { method: 'PUT' }], [`${down}0`], [down, { headers: { Authorization: 'Bearer test-token-not-secret' } }]]) {
    assert.equal((await fetch(url, init)).status, 404);
  }
  assert.equal(fk.failures.length, 4);
  assert.equal(fk.posts.length, 1);
});

test('a request too many gets a 500 and is a failure', async (t) => {
  const fk = await start(t, []);
  assert.equal((await post(fk.url)).status, 500);
  assert.equal(fk.failures.length, 1);
  assert.equal(fk.posts.length, 1);
});

test('answer takes objects and text, and keeps the text of numbers', async (t) => {
  const fk = await start(t, [answer(200, [{ type: 'ping' }, '{"n":9007199254740993,"f":1.0}']), answer(429, [], { 'Retry-After': '3' })]);
  const r = await post(fk.url);
  assert.equal(r.headers.get('content-type'), 'application/x-ndjson');
  assert.equal(await r.text(), '{"type":"ping"}\n{"n":9007199254740993,"f":1.0}\n');
  assert.equal((await post(fk.url)).headers.get('retry-after'), '3');
});

test('chunks go out when the test yields them, and the response can stay open', { timeout: 5000 }, async (t) => {
  const second = gate();
  const fk = await start(t, [answer(200, (async function* () {
    yield Buffer.from([0xc3]);
    await second.opened;
    yield Buffer.from([0xa9]);
    await new Promise(() => {});
  })())]);
  const ac = new AbortController();
  const reader = (await post(fk.url, '\nx', { signal: ac.signal })).body.getReader();
  assert.deepEqual([...(await reader.read()).value], [0xc3]);
  second.open();
  assert.deepEqual([...(await reader.read()).value], [0xa9]);
  ac.abort();
  assert.equal(await fk.closed, true);
});

test('no head is sent before the first chunk, so a POST can be cancelled while it waits', { timeout: 5000 }, async (t) => {
  const asked = gate();
  const fk = await start(t, [answer(200, (async function* () { asked.open(); await new Promise(() => {}); })())]);
  const ac = new AbortController();
  const lost = assert.rejects(post(fk.url, '\nx', { signal: ac.signal }), { name: 'AbortError' });
  await asked.opened;
  ac.abort();
  await lost;
  assert.equal(await fk.closed, true);
});

test('chunks that throw break the connection, which is not a disconnect by the client', { timeout: 5000 }, async (t) => {
  const fk = await start(t, [
    answer(200, (async function* () { throw new Error('lost'); })()),
    answer(200, (async function* () { yield ''; throw new Error('lost'); })()),
  ]);
  await assert.rejects(post(fk.url), TypeError);
  const r = await post(fk.url); // the empty chunk sent the head
  assert.equal(r.status, 200);
  await assert.rejects(r.text(), TypeError);
  assert.equal(await Promise.race([fk.closed, new Promise((done) => setTimeout(done, 50, 'open'))]), 'open');
  assert.deepEqual(fk.failures, []);
});

test('matches binds a placeholder and refuses a difference', () => {
  const binds = new Map();
  matches({ a: ['<token>'], b: 1 }, { b: 1, a: ['t'] }, binds);
  assert.equal(binds.get('<token>'), 't');
  for (const [want, got] of [['<token>', ''], [{ a: 1 }, { a: 2 }], [{ a: 1 }, { a: 1, b: 2 }], [{}, []], [{}, null], [1, '1']]) {
    assert.throws(() => matches(want, got, new Map()), assert.AssertionError);
  }
});
