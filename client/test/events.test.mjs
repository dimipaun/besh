import assert from 'node:assert/strict';
import { test } from 'node:test';
import { NAME, parseJson, readEvents, readText } from '../dist/events.js';

const LIMITS = { line: 1024 * 1024, depth: 64, errorBody: 64 * 1024 };
const bytes = (text) => new TextEncoder().encode(text);
const END = '{"type":"end","status":0,"vars":{}}\n';
const ended = { type: 'end', status: 0, vars: new Map() };

/** A body that hands out one chunk per read; `after` runs once they are used up. It records whether it was cancelled. */
function source(chunks, after = (c) => c.close()) {
  let next = 0;
  const s = { cancelled: false, unread: () => chunks.length - next };
  s.body = new ReadableStream({
    pull(c) {
      if (next === chunks.length) return after(c);
      const chunk = chunks[next++];
      c.enqueue(typeof chunk === 'string' ? bytes(chunk) : chunk);
    },
    cancel() { s.cancelled = true; },
  }, { highWaterMark: 0 });
  return s;
}
async function collect(chunks, limits = {}) {
  const events = [];
  for await (const e of readEvents(source([chunks].flat()).body, { ...LIMITS, ...limits })) events.push(e);
  return events;
}
const varsOf = async (vars) => (await collect(`{"type":"end","status":0,"vars":${vars}}\n`))[0].vars;

/** Reads `text`, which must fail with a fixed text, and checks that the body was cancelled. */
async function fails(text, message, limits = {}) {
  const s = source([text], () => new Promise(() => {}));
  await assert.rejects(async () => { for await (const _ of readEvents(s.body, { ...LIMITS, ...limits })); }, (e) => {
    assert.equal(e.constructor, Error, text.slice(0, 80));
    assert.match(e.message, message, text.slice(0, 80));
    assert.doesNotMatch(e.message, /SECRET/);
    assert.equal(e.cause, undefined);
    return true;
  });
  assert.equal(s.cancelled, true, text.slice(0, 80));
}

test('a stream cut at every byte gives the same events', async () => {
  const text = '{"type":"out","record":{"name":"žluťoučký 😀","n":1.5}}\r\n\n  \n{"type":"ping"}\n{"type":"news","x":[1]}\n'
    + '{"type":"err","message":"é\\n"}\n{"type":"file","name":"out.json","download":"https://h/SECRET"}\n'
    + '{"type":"candidate","text":"cat","description":"","extra":1}\n{"type":"localFile"}\n{"type":"detached","id":"job-1"}\n'
    + '{"type":"end","status":3,"vars":{"a":"😀","b":null}}\n';
  const expected = [
    { type: 'out', record: { name: 'žluťoučký 😀', n: 1.5 } },
    { type: 'err', message: 'é\n' },
    { type: 'file', name: 'out.json', download: 'https://h/SECRET' },
    { type: 'candidate', text: 'cat', description: '' },
    { type: 'localFile' },
    { type: 'detached', id: 'job-1' },
    { type: 'end', status: 3, vars: new Map([['a', '"😀"'], ['b', 'null']]) },
  ];
  const all = bytes(text);
  assert.deepEqual(await collect([all]), expected);
  assert.deepEqual(await collect([...all].map((b) => Uint8Array.of(b))), expected);
  for (let i = 1; i < all.length; i++) assert.deepEqual(await collect([all.slice(0, i), all.slice(i)]), expected, `cut at ${i}`);
});

test('a last line without a newline counts when it is complete', async () => {
  assert.deepEqual(await collect(END.trimEnd()), [ended]);
  assert.deepEqual(await collect('{"type":"err","message":"x"}\n{"type":"end","status":0,"va'), [{ type: 'err', message: 'x' }]);
  assert.deepEqual(await collect(''), []);
  await assert.rejects(collect('{"type":"err","message":1}'), /not a valid event/);
});

test('events arrive while the body is open, and nothing after end is read', async () => {
  const s = source(['{"type":"err","message":"x"}\n', `${END}not JSON\n`, 'more']);
  const events = readEvents(s.body, LIMITS);
  assert.deepEqual((await events.next()).value, { type: 'err', message: 'x' });
  assert.equal(s.unread(), 2);
  assert.deepEqual((await events.next()).value, ended);
  assert.deepEqual(await events.next(), { value: undefined, done: true });
  assert.equal(s.unread(), 1);
  assert.equal(s.cancelled, true);
});

test('returning from the generator cancels the body', async () => {
  const s = source(['{"type":"localFile"}\n', END]);
  for await (const _ of readEvents(s.body, LIMITS)) break;
  assert.equal(s.cancelled, true);
});

test('an error of the body passes through unchanged', async () => {
  const lost = new TypeError('terminated');
  const s = source(['{"type":"localFile"}\n'], (c) => c.error(lost));
  const events = readEvents(s.body, LIMITS);
  await events.next();
  await assert.rejects(events.next(), (e) => e === lost);
});

test('a line over the limit fails, also one that never ends', async () => {
  const line = END.trimEnd();
  assert.deepEqual(await collect(`${line}\n`, { line: line.length }), [ended]);
  await fails(`${line}\n`, /too long/, { line: line.length - 1 });
  await fails(line, /too long/, { line: line.length - 1 });
  await fails(' '.repeat(100), /too long/, { line: 99 });
});

test('a long line in tiny chunks is read in linear time', async () => {
  const start = performance.now();
  const text = bytes(`{"type":"err","message":"${'x'.repeat(800_000)}"}\n`);
  const [event] = await collect([...text].map((b) => Uint8Array.of(b)));
  assert.equal(event.message.length, 800_000);
  assert.ok(performance.now() - start < 15_000); // a second or two; searching the whole line for every chunk takes most of a minute
});

test('JSON deeper than the limit fails, in any event', async () => {
  const nested = (n) => `{"type":"news","x":${'['.repeat(n - 1)}${']'.repeat(n - 1)}}\n`;
  assert.deepEqual(await collect(nested(64) + END), [ended]);
  await fails(nested(65), /too deeply/);
  await fails(`{"type":"news","x":${'['.repeat(500_000)}\n`, /too deeply/);
  assert.deepEqual(parseJson('{"a":"[[\\"[["}', 1), { a: '[["[[' });
  assert.throws(() => parseJson('[[1]]', 1), /too deeply/);
  assert.throws(() => parseJson('SECRET', 1), (e) => e.constructor === Error && !e.message.includes('SECRET'));
});

test('a line that is not an event, or a known type with a wrong field, fails', async () => {
  for (const line of ['SECRET', '{"type":"out","record":{SECRET', '[]', 'null', '1', '"SECRET"', '{}', '{"type":1}', '{"type":null}', '{"__proto__":{"type":"localFile"}}',
    '{"type":"out"}', '{"type":"out","record":[]}', '{"type":"out","record":null}', '{"type":"out","record":"SECRET"}',
    '{"type":"err"}', '{"type":"err","message":{"toString":1}}',
    '{"type":"file","download":"SECRET"}', '{"type":"file","name":["SECRET"],"download":"x"}', '{"type":"file","name":"x","download":1}',
    '{"type":"candidate","text":"SECRET"}', '{"type":"candidate","description":""}', '{"type":"candidate","text":1,"description":""}',
    '{"type":"detached"}', '{"type":"detached","id":1}',
    '{"type":"end"}', '{"type":"end","status":0}', '{"type":"end","vars":{}}', '{"type":"end","status":"0","vars":{}}', '{"type":"end","status":1.5,"vars":{}}',
    '{"type":"end","status":0,"vars":[]}', '{"type":"end","status":0,"vars":null}']) await fails(`${line}\n`, /not a valid event|not JSON/);
});

test('numbers in end.vars keep their exact text, at any depth', async () => {
  const vars = await varsOf('{"id":9007199254740993,"f":1.0,"z":-0,"e":1E+2,"deep":[{"id": 9007199254740993, "f":[1.0]}],"s":"1.0\\n\\u2028","t":true}');
  assert.deepEqual(Object.fromEntries(vars), {
    id: '9007199254740993', f: '1.0', z: '-0', e: '1E+2', deep: '[{"id":9007199254740993,"f":[1.0]}]', s: '"1.0\\n\u2028"', t: 'true',
  });
});

test('a number in end.vars that is not finite fails', async () => {
  for (const vars of ['{"a":1e400}', '{"a":[{"b":-1e400}]}']) await fails(`{"type":"end","status":0,"vars":${vars}}\n`, /not a valid event/);
});

test('a name in end.vars that does not match, and __proto__, is dropped', async () => {
  const vars = await varsOf('{"ok":1,"__proto__":{"x":1},"a-b":1,"1a":1,"":1,"a\\n":1,"é":1,"constructor":2,"_":{"__proto__":3}}');
  assert.deepEqual([...vars], [['ok', '1'], ['constructor', '2'], ['_', '{"__proto__":3}']]);
  assert.equal({}.x, undefined);
  assert.ok(NAME.test('_a1') && !NAME.test('a\nVar'));
});

test('readText reads up to the limit and says whether that was all', async () => {
  assert.deepEqual(await readText(null, 4), { text: '', whole: true });
  assert.deepEqual(await readText(source(['aé', 'b']).body, 4), { text: 'aéb', whole: true });
  const s = source(['aé', 'é', 'SECRET']);
  assert.deepEqual(await readText(s.body, 4), { text: 'aé', whole: false }); // the cut falls inside a character
  assert.equal(s.cancelled, true);
  assert.equal(s.unread(), 1);
});

test('readText: a body that breaks off counts as empty', async () => {
  assert.deepEqual(await readText(source(['half'], (c) => c.error(new Error('lost'))).body, 100), { text: '', whole: false });
});
