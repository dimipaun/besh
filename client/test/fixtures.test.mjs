import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CASES, left, replay, runsOf } from './cases.mjs';
import { fake, loadFixtures } from './support.mjs';

const fixtures = loadFixtures();

test('every fixture is listed', () => {
  assert.deepEqual(Object.keys(CASES).sort(), [...fixtures.keys()].sort());
});

for (const [name, exchanges] of fixtures) {
  if (!Array.isArray(CASES[name])) { test.todo(`${name}: ${CASES[name]}`); continue; }
  test(name, async (t) => {
    for (const run of runsOf(name, exchanges)) {
      const fk = await fake(run.entry.anyRequest ? run.exchanges.map((e) => ({ ...e, req: null })) : run.exchanges);
      t.after(() => fk.close());
      await replay(fk.url, run);
      assert.deepEqual(fk.failures, []);
      assert.equal(fk.posts.length, run.exchanges.length);
      if (run.entry.cancel) assert.equal(await left(fk), true);
    }
  });
}
