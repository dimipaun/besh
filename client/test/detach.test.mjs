import assert from 'node:assert/strict';
import { test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { BeshClient } from '../dist/index.js';
import { left } from './cases.mjs';
import { answer, fake } from './support.mjs';

const END = { type: 'end', status: 0, vars: { a: 2 } };
const JOB = { type: 'detached', id: 'job-1' };
const detached = { kind: 'detached', id: 'job-1' };
const text = (...events) => events.map((e) => `${JSON.stringify(e)}\n`).join('');
const missing = (...items) => answer(428, [{ missing: items }]);
const confirmation = { kind: 'confirm', name: 'purge', prompt: 'Sure?', token: 'token-1' };
/** An answer that breaks off after `sent`; without it, before any head. */
const breaks = (sent) => answer(200, (async function* () { if (sent !== undefined) yield sent; throw new Error('lost'); })());
const start = async (t, exchanges, options = {}) => {
  const fk = await fake(exchanges);
  t.after(() => fk.close());
  return { fk, client: new BeshClient({ endpoint: fk.url, vars: { a: 1 }, ...options }) };
};

test('every POST of a detached run carries Detach, and the variables stay', async (t) => {
  const { fk, client } = await start(t,
    [answer(401), missing({ kind: 'variable', name: 'b' }), missing(confirmation), answer(200, [JOB, END])], { headers: () => ({}) });
  const options = { detach: true, set: ['errexit'], variable: () => 5, confirm: () => { options.detach = false; return true; } };
  assert.deepEqual(await client.run('purge', options), detached);
  assert.deepEqual(fk.posts.map(({ body }) => body), [
    'Var: a=1\nSet: errexit\nDetach: true\n\npurge',
    'Var: a=1\nSet: errexit\nDetach: true\n\npurge',
    'Var: a=1\nVar: b=5\nSet: errexit\nDetach: true\n\npurge',
    'Var: a=1\nVar: b=5\nSet: errexit\nDetach: true\nConfirm: token-1\n\npurge',
  ]);
  assert.deepEqual(client.vars, { a: 1 });
});

test('the detached event settles the run, whatever comes after it', { timeout: 5000 }, async (t) => {
  const silent = answer(200, (async function* () { yield text(JOB); await new Promise(() => {}); })());
  // A break right behind the event could overtake it.
  const breaksLater = answer(200, (async function* () { yield text(JOB); await wait(20); throw new Error('lost'); })());
  for (const exchange of [silent, breaksLater, answer(200, [JOB]), answer(200, [JOB, 'junk']), answer(200, [JOB, { ...JOB, id: '2' }])]) {
    const { fk, client } = await start(t, [exchange]);
    assert.deepEqual(await client.run('x', { detach: true }), detached);
    if (exchange === silent) assert.equal(await left(fk), true);
    assert.deepEqual(client.vars, { a: 1 });
  }
});

test('rule 13: without a detached event the job may exist, and nothing is sent again', async (t) => {
  for (const exchange of [breaks(), breaks(''), breaks('{"type":"detached",'), answer(200), answer(200, [END]), answer(200, [END, JOB]),
    answer(200, [{ type: 'detached', id: 1 }, JOB]), answer(200, ['ok'], { 'Content-Type': 'text/html' })]) {
    const { fk, client } = await start(t, [missing(confirmation), exchange], { headers: () => ({}) });
    const { reason, ...result } = await client.run('x', { detach: true, confirm: () => true });
    assert.deepEqual(result, { kind: 'cutOff', started: true });
    assert.equal(typeof reason, 'string');
    assert.equal(fk.posts.length, 2);
    assert.deepEqual(client.vars, { a: 1 });
  }
});

test('a refused detached run started nothing after a 4xx only', async (t) => {
  for (const [status, started] of [[400, false], [403, false], [429, false], [500, true], [502, true]]) {
    const { fk, client } = await start(t, [answer(status)]);
    assert.deepEqual(await client.run('x', { detach: true }), { kind: 'refused', httpStatus: status, started, body: '' });
    assert.equal(fk.posts.length, 1);
  }
});

test('a detached run is cancelled like any other', async (t) => {
  const { client } = await start(t, [answer(200, [{ type: 'err', message: 'm' }, JOB])]);
  const controller = new AbortController();
  const options = { detach: true, signal: controller.signal, onErr: () => controller.abort() };
  assert.deepEqual(await client.run('x', options), { kind: 'cancelled', started: true });
});

test('a script that ends in & is detached without the option, as soon as the event arrives', { timeout: 5000 }, async (t) => {
  const silent = answer(200, (async function* () { yield text(JOB); await new Promise(() => {}); })());
  for (const exchange of [answer(200, [JOB, END]), silent]) {
    const { fk, client } = await start(t, [missing({ kind: 'variable', name: 'b' }), exchange]);
    assert.deepEqual(await client.run('x &', { variable: () => 5 }), detached);
    assert.deepEqual(fk.posts.map(({ body }) => body), ['Var: a=1\n\nx &', 'Var: a=1\nVar: b=5\n\nx &']);
    assert.deepEqual(client.vars, { a: 1 });
  }
});

test('a normal run sends no Detach, and without a detached event it is an end', async (t) => {
  const { fk, client } = await start(t, [answer(200, [END])]);
  assert.deepEqual(await client.run('x', { detach: false }), { kind: 'end', status: 0, vars: { a: 2 }, skippedFiles: [] });
  assert.equal(fk.posts[0].body, 'Var: a=1\n\nx');
});
