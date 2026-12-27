import assert from 'node:assert/strict';
import { getEventListeners } from 'node:events';
import { test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { BeshClient } from '../dist/index.js';
import { left } from './cases.mjs';
import { answer, fake } from './support.mjs';

const END = { type: 'end', status: 0, vars: {} };
const OUT = { type: 'out', record: { n: 1 } };
const candidate = (text) => ({ type: 'candidate', text, description: `about ${text}` });
const candidates = (...texts) => ({ kind: 'candidates', candidates: texts.map((text) => ({ text, description: `about ${text}` })), localFile: false });
const breaks = (sent) => answer(200, (async function* () { if (sent !== undefined) yield sent; throw new Error('lost'); })());
const held = (status, sent) => answer(status, (async function* () { yield sent; await new Promise(() => {}); })());
const start = async (t, exchanges, options = {}) => {
  const fk = await fake(exchanges);
  t.after(() => fk.close());
  return { fk, client: new BeshClient({ endpoint: fk.url, vars: { a: 1 }, ...options }) };
};

test('a completion sends its offset, 0 included, and the variables, which it never changes', async (t) => {
  const { fk, client } = await start(t, [answer(200, [candidate('users'), candidate('\u001b'), { ...END, vars: { a: 2 } }]), answer(200, [END]), answer(200, [END])]);
  assert.deepEqual(await client.complete('users', 0), candidates('users', '\u001b'));
  assert.deepEqual(await client.complete('users | c', 9, {}), candidates());
  assert.deepEqual(await client.complete('', 0), candidates());
  assert.deepEqual(fk.posts.map(({ body }) => body), ['Var: a=1\nComplete: 0\n\nusers', 'Var: a=1\nComplete: 9\n\nusers | c', 'Var: a=1\nComplete: 0\n\n']);
  assert.deepEqual(client.vars, { a: 1 });
});

test('a wrong use rejects before anything is sent', async (t) => {
  const { fk, client } = await start(t, [answer(200, [END])], { headers: () => assert.fail('called') });
  for (const args of [['ls'], ['ls', null], ['ls', NaN], ['ls', '1'], ['ls', ''], ['ls', -1], ['ls', 3], ['ls', 0.5], ['ls', Infinity], ['ls', true],
    ['ls', [1]], [undefined, 0], [['ls'], 0], ['ls', 0, { signal: {} }]]) {
    await assert.rejects(client.complete(...args), TypeError, JSON.stringify(args));
  }
  await wait(20);
  assert.equal(fk.posts.length, 0);
});

test('a hostile stream gives at most 200 candidates and nothing of another kind', async (t) => {
  const names = Array.from({ length: 300 }, (_, i) => `c${i}`);
  const { client } = await start(t, [
    answer(200, [OUT, { type: 'err', message: 'm' }, { type: 'file', name: 'f', download: 'https://h.example/not-secret' },
      { type: 'detached', id: '1' }, { type: 'ping' }, ...names.map(candidate), { type: 'localFile' }, END, candidate('late')]),
  ]);
  assert.deepEqual(await client.complete('x', 1), { ...candidates(...names.slice(0, 200)), localFile: true });
});

test('a completion that breaks off or is no besh answer is cut off, and nothing started', async (t) => {
  for (const exchange of [breaks(), breaks(`${JSON.stringify(candidate('a'))}\n`), answer(200, [candidate('a')]), answer(200, [{ type: 'localFile' }]), answer(200, [{ type: 'candidate', text: 1 }, END]),
    answer(200, ['ok'], { 'Content-Type': 'text/html' }), answer(302, [], { Location: '/besh' })]) {
    const { fk, client } = await start(t, [exchange], { headers: () => ({}) });
    const { reason, ...result } = await client.complete('x', 1);
    assert.deepEqual(result, { kind: 'cutOff', started: false });
    assert.equal(typeof reason, 'string');
    assert.equal(fk.posts.length, 1);
  }
});

test('a refused completion started nothing, even with a 5xx', async (t) => {
  const { client } = await start(t, [
    answer(500, ['oops']), answer(400, [{ error: 'bad', where: 'header', line: 1, column: 1 }]), answer(429, [], { 'Retry-After': '1' }),
  ]);
  assert.deepEqual(await client.complete('x', 1), { kind: 'refused', httpStatus: 500, started: false, body: 'oops\n' });
  const { body, ...bad } = await client.complete('x', 1);
  assert.deepEqual(bad, { kind: 'refused', httpStatus: 400, started: false, error: 'bad', where: 'header', line: 1, column: 1, variable: 'a' });
  assert.deepEqual(await client.complete('x', 1), { kind: 'refused', httpStatus: 429, started: false, body: '', retryAfter: 1 });
});

test('a 428 to a completion is refused without its body, and never resolved', async (t) => {
  for (const item of [{ kind: 'file', name: 'f', upload: 'https://h.example/not-secret' }, { kind: 'variable', name: 'b' },
    { kind: 'confirm', name: 'purge', prompt: 'Sure?', token: 'token-1' }]) {
    const { fk, client } = await start(t, [answer(428, [{ missing: [item], error: 'not-secret' }])]);
    const never = () => assert.fail('asked');
    assert.deepEqual(await client.complete('x', 1, { confirm: never, variable: never }), { kind: 'refused', httpStatus: 428, started: false, body: '' });
    assert.equal(fk.posts.length, 1);
  }
  const { client } = await start(t, [held(428, '{"missing":')]);
  assert.equal((await client.complete('x', 1)).httpStatus, 428); // it does not wait for the body
});

test('a 401 is retried once, with the same body', async (t) => {
  const seen = [];
  const headers = (context) => { seen.push(context.unauthorized); return {}; };
  const { fk, client } = await start(t, [answer(401), answer(200, [candidate('a'), END]), answer(401), answer(401)], { headers });
  assert.deepEqual(await client.complete('x', 1), candidates('a'));
  assert.deepEqual(await client.complete('x', 1), { kind: 'refused', httpStatus: 401, started: false, body: '' });
  assert.deepEqual(seen, [false, true, false, true]);
  assert.deepEqual(new Set(fk.posts.map(({ body }) => body)), new Set(['Var: a=1\nComplete: 1\n\nx']));
  assert.equal(fk.posts.length, 4);
});

test('a cancelled completion closes its connection and started nothing', async (t) => {
  const { fk, client } = await start(t, [held(200, `${JSON.stringify(candidate('a'))}\n`), answer(200, [END])]);
  assert.deepEqual(await client.complete('x', 1, { signal: AbortSignal.abort() }), { kind: 'cancelled', started: false });
  assert.equal(fk.posts.length, 0);
  const controller = new AbortController();
  const completing = client.complete('x', 1, { signal: controller.signal });
  await wait(50);
  controller.abort();
  assert.deepEqual(await Promise.race([completing, wait(1000, 'late', { ref: false })]), { kind: 'cancelled', started: false });
  assert.equal(await left(fk), true);
  assert.equal(getEventListeners(controller.signal, 'abort').length, 0);
  assert.deepEqual(await client.complete('x', 1), candidates());
});

test('a completion during a run leaves the run alone', { timeout: 5000 }, async (t) => {
  const file = { type: 'file', name: 'f', download: 'https://h.example/not-secret' };
  const { fk, client } = await start(t, [
    answer(200, [OUT, { ...END, vars: { a: 2 } }]),
    answer(200, [OUT, { type: 'err', message: 'm' }, file, candidate('c'), { ...END, vars: { a: 9 } }]), breaks(), held(200, ''),
  ]);
  const seen = [];
  const result = await client.run('x', {
    onErr: () => assert.fail('onErr'),
    onOut: async (record) => {
      seen.push(record);
      assert.deepEqual(await client.complete('c', 1), candidates('c'));
      assert.equal((await client.complete('c', 1)).kind, 'cutOff');
      assert.equal((await client.complete('c', 1, { signal: AbortSignal.timeout(50) })).kind, 'cancelled');
      assert.deepEqual(client.vars, { a: 1 });
      await assert.rejects(client.run('y'), TypeError); // still running
    },
  });
  assert.deepEqual(result, { kind: 'end', status: 0, vars: { a: 2 }, skippedFiles: [] });
  assert.deepEqual(seen, [{ n: 1 }]);
  assert.deepEqual(client.vars, { a: 2 });
  assert.equal(fk.posts.length, 4);
});

test('a run may start and end during a completion', async (t) => {
  let open;
  const opened = new Promise((r) => { open = r; });
  const { client } = await start(t, [
    answer(200, (async function* () { yield ''; await opened; yield `${JSON.stringify(candidate('c'))}\n${JSON.stringify(END)}\n`; })()),
    answer(200, [{ ...END, vars: { a: 2 } }]),
  ]);
  const completing = client.complete('c', 1);
  await wait(50);
  assert.equal((await client.run('x')).kind, 'end');
  open();
  assert.deepEqual(await completing, candidates('c'));
  assert.deepEqual(client.vars, { a: 2 });
});
