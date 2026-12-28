import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import { typedPaths } from '../dist/typed.js';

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
    assert.deepEqual(T('cat @a & cat @b'), none); // the server refuses commands after a single &, and files in a background job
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
