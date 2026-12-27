import assert from 'node:assert/strict';
import { getEventListeners } from 'node:events';
import { test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import * as besh from '../dist/index.js';
import { left } from './cases.mjs';
import { answer, fake } from './support.mjs';

const { BeshClient } = besh;
const AUTH = 'Bearer test-token-not-secret';
const UPLOAD = 'https://h.example/stage/test-upload-not-secret';
const END = { type: 'end', status: 0, vars: {} };
const OUT = { type: 'out', record: { n: 1 } };
const ended = { kind: 'end', status: 0, vars: {}, skippedFiles: [] };
const ask = (item = {}) => answer(428, [{ missing: [{ kind: 'confirm', name: 'purge', prompt: 'Sure?', token: 'token-1', ...item }] }]);
const lost = () => answer(200, (async function* () { throw new Error('lost'); })());
const never = () => new Promise(() => {});
const gate = () => { let open; const opened = new Promise((r) => { open = r; }); return { open, opened }; };
/** A response held open after `text` until the client leaves. */
const held = (status, text, headers) => answer(status, (async function* () { yield text; await never(); })(), headers);
const start = async (t, exchanges, options = {}) => {
  const fk = await fake(exchanges);
  t.after(() => fk.close());
  return { fk, client: new BeshClient({ endpoint: fk.url, ...options }) };
};

test('the package exports the client and the two text functions', () => {
  assert.deepEqual(Object.keys(besh).sort(), ['BeshClient', 'clean', 'oneLine']);
});

test('the constructor refuses a bad endpoint without repeating it', () => {
  for (const endpoint of [undefined, '', '/besh', 'ftp://h/SECRET', 'http://SECRET@h/', 'http://u:SECRET@h/', 'http://SECRET h/']) {
    assert.throws(() => new BeshClient({ endpoint }), (e) => e instanceof TypeError && !/SECRET/.test(e.message) && !e.cause, endpoint);
  }
});

test('the constructor refuses other bad options', () => {
  for (const options of [{ headers: 'x' }, { headers: null }, { fetch: 1 }, { credentials: 'all' }, { vars: { a: undefined } },
    { limits: { line: NaN } }, { limits: { depth: -1 } }, { limits: { depth: 1001 } }, { limits: { errorBody: '1' } }]) {
    assert.throws(() => new BeshClient({ endpoint: 'http://h/', ...options }), TypeError, JSON.stringify(options));
  }
});

test('the constructor needs exact numbers', (t) => {
  const { rawJSON } = JSON;
  t.after(() => { JSON.rawJSON = rawJSON; });
  delete JSON.rawJSON;
  assert.throws(() => new BeshClient({ endpoint: 'http://h/' }), /JSON\.rawJSON/);
});

test('a path is accepted where location exists', async (t) => {
  globalThis.location = new URL('https://page.example/a/b');
  t.after(() => { delete globalThis.location; });
  let url;
  assert.throws(() => new BeshClient({}), TypeError); // not https://page.example/a/undefined
  await new BeshClient({ endpoint: '/besh', fetch: async (u) => { url = u; return new Response(null, { status: 403 }); } }).run('x');
  assert.equal(url, 'https://page.example/besh');
});

test('what every POST carries', async (t) => {
  let init, receiver;
  const spy = async function (_url, i) { receiver = this; init = i; return new Response(null, { status: 403 }); };
  t.mock.method(globalThis, 'fetch', spy);
  const client = new BeshClient({ endpoint: 'http://h/', headers: { 'content-type': 'text/plain', Authorization: AUTH } });
  await client.run('x');
  assert.equal(receiver, undefined);
  assert.equal(init.method, 'POST');
  assert.equal(init.redirect, 'error');
  assert.equal(init.credentials, 'same-origin');
  assert.equal(init.headers.get('content-type'), 'application/x-besh');
  assert.equal(init.headers.get('authorization'), AUTH);
  await new BeshClient({ endpoint: 'http://h/', fetch: spy, credentials: 'include' }).run('x');
  assert.deepEqual([receiver, init.credentials], [undefined, 'include']);
});

test('the answer need not be a Response of this realm', async () => {
  const fetch = async () => ({ status: 200, headers: new Headers({ 'Content-Type': 'application/x-ndjson' }), body: new Response(JSON.stringify(END)).body });
  assert.deepEqual(await new BeshClient({ endpoint: 'http://h/', fetch }).run('x'), ended);
});

test('a wrong use rejects before anything is sent', async (t) => {
  const { fk, client } = await start(t, [answer(200, [END])], { headers: () => assert.fail('called') });
  for (const [script, options] of [[undefined], [1], ['x', { set: ['x'] }], ['x', { set: 'errexit' }], ['x', { render: 'html' }],
    ['x', { detach: true, render: 'text' }], ['x', { onOut: 1 }], ['x', { onErr: {} }], ['x', { confirm: true }], ['x', { variable: 'a' }], ['x', { signal: {} }]]) {
    await assert.rejects(client.run(script, options), TypeError, JSON.stringify([script, options]));
  }
  assert.equal(fk.posts.length, 0);
});

test('an invalid header rejects without its value', async (t) => {
  for (const headers of [{ Authorization: 'Bearer SECRET\nx' }, { 'SECRET x': '1' }, async () => ({ Authorization: 'SECRET\u{1F600}' })]) {
    const { fk, client } = await start(t, [], { headers });
    await assert.rejects(client.run('x'), (e) => e instanceof TypeError && !/SECRET/.test(e.message + e.stack) && !e.cause);
    assert.equal(fk.posts.length, 0);
  }
});

test('output arrives while the server is still sending, in order, one callback at a time', async (t) => {
  const g = gate();
  const { client } = await start(t, [answer(200, (async function* () {
    yield '{"type":"out","record":{"n":1}}\n{"type":"err","message":"\\u001b"}\n';
    await g.opened;
    yield `${JSON.stringify({ ...OUT, record: { n: 2 } })}\n${JSON.stringify({ ...END, status: 3, vars: { z: 1 } })}\n`;
  })())], { vars: { a: 1 } });
  const seen = [];
  const slow = async (what) => {
    seen.push(what);
    await wait(5);
    assert.deepEqual(client.vars, { a: 1 });
    seen.push('done');
  };
  const result = await client.run('x', { onOut: (r) => slow(r.n), onErr: async (m) => { await slow(m); g.open(); } });
  assert.deepEqual(result, { ...ended, status: 3, vars: { z: 1 } });
  assert.deepEqual(seen, [1, 'done', '\u001b', 'done', 2, 'done']);
  assert.deepEqual(client.vars, { z: 1 });
});

test('a variable goes back with the exact text of its number', async (t) => {
  const { fk, client } = await start(t, [answer(200, ['{"type":"end","status":0,"vars":{"id":9007199254740993,"f":1.0}}']), answer(200, [END])]);
  await client.run('x');
  client.vars = { ...client.vars, n: 1 };
  await client.run('y');
  assert.equal(fk.posts[1].body, 'Var: id=9007199254740993\nVar: f=1.0\nVar: n=1\n\ny');
});

test('skipped files are listed once, at most 200, without the URL', async (t) => {
  const names = ['a', 'a', ...Array.from({ length: 300 }, (_, i) => `f${i}`)];
  const { client } = await start(t, [answer(200, [...names.map((name) => ({ type: 'file', name, download: UPLOAD })), END])]);
  const result = await client.run('x');
  assert.deepEqual(result.skippedFiles, ['a', ...names.slice(2, 201)]);
  assert.doesNotMatch(JSON.stringify(result), /not-secret/);
});

test('a confirmed POST whose answer is lost may have run', async (t) => {
  const { fk, client } = await start(t, [ask(), lost()]);
  const result = await client.run('purge', { confirm: () => true });
  assert.deepEqual([result.kind, result.started], ['cutOff', true]);
  assert.equal(fk.posts.length, 2);
});

test('an error body that the host\'s fetch has read already leaves the status to decide', async (t) => {
  const reading = async (...args) => { const res = await fetch(...args); if (res.status !== 200) await res.text(); return res; };
  for (const [status, started] of [[502, true], [400, false], [428, false]]) {
    const { fk, client } = await start(t, [ask(), answer(status, [{ error: 'x' }])], {
      fetch: async (...args) => (fk.posts.length ? reading : fetch)(...args),
    });
    assert.deepEqual(await client.run('purge', { confirm: () => true }), { kind: 'refused', httpStatus: status, started, body: '' });
    assert.equal(fk.posts.length, 2);
  }
});

test('a 401 gets its retry even when its body never ends', async (t) => {
  const { fk, client } = await start(t, [held(401, 'x'), answer(200, [END])], { headers: () => ({}) });
  assert.deepEqual(await client.run('x'), ended);
  assert.equal(fk.posts.length, 2);
  assert.equal(await left(fk), true);
});

test('another status than 200, 4xx and 5xx is cut off', async (t) => {
  for (const status of [201, 204]) {
    const { client } = await start(t, [answer(status, [])]);
    const result = await client.run('x');
    assert.deepEqual([result.kind, result.started], ['cutOff', true]);
  }
});

test('refused holds the body as it came and only besh fields of the right type', async (t) => {
  const refused = async (body, headers) => {
    const { client } = await start(t, [answer(400, (async function* () { yield body; })(), headers)], { vars: { a: 1, b: 2 } });
    return client.run('x');
  };
  const plain = { kind: 'refused', httpStatus: 400, started: false };
  for (const body of ['', '<html>', 'null', '[1]', '"x"', '{"login":"/in"}', '{"error":1,"where":"x","line":"2","column":0,"denied":["a",1]}']) {
    assert.deepEqual(await refused(body), { ...plain, body });
  }
  const text = (o) => JSON.stringify(o);
  let body = text({ error: 'e', where: 'header', line: 2, column: 1, denied: ['d'] });
  assert.deepEqual(await refused(body), { ...plain, body, ...JSON.parse(body), variable: 'b' });
  for (const at of [{ where: 'header', line: 3 }, { where: 'script', line: 2 }]) {
    body = text(at);
    assert.deepEqual(await refused(body), { ...plain, body, ...at });
  }
  assert.deepEqual(await refused('', { 'Retry-After': '12' }), { ...plain, body: '', retryAfter: 12 });
  assert.deepEqual(await refused('', { 'Retry-After': 'Wed, 21 Oct 2026 07:28:00 GMT' }), { ...plain, body: '' });
  const long = `{"error":"${'x'.repeat(70_000)}"}`;
  assert.deepEqual(await refused(long), { ...plain, body: long.slice(0, 65536) });
});

test('an unusable 428 is refused, nobody is asked, and nothing of it is shown', async (t) => {
  const file = { kind: 'file', name: 'f', upload: UPLOAD };
  const confirm = { kind: 'confirm', name: 'purge', prompt: 'Sure?', token: AUTH };
  for (const body of [
    'x', {}, { missing: {} }, { missing: [], error: AUTH }, { missing: [null] }, { missing: [file, 1] }, { missing: [file, { kind: 'variable' }] },
    { missing: [{ ...file, name: 1 }] }, { missing: [{ ...confirm, name: 1 }] }, { missing: [{ ...confirm, prompt: 1 }] },
    { missing: [{ ...confirm, token: 1 }] }, { missing: [{ ...confirm, token: '' }] }, { missing: [{ ...confirm, token: `${AUTH}\u0085` }] },
    { missing: [confirm, { ...confirm, token: undefined }] },
    { missing: [{ kind: 'variable', name: 'a b' }] }, { missing: [file, { kind: 'variable', name: '__proto__' }] },
    { missing: [{ ...confirm, prompt: 'x'.repeat(1024 * 1024) }] },
  ]) {
    const { fk, client } = await start(t, [answer(428, [body])]);
    const asked = () => assert.fail('asked');
    assert.deepEqual(await client.run('x', { confirm: asked, variable: asked }), { kind: 'refused', httpStatus: 428, started: false, body: '' });
    assert.equal(fk.posts.length, 1);
  }
});

test('a 428 may be longer than another error body', async (t) => {
  const { client } = await start(t, [ask({ prompt: 'x'.repeat(100_000) }), answer(200, [END])]);
  assert.deepEqual(await client.run('x', { confirm: () => true }), ended);
});

test('a file or an unknown kind is unsupported at once', async (t) => {
  const { client } = await start(t, [answer(428, [{ missing: [
    { kind: 'variable', name: 'v' }, { kind: 'file', name: 'f', upload: UPLOAD }, { kind: 'otp', name: 'o', secret: AUTH }] }])]);
  assert.deepEqual(await client.run('x', { variable: () => assert.fail('asked') }),
    { kind: 'unsupported', items: [{ kind: 'file', name: 'f' }, { kind: 'otp', name: 'o' }] });
});

test('variables come first, one at a time, and a confirm beside them is ignored', async (t) => {
  const mixed = answer(428, [{ missing: [{ kind: 'variable', name: 'a' }, { kind: 'confirm', name: 'p', prompt: '', token: 't' }, { kind: 'variable', name: 'b' }] }]);
  const { fk, client } = await start(t, [mixed, answer(200, [END]), mixed]);
  const answers = { a: null, b: { x: [1] } };
  assert.deepEqual(await client.run('x', { variable: async (name) => answers[name], confirm: () => assert.fail('asked') }), ended);
  assert.equal(fk.posts[1].body, 'Var: a=null\nVar: b={"x":[1]}\n\nx');
  assert.deepEqual(await client.run('x', { confirm: () => assert.fail('asked') }),
    { kind: 'declined', items: [{ kind: 'variable', name: 'a' }, { kind: 'variable', name: 'b' }] });
});

test('the texts of a question are one line each', async (t) => {
  const { client } = await start(t, [ask({ name: 'a\n\u001bb', prompt: 'Sure?\n\n  \u202eyes' })]);
  let items;
  await client.run('x', { confirm: (i) => { items = i; return false; } });
  assert.deepEqual(items, [{ command: 'a ?b', prompt: 'Sure? ?yes', repeated: false }]);
});

test('a callback that throws closes the connection and rejects with that error; the client runs again', async (t) => {
  const error = new Error('mine');
  const fail = () => { throw error; };
  const reject = () => Promise.reject(error);
  const variable = answer(428, [{ missing: [{ kind: 'variable', name: 'v' }] }]);
  const stream = (event) => held(200, `${JSON.stringify(event)}\n`);
  for (const throwing of [fail, reject]) {
    for (const [exchange, options] of [[stream(OUT), { onOut: throwing }], [stream({ type: 'err', message: 'm' }), { onErr: throwing }],
      [ask(), { confirm: throwing }], [variable, { variable: throwing }]]) {
      const { fk, client } = await start(t, [exchange, answer(200, [END])]);
      const { signal } = new AbortController();
      await assert.rejects(client.run('x', { ...options, signal }), (e) => e === error);
      if (exchange.res.status === 200) assert.equal(await left(fk), true);
      assert.equal(getEventListeners(signal, 'abort').length, 0);
      assert.deepEqual(await client.run('x'), ended);
      assert.equal(fk.posts.length, 2);
    }
    const { client } = await start(t, [], { headers: throwing });
    await assert.rejects(client.run('x'), (e) => e === error);
  }
});

test('an answer to variable that is not JSON is a TypeError, and nothing is sent', async (t) => {
  const { fk, client } = await start(t, [answer(428, [{ missing: [{ kind: 'variable', name: 'v' }] }])]);
  await assert.rejects(client.run('x', { variable: () => NaN }), TypeError);
  assert.equal(fk.posts.length, 1);
});

/** Runs, cancels at once when `reached` settles, and checks what must hold after every cancel. */
async function cancelled(client, controller, reached, options, started) {
  const { signal } = controller;
  const running = client.run('x', { ...options, signal });
  await reached;
  const before = client.vars;
  controller.abort(new Error('SECRET'));
  assert.deepEqual(await Promise.race([running, wait(1000, 'late', { ref: false })]), { kind: 'cancelled', started });
  assert.equal(getEventListeners(signal, 'abort').length, 0);
  assert.deepEqual(client.vars, before);
}
const quiet = { onOut: () => assert.fail('onOut'), onErr: () => assert.fail('onErr'), confirm: () => assert.fail('confirm'), variable: () => assert.fail('variable') };

test('cancel before the start sends nothing and calls nothing', async (t) => {
  const { fk, client } = await start(t, [answer(200, [END])], { headers: () => assert.fail('headers') });
  assert.deepEqual(await client.run('x', { ...quiet, signal: AbortSignal.abort() }), { kind: 'cancelled', started: false });
  assert.equal(fk.posts.length, 0);
});

test('cancel while headers is pending', async (t) => {
  for (const late of [(g) => g.opened.then(() => ({})), (g) => g.opened.then(() => { throw new Error('late'); })]) {
    const g = gate(), asked = gate();
    let first = true;
    const { fk, client } = await start(t, [answer(200, [END])], { headers: () => {
      if (!first) return {};
      first = false;
      asked.open();
      return late(g);
    } });
    await cancelled(client, new AbortController(), asked.opened, quiet, false);
    g.open();
    await wait(20);
    assert.equal(fk.posts.length, 0);
    assert.deepEqual(await client.run('y'), ended);
  }
});

test('cancel inside headers sends nothing, whatever fetch does with its signal', async () => {
  const controller = new AbortController();
  let calls = 0;
  const client = new BeshClient({
    endpoint: 'http://h/', headers: () => { controller.abort(); return {}; }, fetch: () => { calls++; return never(); },
  });
  assert.deepEqual(await client.run('x', { signal: controller.signal }), { kind: 'cancelled', started: false });
  await wait(20);
  assert.equal(calls, 0);
});

test('cancel while the server is silent closes the connection', async (t) => {
  const { fk, client } = await start(t, [held(200, ''), answer(200, [END])]);
  await cancelled(client, new AbortController(), wait(50), quiet, true);
  assert.equal(await left(fk), true);
  assert.deepEqual(await client.run('y'), ended);
});

test('cancel before the head of the answer', async (t) => {
  const posted = gate();
  const { fk, client } = await start(t, [answer(200, (async function* () { posted.open(); await never(); })())]);
  await cancelled(client, new AbortController(), posted.opened, quiet, true);
  assert.equal(await left(fk), true);
});

test('cancel while an error body arrives', async (t) => {
  for (const [status, started] of [[428, false], [400, false], [500, true]]) {
    const { fk, client } = await start(t, [held(status, '{"missing":')]);
    await cancelled(client, new AbortController(), wait(50), quiet, started);
    assert.equal(await left(fk), true);
  }
});

test('cancel while a question is open: a late answer sends nothing', async (t) => {
  const variables = answer(428, [{ missing: [{ kind: 'variable', name: 'a' }, { kind: 'variable', name: 'b' }] }]);
  for (const [exchange, name, value] of [[ask(), 'confirm', true], [variables, 'variable', 1]]) {
    for (const end of [() => value, () => { throw new Error('late'); }]) {
      const g = gate(), asked = gate();
      let calls = 0, headers = 0;
      const { fk, client } = await start(t, [exchange, answer(200, [END])], { headers: () => { headers++; return {}; } });
      const question = async () => { calls++; asked.open(); await g.opened; return end(); };
      await cancelled(client, new AbortController(), asked.opened, { ...quiet, [name]: question }, false);
      g.open();
      await wait(20);
      assert.deepEqual([fk.posts.length, calls, headers], [1, 1, 1]);
      assert.deepEqual(await client.run('y'), ended);
      assert.equal(fk.posts[1].body, '\ny');
    }
  }
});

test('cancel during a pending onOut with end in the same chunk', async (t) => {
  for (const end of [() => {}, () => { throw new Error('late'); }]) {
    const g = gate(), asked = gate();
    const { client } = await start(t, [answer(200, (async function* () {
      yield [OUT, { type: 'err', message: 'm' }, OUT, { ...END, vars: { a: 2 } }].map((e) => `${JSON.stringify(e)}\n`).join('');
    })())], { vars: { a: 1 } });
    let calls = 0;
    const onOut = async () => { calls++; asked.open(); await g.opened; end(); };
    await cancelled(client, new AbortController(), asked.opened, { ...quiet, onOut }, true);
    client.vars = { a: 3 };
    g.open();
    await wait(20);
    assert.equal(calls, 1);
    assert.deepEqual(client.vars, { a: 3 });
  }
});

test('cancel with only end left changes no variables', async (t) => {
  const g = gate(), asked = gate();
  const { client } = await start(t, [answer(200, [OUT, { ...END, vars: { a: 2 } }])], { vars: { a: 1 } });
  await cancelled(client, new AbortController(), asked.opened, { onOut: () => { asked.open(); return g.opened; } }, true);
  g.open();
  await wait(20);
  assert.deepEqual(client.vars, { a: 1 });
});

test('cancel with a fetch that ignores its signal', async () => {
  for (const status of [200, 401, 428]) {
    const g = gate(), sent = gate();
    let posts = 0, closed = 0, headers = 0;
    const body = () => new ReadableStream({ cancel() { closed++; } });
    const client = new BeshClient({ endpoint: 'http://h/', headers: () => { headers++; return {}; }, fetch: async () => {
      posts++;
      sent.open();
      await g.opened;
      return new Response(body(), { status, headers: { 'Content-Type': 'application/x-ndjson' } });
    } });
    await cancelled(client, new AbortController(), sent.opened, quiet, true);
    g.open();
    await wait(20);
    assert.deepEqual([posts, headers, closed], [1, 1, 1], `${status}`);
  }
});

test('an abort that an earlier listener hides still stops the run', async (t) => {
  const { fk, client } = await start(t, [ask(), answer(200, [END])]);
  const controller = new AbortController();
  controller.signal.addEventListener('abort', (e) => e.stopImmediatePropagation());
  const result = await client.run('x', { signal: controller.signal, confirm: () => { controller.abort(); return true; } });
  assert.deepEqual(result, { kind: 'cancelled', started: false });
  assert.equal(fk.posts.length, 1);
});

test('an abort after the run changes nothing, and no listener is left', async (t) => {
  const controller = new AbortController();
  const { client } = await start(t, [answer(200, [{ ...END, vars: { a: 1 } }]), answer(403), ask(), lost()]);
  for (const kind of ['end', 'refused', 'declined', 'cutOff']) {
    assert.equal((await client.run('x', { signal: controller.signal })).kind, kind);
    assert.equal(getEventListeners(controller.signal, 'abort').length, 0);
  }
  controller.abort();
  assert.deepEqual(client.vars, { a: 1 });
});

test('no result, reason or error repeats a credential', async (t) => {
  const { client } = await start(t, [lost()], { headers: { Authorization: AUTH } });
  assert.doesNotMatch(JSON.stringify(await client.run('x')), /not-secret/);
  const failing = new BeshClient({ endpoint: 'http://h/', fetch: () => { throw new TypeError(AUTH); } });
  const result = await failing.run('x');
  assert.deepEqual([result.kind, result.started], ['cutOff', true]);
  assert.doesNotMatch(result.reason, /not-secret/);
});
