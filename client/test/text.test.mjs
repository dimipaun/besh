import assert from 'node:assert/strict';
import { test } from 'node:test';
import { clean, oneLine } from '../dist/text.js';

test('clean replaces exactly the control characters and the bidirectional controls', () => {
  const replaced = (c) => (c < 0x20 && c !== 0x09 && c !== 0x0a) || (c >= 0x7f && c <= 0x9f)
    || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069);
  for (let c = 0; c <= 0xffff; c++) {
    const ch = String.fromCharCode(c);
    assert.equal(clean(ch), replaced(c) ? '?' : ch, `U+${c.toString(16)}`);
  }
  assert.equal(clean('a\x1b[2Jb\x1b c 😀'), 'a?[2Jb? c 😀');
});

test('oneLine is clean, with every run of white space as one space', () => {
  assert.equal(oneLine('Remove?\n\n\t  [y/N]\u2028yes\x1b \u202e'), 'Remove? [y/N] yes? ?');
  assert.equal(oneLine(' a '), ' a ');
});
