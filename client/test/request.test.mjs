// The variables a client keeps and the body it posts: exact numbers, and no way to add a header line.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { VarStore, buildBody } from '../dist/request.js';

const BIG = '9007199254740993';
const store = (texts = {}) => {
  const vars = new VarStore();
  vars.replace(new Map(Object.entries(texts)));
  return vars;
};
const texts = (vars) => Object.fromEntries(vars.texts());
/** A TypeError of ours, whose message does not hold the secret. */
const refuses = (call, secret = 's3cret') => assert.throws(call, (e) => {
  assert.equal(e.constructor, TypeError);
  assert.ok(!e.message.includes(secret), e.message);
  return true;
});

test('a body is the headers, a blank line and the script as given', () => {
  const script = '\r\nVar: x=1\n\n  echo "é😀" \r\n';
  assert.equal(buildBody(script, store(), {}).body, `\n${script}`);
  assert.equal(buildBody(script, store(), { set: [] }).body, `\n${script}`);
  assert.equal(
    buildBody(script, store({ a: '1.0', b: '"x"' }), { set: ['errexit', 'pipefail'], render: 'text', confirm: 'tok' }).body,
    `Var: a=1.0\nVar: b="x"\nSet: errexit pipefail\nRender: text\nConfirm: tok\n\n${script}`);
  assert.equal(buildBody('ls', store(), { detach: true, confirm: 'tok' }).body, 'Detach: true\nConfirm: tok\n\nls');
  assert.equal(buildBody('ls', store(), { complete: 0 }).body, 'Complete: 0\n\nls');
  assert.equal(buildBody('ls', store(), { complete: 2 }).body, 'Complete: 2\n\nls');
});

test('varAt names the variable on a body line', () => {
  const vars = store({ a: '1', b: '2' });
  const { varAt } = buildBody('Var: c=1', vars, { set: ['nounset'] });
  vars.set({});
  assert.deepEqual([0, 1, 2, 3, 4, 5].map(varAt), [undefined, 'a', 'b', undefined, undefined, undefined]);
});

test('a path with a space, = or é is sent as JSON', () => {
  const files = new Map([['./a.csv', 'u1'], ['a b', 'u2'], ['a=b', 'u3'], ['é', 'u4'], ['a"b', 'u5'], ['a\nConfirm: t', 'u6']]);
  const { body, varAt } = buildBody('ls', store({ v: '1' }), { set: ['errexit'], files });
  assert.equal(body, 'Var: v=1\nFile: ./a.csv=u1\nFile: "a b"=u2\nFile: "a=b"=u3\nFile: "é"=u4\nFile: "a\\"b"=u5\n'
    + 'File: "a\\nConfirm: t"=u6\nSet: errexit\n\nls');
  assert.deepEqual([1, 2].map(varAt), ['v', undefined]);
});

test('the exact text goes back, whatever the getter shows', () => {
  const exact = { id: BIG, one: '1.0', deep: `{"rows":[{"id":${BIG}}],"2":0,"1":-0.0}` };
  const vars = store(exact);
  assert.equal(vars.get().id, 9007199254740992);
  assert.ok(buildBody('ls', vars, {}).body.startsWith(`Var: id=${BIG}\nVar: one=1.0\nVar: deep={"rows":[{"id":${BIG}}]`));

  vars.set({ ...vars.get(), x: 1 });
  assert.deepEqual(texts(vars), { ...exact, x: '1' });
  vars.set({ ...vars.get(), id: 5 });
  assert.deepEqual(texts(vars), { ...exact, id: '5', x: '1' });
  vars.set({ one: 1 });
  assert.deepEqual(texts(vars), { one: '1.0' });
  vars.set({});
  vars.set({ one: 1 });
  assert.deepEqual(texts(vars), { one: '1' });
});

test('put always replaces', () => {
  const vars = store({ id: BIG });
  vars.put('id', 9007199254740992);
  assert.deepEqual(texts(vars), { id: '9007199254740992' });
});

test('get, copy and replace share nothing with the store', () => {
  const given = new Map([['a', '{"n":1}']]);
  const vars = new VarStore();
  vars.replace(given);
  given.set('b', '2');
  vars.get().a.n = 2;
  const copy = vars.copy();
  copy.put('a', 3);
  vars.put('c', 4);
  assert.deepEqual(vars.get(), { a: { n: 1 }, c: 4 });
  assert.deepEqual(copy.get(), { a: 3 });
});

test('JSON values are written as JSON.stringify writes them, on one line', () => {
  const value = { s: 'a\r\nVar: x=1\u0000"\ud800', list: [null, true, -1.5e300, []], o: {}, ...JSON.parse('{"__proto__":{"a":1}}') };
  const vars = new VarStore();
  vars.put('v', value);
  assert.deepEqual(texts(vars), { v: JSON.stringify(value) });
  assert.equal(buildBody('ls', vars, {}).body.split('\n').length, 3);
  vars.put('v', Object.assign(Object.create(null), { a: 1 }));
  assert.deepEqual(texts(vars), { v: '{"a":1}' });
});

test('a value that is not JSON is refused at any depth, and nothing changes', () => {
  class Decimal { s3cret = 1; toJSON() { return '1'; } }
  const cycle = { s3cret: 1 };
  cycle.self = cycle;
  const bad = [undefined, () => 's3cret', Symbol('s3cret'), 10n, NaN, Infinity, -Infinity, new Date(), new Map(),
    new Decimal(), new Number(1), JSON.rawJSON(BIG), cycle, [, 1]];
  for (const value of bad) {
    for (const v of [value, [value], { a: { s3cret: value } }]) {
      const vars = store({ keep: BIG });
      refuses(() => vars.put('x', v));
      refuses(() => vars.set({ keep: 1, x: v }));
      assert.deepEqual(texts(vars), { keep: BIG });
    }
  }
});

test('a bad name is refused, and nothing changes', () => {
  for (const name of ['', '1a', 'a-b', 'é', 'a\n', 's3cret\nConfirm: t', 's3cret=1', '__proto__']) {
    const vars = store({ keep: '1' });
    refuses(() => vars.put(name, 1));
    refuses(() => vars.set({ [name]: 1 }));
    refuses(() => vars.replace(new Map([[name, '1']])));
    assert.deepEqual(texts(vars), { keep: '1' });
  }
});

test('replace refuses a text that is not one line of JSON', () => {
  for (const text of ['s3cret', '', '1\n\ns3cret', '[1,\n2]', '[1,\r2]', '1e400', '{"a":[-1e400]}']) {
    const vars = store({ keep: '1' });
    refuses(() => vars.replace(new Map([['x', text]])));
    assert.deepEqual(texts(vars), { keep: '1' });
  }
});

test('an option that would break the header block is refused', () => {
  const bad = [
    { set: ['s3cret'] }, { set: ['errexit nounset'] }, { set: ['errexit\nConfirm: s3cret'] }, { set: ['errexit', ''] }, { set: 'errexit' },
    { render: 'text\nConfirm: s3cret' }, { render: 's3cret' },
    { detach: true, render: 'text' }, { detach: true, complete: 0 },
    ...[-1, 3, 0.5, NaN, Infinity, '1', '0\nConfirm: s3cret', null].map((complete) => ({ complete })),
    ...['\n', '\r', '\0', '\t', '\x7f', '\x85'].map((c) => ({ confirm: `s3cret${c}Detach: true` })),
  ];
  for (const options of bad) refuses(() => buildBody('ls', store(), options));
});
