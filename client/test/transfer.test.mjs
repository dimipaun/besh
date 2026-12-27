// The core's side of file transfer, with a stub in place of the disk.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { BeshClient } from '../dist/index.js';
import { answer, fake, loadFixtures } from './support.mjs';

const AUTH = 'Bearer test-token-not-secret';
const URL_ = 'https://h.example/stage/test-url-not-secret';
const END = { type: 'end', status: 0, vars: {} };
const ended = { kind: 'end', status: 0, vars: {}, skippedFiles: [], files: [] };
const fileItem = (name, n = 1) => ({ kind: 'file', name, upload: `${URL_}-${n}` });
const confirmItem = { kind: 'confirm', name: 'purge', prompt: 'Sure?', token: 'token-1' };
const missing = (...items) => answer(428, [{ missing: items }]);
const expired = (file) => answer(400, [{ error: 'invalid file handle', where: 'header', file }]);
const fileEvent = (name) => ({ type: 'file', name, download: `${URL_}-down` });
const NOT_INPUT = 'the script does not name it as an input';
const NOT_TARGET = 'the script does not name it as a target';

/** Names `inputs` and `targets`, and records its calls. `reasons` maps a name to what its transfer gives. */
const stub = ({ inputs = [], targets = [], reasons = {} } = {}) => {
  const calls = [], contexts = [];
  const transfer = (what) => async (name, url, context) => {
    calls.push([what, name, url]);
    contexts.push(context);
    return typeof reasons[name] === 'function' ? reasons[name]() : reasons[name];
  };
  return { calls, contexts, typed: () => ({ inputs: new Set(inputs), targets: new Set(targets) }), upload: transfer('upload'), download: transfer('download') };
};
const start = async (t, exchanges, files, options = {}) => {
  const fk = await fake(exchanges);
  t.after(() => fk.close());
  return { fk, client: new BeshClient({ endpoint: fk.url, files, ...options }) };
};
const noAsk = { confirm: () => assert.fail('confirm'), variable: () => assert.fail('variable') };

test('files must have the three functions', () => {
  for (const files of [null, 1, 'x', {}, { ...stub(), typed: 1 }, { ...stub(), upload: undefined }, { ...stub(), download: undefined }]) {
    assert.throws(() => new BeshClient({ endpoint: 'http://h/', files }), TypeError);
  }
});

test('without files, a file item is unsupported and end has no files key', async (t) => {
  const { client } = await start(t, [missing({ ...fileItem('f'), upload: 'ftp://h/' }), answer(200, [fileEvent('o'), END])]);
  assert.deepEqual(await client.run('x'), { kind: 'unsupported', items: [{ kind: 'file', name: 'f' }] });
  assert.deepEqual(await client.run('x'), { kind: 'end', status: 0, vars: {}, skippedFiles: ['o'] });
});

test('an upload is followed by the same script with its File header', async (t) => {
  for (const [name, input] of [['02-missing-file', './users.csv'], ['04-confirm', './old.csv']]) {
    const exchanges = loadFixtures().get(name);
    const files = stub({ inputs: [input] });
    const { fk, client } = await start(t, exchanges, files, { headers: { Authorization: AUTH } });
    const result = await client.run(exchanges[0].req.body.slice(1).join('\n'), { confirm: () => true });
    assert.deepEqual(result, ended);
    assert.deepEqual(fk.failures, []);
    assert.equal(fk.posts.length, exchanges.length);
    assert.deepEqual(files.calls.map(([what, path]) => [what, path]), [['upload', input]]);
    assert.equal(files.contexts[0].endpoint, fk.url);
    assert.ok(files.contexts[0].signal instanceof AbortSignal);
  }
});

test('only unknown kinds are unsupported', async (t) => {
  const files = stub({ inputs: ['f'] });
  const { client } = await start(t, [missing(fileItem('f'), { kind: 'otp', name: 'o' })], files);
  assert.deepEqual(await client.run('x', noAsk), { kind: 'unsupported', items: [{ kind: 'otp', name: 'o' }] });
  assert.deepEqual(files.calls, []);
});

test('an upload URL that is not allowed makes the 428 unusable', async (t) => {
  for (const upload of [undefined, 1, '', '/stage/x', 'ftp://h/x', 'file:///x', 'https://u@h/x', 'https://u:p@h/x']) {
    const files = stub({ inputs: ['f', 'g'] });
    const { client } = await start(t, [missing(fileItem('g'), { ...fileItem('f'), upload })], files);
    assert.deepEqual(await client.run('x', noAsk), { kind: 'refused', httpStatus: 428, started: false, body: '' });
    assert.deepEqual(files.calls, []);
  }
});

test('a 428 that names one file twice is unusable', async (t) => {
  const files = stub({ inputs: ['f', 'g'] });
  const twice = missing(fileItem('f', 1), { kind: 'variable', name: 'v' }, fileItem('f', 2));
  const { fk, client } = await start(t, [twice], files);
  assert.deepEqual(await client.run('x', noAsk), { kind: 'refused', httpStatus: 428, started: false, body: '' });
  assert.deepEqual([files.calls, fk.posts.length], [[], 1]);

  const two = await start(t, [missing(fileItem('f', 1), fileItem('g', 2)), answer(200, [END])], files);
  assert.deepEqual(await two.client.run('x'), ended);
  assert.deepEqual(files.calls.map(([, name]) => name), ['f', 'g']);
});

test('without files or with detach, a file named twice is unsupported and listed twice', async (t) => {
  const file = { kind: 'file', name: 'f' };
  for (const [files, options] of [[undefined, {}], [stub({ inputs: ['f'] }), { detach: true }]]) {
    const { client } = await start(t, [missing(fileItem('f', 1), fileItem('f', 2))], files);
    assert.deepEqual(await client.run('x', options), { kind: 'unsupported', items: [file, file] });
  }
});

test('an upload URL cannot add a header line', async (t) => {
  const { fk, client } = await start(t, [missing({ ...fileItem('f'), upload: 'https://h.example/a\r\nConfirm: b' }), answer(200, [END])], stub({ inputs: ['f'] }));
  await client.run('x');
  assert.equal(fk.posts[1].body, 'File: f=https://h.example/aConfirm:%20b\n\nx');
});

test('variables are asked first, then the files go up in order, and a confirm beside them is ignored', async (t) => {
  const files = stub({ inputs: ['b', 'a'] });
  const { fk, client } = await start(t, [missing(fileItem('b', 1), confirmItem, { kind: 'variable', name: 'v' }, fileItem('a', 2)), answer(200, [END])], files);
  assert.deepEqual(await client.run('x', { ...noAsk, variable: () => { assert.deepEqual(files.calls, []); return 1; } }), ended);
  assert.deepEqual(files.calls, [['upload', 'b', `${URL_}-1`], ['upload', 'a', `${URL_}-2`]]);
  assert.equal(fk.posts[1].body, `Var: v=1\nFile: b=${URL_}-1\nFile: a=${URL_}-2\n\nx`);
});

test('a rejected Var after a File header is still named', async (t) => {
  const { client } = await start(t, [missing(fileItem('f')), answer(400, [{ error: 'bad', where: 'header', line: 2, column: 1 }])],
    stub({ inputs: ['f'] }), { vars: { a: 1, b: 2 } });
  const result = await client.run('x');
  assert.deepEqual([result.kind, result.variable], ['refused', 'b']);
});

test('an expired upload is uploaded again and confirmed again', async (t) => {
  const files = stub({ inputs: ['f'] });
  const { fk, client } = await start(t, [missing(fileItem('f', 1)), missing(confirmItem), expired('f'),
    missing(fileItem('f', 2)), missing({ ...confirmItem, token: 'token-2' }), answer(200, [END])], files);
  const repeated = [];
  assert.deepEqual(await client.run('x', { confirm: ([item]) => { repeated.push(item.repeated); return true; } }), ended);
  assert.deepEqual(files.calls.map((c) => c[2]), [`${URL_}-1`, `${URL_}-2`]);
  assert.deepEqual(repeated, [false, true]);
  assert.deepEqual(fk.posts.map((p) => p.body), ['\nx', `File: f=${URL_}-1\n\nx`, `File: f=${URL_}-1\nConfirm: token-1\n\nx`, '\nx',
    `File: f=${URL_}-2\n\nx`, `File: f=${URL_}-2\nConfirm: token-2\n\nx`]);
});

test('a 400 is final unless it rejects the header of a file this run uploaded', async (t) => {
  for (const body of [{ where: 'header', file: 'g' }, { where: 'script', file: 'f' }, { file: 'f' }, { where: 'header', file: ['f'] }]) {
    const { fk, client } = await start(t, [missing(fileItem('f')), answer(400, [body])], stub({ inputs: ['f', 'g'] }));
    const result = await client.run('x');
    assert.deepEqual([result.kind, result.httpStatus, result.started], ['refused', 400, false]);
    assert.equal(fk.posts.length, 2);
  }
});

test('an endless file request stops after 5 posts', async (t) => {
  const files = stub({ inputs: ['f'] });
  const failed = { kind: 'fileFailed', name: 'f', reason: 'the server kept asking for it' };
  const { fk, client } = await start(t, Array.from({ length: 6 }, () => missing(fileItem('f'))), files);
  assert.deepEqual(await client.run('x'), failed);
  assert.deepEqual([fk.posts.length, files.calls.length], [5, 4]);

  // Only a 428 counts, so an expiry between any two of them does not end the run early, nor keep it going.
  const both = await start(t, Array.from({ length: 12 }, (_, i) => (i % 2 ? expired('f') : missing(fileItem('f')))), stub({ inputs: ['f'] }));
  assert.deepEqual(await both.client.run('x'), failed);
  assert.equal(both.fk.posts.length, 9);

  const mixed = await start(t, Array.from({ length: 5 }, () => missing(fileItem('f'), { kind: 'variable', name: 'v' })), stub({ inputs: ['f'] }));
  assert.deepEqual(await mixed.client.run('x', { variable: () => 1 }), { kind: 'declined', items: [{ kind: 'variable', name: 'v' }] });
});

test('a file the script does not name is never uploaded or fetched', async (t) => {
  const files = stub({ inputs: ['in'], targets: ['out'] });
  for (const name of ['other', 'out', './in']) {
    // One bad name stops the uploads before it too, and no variable is asked for.
    const { fk, client } = await start(t, [missing({ kind: 'variable', name: 'v' }, fileItem('in'), fileItem(name))], files);
    assert.deepEqual(await client.run('x', noAsk), { kind: 'fileFailed', name, reason: NOT_INPUT });
    assert.equal(fk.posts.length, 1);
  }
  const { client } = await start(t, [answer(200, [fileEvent('in'), fileEvent('../out'), fileEvent('in'), END])], files);
  assert.deepEqual(await client.run('x'), { ...ended, skippedFiles: ['in', '../out'],
    files: [{ name: 'in', saved: false, reason: NOT_TARGET }, { name: '../out', saved: false, reason: NOT_TARGET }] });
  assert.deepEqual(files.calls, []);
});

test('a target is fetched once, also after 200 names that are not targets', async (t) => {
  const files = stub({ targets: ['out'] });
  const others = Array.from({ length: 300 }, (_, i) => fileEvent(`f${i}`));
  const { client } = await start(t, [answer(200, [...others, fileEvent('out'), fileEvent('out'), END])], files);
  const result = await client.run('x');
  assert.deepEqual(files.calls, [['download', 'out', `${URL_}-down`]]);
  assert.equal(result.files.length, 201);
  assert.deepEqual(result.files.at(-1), { name: 'out', saved: true });
  assert.deepEqual(result.skippedFiles, others.slice(0, 200).map((e) => e.name));
});

test('a declined variable uploads nothing', async (t) => {
  const files = stub({ inputs: ['f'] });
  const { fk, client } = await start(t, [missing(fileItem('f'), { kind: 'variable', name: 'v' })], files);
  assert.deepEqual(await client.run('x'), { kind: 'declined', items: [{ kind: 'variable', name: 'v' }] });
  assert.deepEqual([files.calls, fk.posts.length], [[], 1]);
});

test('a failed upload posts nothing more', async (t) => {
  const files = stub({ inputs: ['f', 'g'], reasons: { f: 'the upload failed' } });
  const { fk, client } = await start(t, [missing(fileItem('f'), fileItem('g'))], files);
  assert.deepEqual(await client.run('x'), { kind: 'fileFailed', name: 'f', reason: 'the upload failed' });
  assert.deepEqual([files.calls.length, fk.posts.length], [1, 1]);
});

test('a failed download keeps the status of end', async (t) => {
  const files = stub({ targets: ['a', 'b'], reasons: { a: 'it exists already' } });
  const { client } = await start(t, [answer(200, [fileEvent('a'), fileEvent('b'), { ...END, status: 3, vars: { z: 1 } }])], files);
  assert.deepEqual(await client.run('x'), { kind: 'end', status: 3, vars: { z: 1 }, skippedFiles: ['a'],
    files: [{ name: 'a', saved: false, reason: 'it exists already' }, { name: 'b', saved: true }] });
});

test('an error of the transfer rejects the run with that error', async (t) => {
  const error = new Error('mine');
  const files = stub({ inputs: ['f'], targets: ['f'], reasons: { f: () => { throw error; } } });
  const { client } = await start(t, [missing(fileItem('f')), answer(200, [fileEvent('f'), END])], files);
  for (let i = 0; i < 2; i++) await assert.rejects(client.run('x'), (e) => e === error);
});

test('cancelling during an upload gives started false, during a download started true', async (t) => {
  for (const [exchange, started] of [[missing(fileItem('a'), fileItem('b')), false], [answer(200, [fileEvent('a'), fileEvent('b'), END]), true]]) {
    const controller = new AbortController();
    let finish;
    const files = stub({ inputs: ['a', 'b'], targets: ['a', 'b'], reasons: { a: () => {
      setImmediate(() => controller.abort());
      return new Promise((r) => { finish = r; });
    } } });
    const { fk, client } = await start(t, [exchange], files);
    assert.deepEqual(await client.run('x', { signal: controller.signal }), { kind: 'cancelled', started });
    assert.equal(files.contexts[0].signal.aborted, true);
    finish();
    await wait(20);
    assert.deepEqual([files.calls.length, fk.posts.length], [1, 1]);
  }
});

test('a cut-off after a download is cutOff', async (t) => {
  const files = stub({ targets: ['out'] });
  const { client } = await start(t, [answer(200, [fileEvent('out')])], files);
  const result = await client.run('x');
  assert.deepEqual([result.kind, result.started, files.calls.length], ['cutOff', true, 1]);
});

for (const [what, exchange, expected] of [
  ['a 428', missing(fileItem('f')), { kind: 'unsupported', items: [{ kind: 'file', name: 'f' }] }],
  ['a file event', answer(200, [fileEvent('f'), { type: 'detached', id: 'job-1' }, END]), { kind: 'detached', id: 'job-1' }],
]) {
  test(`a background run never calls files: ${what}`, async (t) => {
    const files = stub({ inputs: ['f'], targets: ['f'] });
    const typed = t.mock.method(files, 'typed');
    const { client } = await start(t, [exchange], files);
    assert.deepEqual(await client.run('x', { detach: true }), expected);
    assert.deepEqual([files.calls, typed.mock.callCount()], [[], 0]);
  });
}

test('complete never calls files', async (t) => {
  const files = { ...stub({ inputs: ['f'], targets: ['f'] }), typed: () => assert.fail('typed') };
  const { client } = await start(t, [missing(fileItem('f')), answer(200, [fileEvent('f'), END])], files);
  assert.equal((await client.complete('x', 1)).kind, 'refused');
  assert.deepEqual(await client.complete('x', 1), { kind: 'candidates', candidates: [], localFile: false });
  assert.deepEqual(files.calls, []);
});

test('no result holds a file URL', async (t) => {
  const reasons = { bad: 'the upload failed' };
  for (const exchanges of [
    [missing(fileItem('f')), answer(200, [fileEvent('f'), fileEvent('bad'), fileEvent('other'), END])],
    [missing(fileItem('bad'))], [missing(fileItem('other'))], [missing(fileItem('f'), { ...fileItem('f'), upload: `ftp://${URL_}` })],
    [missing(fileItem('f'), { kind: 'variable', name: 'v' })], [missing(fileItem('f'), { kind: 'otp', name: 'o' })],
    [missing(fileItem('f')), answer(200, [fileEvent('f')])], [missing(fileItem('f')), answer(500)],
    Array.from({ length: 5 }, () => missing(fileItem('f'))),
  ]) {
    const { client } = await start(t, exchanges, stub({ inputs: ['f', 'bad'], targets: ['f', 'bad'], reasons }));
    assert.doesNotMatch(JSON.stringify(await client.run('x')), /not-secret/);
  }
});
