// The fixtures of docs/protocol/fixtures against a real server.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CASES, replay, runsOf } from '../cases.mjs';
import { loadFixtures } from '../support.mjs';
import { startDemo } from './demo.mjs';

test('the demo host answers as the fixtures say', async (t) => {
  const url = await startDemo(t);
  for (const [name, exchanges] of loadFixtures()) {
    const runs = runsOf(name, exchanges);
    for (const [i, entry] of CASES[name].entries()) {
      await t.test(`${name}, run ${i + 1}`, { skip: entry.skip ?? entry.fakeOnly, timeout: 30_000 },
        () => replay(url, runs.find((run) => run.entry === entry)));
    }
  }
});

test('a demo host that does not start says why', async (t) => {
  await assert.rejects(startDemo(t, '--nonsense'), /the demo host exited with status [^]*Unknown option: '--nonsense'/);
});
