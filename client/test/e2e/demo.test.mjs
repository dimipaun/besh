// The fixtures of docs/protocol/fixtures against a real server.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { localFiles } from '../../dist/files.js';
import { BeshClient } from '../../dist/index.js';
import { CASES, inFolder, replay, runsOf } from '../cases.mjs';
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

  await t.test('upload and download through the real server', { timeout: 30_000 }, async () => {
    const users = { 'users.csv': 'name,role\nzoë,admin\nyan,viewer\n' }; // not the demo's own users
    const after = await inFolder(users, async (folder) => {
      const client = new BeshClient({ endpoint: url, headers: { Authorization: 'Bearer test-token-not-secret' }, files: localFiles({ folder }) });
      assert.deepEqual(await client.run('cat @./users.csv | t2r --csv --header > @./out.json'),
        { kind: 'end', status: 0, vars: {}, skippedFiles: [], files: [{ name: './out.json', saved: true }] });
    });
    assert.deepEqual(after, { ...users, 'out.json': '{"name":"zoë","role":"admin"}\n{"name":"yan","role":"viewer"}\n' });
  });
});

test('a demo host that does not start says why', async (t) => {
  await assert.rejects(startDemo(t, '--nonsense'), /the demo host exited with status [^]*Unknown option: '--nonsense'/);
});
