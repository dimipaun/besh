import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CASES, left, replay, runsOf } from './cases.mjs';
import { fake, loadFixtures } from './support.mjs';

const fixtures = loadFixtures();

test('every fixture is listed', () => {
  assert.deepEqual(Object.keys(CASES).sort(), [...fixtures.keys()].sort());
});

for (const [name, exchanges] of fixtures) {
  test(name, async (t) => {
    for (const run of runsOf(name, exchanges)) {
      const { folder = {}, saves = {} } = run.entry;
      const fk = await fake(run.entry.anyRequest ? run.exchanges.map((e) => ({ ...e, req: null })) : run.exchanges,
        Object.values(saves)[0]);
      t.after(() => fk.close());
      await replay(fk.url, run);
      assert.deepEqual(fk.failures, []);
      assert.equal(fk.posts.length, run.exchanges.length);
      assert.deepEqual(fk.stage, [...Object.values(folder).map((text) => `PUT ${text}`), ...Object.keys(saves).map(() => 'GET ')]);
      if (run.entry.cancel) assert.equal(await left(fk), true);
    }
  });
}
