// One test for each numbered rule of docs/js-client/spec.md, as docs/js-client/reconciliation.md amends it.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { BeshClient } from '../dist/index.js';
import { left } from './cases.mjs';
import { answer, fake } from './support.mjs';

const END = { type: 'end', status: 0, vars: {} };
const ended = { kind: 'end', status: 0, vars: {}, skippedFiles: [] };
const ask = (token = 'token-1', item = {}) => answer(428, [{ missing: [{ kind: 'confirm', name: 'purge', prompt: 'Sure?', token, ...item }] }]);
const askVar = (...names) => answer(428, [{ missing: names.map((name) => ({ kind: 'variable', name })) }]);
const lost = () => answer(200, (async function* () { throw new Error('lost'); })()); // the connection breaks before any answer
const start = async (t, exchanges, options = {}) => {
  const fk = await fake(exchanges);
  t.after(() => fk.close());
  return { fk, client: new BeshClient({ endpoint: fk.url, ...options }) };
};
const yes = { confirm: () => true };

test('rule 1: a script is sent again only after an answered 428 and once after a 401', async (t) => {
  const seen = [];
  const headers = (context) => { seen.push(context); return {}; };
  for (const [exchange, kind, started, status] of [
    [answer(500, [{ error: 'internal error' }]), 'refused', true],
    [answer(502, ['<html>']), 'refused', true],
    [answer(503, (async function* () { yield '{"err'; throw new Error('breaks off'); })()), 'refused', true],
    [answer(429, [{ error: 'busy' }], { 'Retry-After': '1' }), 'refused', false],
    [answer(400, [{ error: 'bad', where: 'header', line: 1, column: 1 }]), 'refused', false],
    [lost(), 'cutOff', true],
    [answer(200, ['{"type":"out","record":{}}']), 'cutOff', true],
  ]) {
    const { fk, client } = await start(t, [exchange], { headers, vars: { a: 1 } });
    const result = await client.run('x', yes);
    assert.deepEqual([result.kind, result.started], [kind, started], JSON.stringify(exchange));
    assert.equal(fk.posts.length, 1);
  }
  assert.ok(seen.every((c) => c.unauthorized === false));

  // One retry in the whole run, not one for each POST.
  seen.length = 0;
  const { fk, client } = await start(t, [answer(401), ask(), answer(401, [{ error: 'no' }])], { headers });
  const result = await client.run('x', yes);
  assert.deepEqual([result.kind, result.httpStatus, result.started], ['refused', 401, false]);
  assert.deepEqual(seen, [{ unauthorized: false }, { unauthorized: true }, { unauthorized: false }]);
  assert.equal(fk.posts.length, 3);
  assert.equal(fk.posts[0].body, fk.posts[1].body);

  const fixed = await start(t, [answer(401)], { headers: { Authorization: 'Bearer test-token-not-secret' } });
  assert.equal((await fixed.client.run('x')).kind, 'refused');
  assert.equal(fixed.fk.posts.length, 1);
});

test('rule 1: every POST has an id, by which the server refuses a repeat; only the retry after a 401 keeps it', async (t) => {
  const { fk, client } = await start(t, [answer(401), ask(), answer(200, [END]), answer(200, [END]), answer(409, [{ error: 'again' }])],
    { headers: () => ({ 'besh-request-id': 'fixed' }) });
  await client.run('x', yes);
  await client.complete('x', 1);
  // The repeat was refused because the first may have run.
  const { kind, httpStatus, started } = await client.run('x');
  assert.deepEqual([kind, httpStatus, started], ['refused', 409, true]);
  const ids = fk.posts.map((p) => p.headers['besh-request-id']);
  // The 401 can be the answer to a repeat of a POST that ran; with a new id the retry would run it again.
  assert.equal(ids[0], ids[1]);
  assert.equal(new Set(ids).size, 4);
  for (const id of ids) assert.match(id, /^[0-9a-f]{32}$/);
});

test('rule 2: Confirm is sent only after confirm returned exactly true, with the token of the last 428', async (t) => {
  const items = [{ kind: 'confirm', name: 'purge' }];
  for (const confirm of [undefined, () => false, () => undefined, () => 1, () => 'true', () => ({}), () => new Boolean(true), async () => 'yes']) {
    const { fk, client } = await start(t, [ask()]);
    assert.deepEqual(await client.run('purge', { confirm }), { kind: 'declined', items });
    assert.equal(fk.posts.length, 1);
    assert.doesNotMatch(fk.posts[0].body, /Confirm/);
  }
  const { fk, client } = await start(t, [ask('one'), ask('two'), askVar('v'), answer(200, [END])]);
  assert.equal((await client.run('purge', { confirm: async () => true, variable: () => 1 })).kind, 'end');
  assert.deepEqual(fk.posts.map((p) => p.body), ['\npurge', 'Confirm: one\n\npurge', 'Confirm: two\n\npurge', 'Var: v=1\n\npurge']);
});

test('rule 3: the confirmed request is identical to the one asked about', async (t) => {
  const { fk, client } = await start(t, [ask(), answer(200, [END])], { vars: { id: 1, list: [1] } });
  const options = { set: ['errexit', 'nounset'], render: 'text', confirm: () => {
    client.vars = { id: 2, other: 3 };
    options.set.push('pipefail');
    options.set = [];
    options.render = undefined;
    return true;
  } };
  assert.deepEqual(await client.run('purge $id', options), ended);
  const headers = 'Var: id=1\nVar: list=[1]\nSet: errexit nounset\nRender: text\n';
  assert.deepEqual(fk.posts.map((p) => p.body), [`${headers}\npurge $id`, `${headers}Confirm: token-1\n\npurge $id`]);
});

test('rule 4: an expired token asks again, and the fifth 428 is declined', async (t) => {
  const { fk, client } = await start(t, [ask('t1'), askVar('v'), ask('t2'), ask('t3'), ask('t4')]);
  const asked = [];
  const result = await client.run('purge', { confirm: (items) => { asked.push(...items); return true; }, variable: () => 1 });
  assert.deepEqual(result, { kind: 'declined', items: [{ kind: 'confirm', name: 'purge' }] });
  assert.deepEqual(asked.map((i) => i.repeated), [false, true, true]);
  assert.equal(fk.posts.length, 5);
});

test('rule 5: end replaces the variables, and nothing else changes them', async (t) => {
  const { client } = await start(t, [
    answer(200, ['{"type":"end","status":0,"vars":{"b":9007199254740993,"1x":1,"__proto__":{"x":1}}}']),
    answer(200, ['{"type":"out","record":{}}']), answer(403), askVar('c', 'd'),
  ], { vars: { a: 1 } });
  const { vars } = await client.run('x');
  assert.deepEqual(vars, { b: 9007199254740992 });
  assert.deepEqual(client.vars, vars);
  vars.b = 0;
  for (const kind of ['cutOff', 'refused', 'declined']) {
    assert.equal((await client.run('x', { variable: (name) => (name === 'c' ? 1 : undefined) })).kind, kind);
    assert.deepEqual(client.vars, { b: 9007199254740992 });
  }
  for (const name of ['1x', 'a b', '__proto__']) assert.throws(() => { client.vars = JSON.parse(`{"${name}":1}`); }, TypeError);
});

test('rule 6: nothing can add a header line', async (t) => {
  const { fk, client } = await start(t, [answer(200, [END]), ask('t\nVar: a=1')], { vars: { a: 'x\r\nConfirm: y' } });
  await assert.rejects(client.run('x', { set: ['errexit\nConfirm: y'] }), TypeError);
  assert.throws(() => { client.vars = { 'a\nb': 1 }; }, TypeError);
  assert.equal(fk.posts.length, 0);
  await client.run('x');
  assert.equal(fk.posts[0].body, 'Var: a="x\\r\\nConfirm: y"\n\nx');
  const result = await client.run('x', { confirm: () => assert.fail('asked') });
  assert.deepEqual(result, { kind: 'refused', httpStatus: 428, started: false, body: '' });
  assert.equal(fk.posts.length, 2);
});

test('rule 7: a redirect is not followed', async (t) => {
  const target = await start(t, [answer(200, [END])]);
  for (const status of [302, 307]) {
    const { fk, client } = await start(t, [answer(status, [], { Location: target.fk.url })]);
    const result = await client.run('x');
    assert.deepEqual([result.kind, result.started], ['cutOff', true]);
    assert.equal(fk.posts.length, 1);
  }
  assert.equal(target.fk.posts.length, 0);
});

test('rule 8: a 200 of another content type is cut off', async (t) => {
  for (const type of ['text/html', 'application/json', 'application/x-ndjson-seq', '']) {
    const { client } = await start(t, [answer(200, [END], type ? { 'Content-Type': type } : {})]);
    const result = await client.run('x', { onOut: () => assert.fail('called') });
    assert.deepEqual([result.kind, result.started], ['cutOff', true], type);
  }
  const { client } = await start(t, [answer(200, [END], { 'Content-Type': 'Application/X-NDJSON ; charset=utf-8' })]);
  assert.deepEqual(await client.run('x'), ended);
});

test('rule 9: the chunks do not matter, and unknown events and what follows end are ignored', async () => {
  const text = '{"type":"ping"}\n{"type":"news"}\n{"type":"detached","id":"j"}\n{"type":"candidate","text":"a","description":""}\n'
    + '{"type":"localFile"}\n{"type":"out","record":{"s":"ž😀"}}\n{"type":"end","status":2,"vars":{}}\nnot json\n{"type":"out","record":{}}';
  const bodies = [text, JSON.stringify(END), JSON.stringify(END).slice(0, -1)];
  // Not over HTTP, which joins small chunks.
  const fetch = async () => new Response(ReadableStream.from(Array.from(Buffer.from(bodies.shift()), (b) => Uint8Array.of(b))),
    { headers: { 'Content-Type': 'application/x-ndjson' } });
  const client = new BeshClient({ endpoint: 'http://h/', fetch });
  const seen = [];
  assert.deepEqual(await client.run('x', { onOut: (r) => { seen.push(r); } }), { ...ended, status: 2 });
  assert.deepEqual(seen, [{ s: 'ž😀' }]);
  assert.deepEqual(await client.run('x'), ended);
  assert.equal((await client.run('x')).kind, 'cutOff');
});

test('rule 10: a hostile stream ends the run', async (t) => {
  const deep = `{"type":"out","record":{"a":${'['.repeat(70)}${']'.repeat(70)}}}`;
  const long = JSON.stringify({ type: 'out', record: { a: 'SECRET'.repeat(200_000) } });
  for (const line of [deep, long, 'SECRET', '[]', '{"type":"out","record":1}', '{"type":"err"}', '{"type":"end","status":"0","vars":{}}']) {
    const { client } = await start(t, [answer(200, [line, END])]);
    const result = await client.run('x', { onOut: () => assert.fail('called') });
    assert.deepEqual([result.kind, result.started], ['cutOff', true], line.slice(0, 40));
    assert.doesNotMatch(result.reason, /SECRET/);
  }
  const { client } = await start(t, [answer(200, [deep, long, END])], { limits: { line: 2_000_000, depth: 80 } });
  assert.deepEqual(await client.run('x'), ended);
});

test('rule 11: one run at a time', async (t) => {
  const { fk, client } = await start(t, [answer(200, [{ type: 'out', record: {} }, END]), answer(200, [END])]);
  let second;
  await client.run('x', { onOut: async () => { second = await client.run('y').catch((e) => e); } });
  assert.ok(second instanceof TypeError);
  assert.equal(fk.posts.length, 1);
  assert.deepEqual(await client.run('z'), ended);
});

test('rule 12: cancelling closes the connection and ends the callbacks', async (t) => {
  let more;
  const { fk, client } = await start(t, [answer(200, (async function* () {
    yield '{"type":"out","record":{"n":1}}\n{"type":"out","record":{"n":2}}\n';
    await new Promise((r) => { more = r; });
  })())], { vars: { a: 1 } });
  t.after(() => more());
  const controller = new AbortController();
  let calls = 0;
  const result = await client.run('x', { signal: controller.signal, onOut: () => { calls++; controller.abort(); } });
  assert.deepEqual(result, { kind: 'cancelled', started: true });
  assert.equal(await left(fk), true);
  assert.equal(calls, 1);
  assert.deepEqual(client.vars, { a: 1 });
});
