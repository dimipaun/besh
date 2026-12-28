// How the client replays docs/protocol/fixtures: against the fake server here, against the demo host in e2e/demo.test.mjs.
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { localFiles } from '../dist/files.js';
import { BeshClient } from '../dist/index.js';

const FILE = 'only the run with files sends this File header';
const DISCARD = 'the client never discards a file with /dev/null';
const FOREIGN = 'the client never sends a File handle that the server did not give it';
const HEADER = 'the client cannot send the wrong header that the fixture sends';
const end = (vars = {}) => ({ kind: 'end', status: 0, vars, skippedFiles: [] });
const refused = (httpStatus, body) => ({ kind: 'refused', httpStatus, started: false, body: JSON.stringify(body), ...body });
const file = (name) => ({ kind: 'unsupported', items: [{ kind: 'file', name }] });
const USERS = 'name,role\nalice,admin\nbob,viewer\n';
const out = (...records) => records.map((record) => ({ out: record }));

/**
 * By fixture, its runs in order. `uses` is the number of exchanges a run takes.
 * A run with `folder`, the files in it by name, has the `files` option and starts again at the first exchange; `saves` is
 * what it adds to them.
 * `skip` says why the client cannot send a request. `fakeOnly` says why only the fake can give the answer, and with
 * `anyRequest` the fake gives it to a normal request.
 */
export const CASES = {
  '01-run': [{ events: [...out({ name: 'alice', role: 'admin' }, { name: 'bob', role: 'viewer' }), { err: 'warning: carol has no role' }],
    result: end({ env: 'staging', limit: 2 }) }],
  '02-missing-file': [{ result: file('./users.csv') }, { skip: FILE },
    { uses: 2, folder: { 'users.csv': USERS },
      events: out({ name: 'alice', role: 'admin' }, { name: 'bob', role: 'viewer' }), result: { ...end(), files: [] } }],
  '03-missing-var': [{ uses: 2, options: { variable: (name) => (name === 'limit' ? 1 : undefined) },
    events: out({ name: 'alice', role: 'admin' }), result: end({ limit: 1 }) }],
  '04-confirm': [{ result: file('./old.csv') }, { skip: FILE }, { skip: FILE },
    { uses: 3, folder: { 'old.csv': USERS }, options: { confirm: (items) => {
      assert.deepEqual(items, [{ command: 'purge', prompt: 'Delete every listed user?', repeated: false }]);
      return true;
    } }, events: out({ purged: 2 }), result: { ...end(), files: [] } }],
  '05-syntax-error': [{ result: refused(400, { error: 'unterminated single quote', where: 'script', line: 1, column: 14 }) }],
  '06-render-text': [{ events: out({ line: 'name   role' }, { line: 'alice  admin' }, { line: 'bob    viewer' }), result: end() }],
  '07-complete': [
    { result: { kind: 'candidates', candidates: [{ text: 'cat', description: '' }], localFile: false } },
    { result: { kind: 'candidates', candidates: [], localFile: true } },
  ],
  '08-cancel': [{ cancel: true, events: out({ n: 1 }), result: { kind: 'cancelled', started: true } }],
  '09-download': [{ result: { ...end(), skippedFiles: ['./out.json'] } }, { skip: DISCARD },
    { folder: {}, saves: { 'out.json': '{"name":"alice","role":"admin"}\n{"name":"bob","role":"viewer"}\n' },
      result: { ...end(), files: [{ name: './out.json', saved: true }] } }],
  '10-unauthenticated': [{ result: refused(401, { error: 'authentication required' }) }],
  '11-denied': [{ result: refused(403, { error: 'not available: drop-db, frobnicate', denied: ['drop-db', 'frobnicate'] }) }],
  '12-bad-var': [
    { fakeOnly: HEADER, anyRequest: true, vars: { a: 1, limit: 2 },
      result: { ...refused(400, { error: 'duplicate Var: limit', where: 'header', line: 2, column: 1 }), variable: 'limit' } },
    { fakeOnly: HEADER, anyRequest: true, vars: { x: 2 },
      result: { ...refused(400, { error: 'invalid Var name: 1x', where: 'header', line: 1, column: 1 }), variable: 'x' } },
  ],
  '13-cross-origin': [
    { result: refused(403, { error: 'origin not allowed' }) },
    { fakeOnly: HEADER, anyRequest: true, result: refused(400, { error: 'Content-Type must be application/x-besh', where: 'header' }) },
  ],
  '14-invalid-handle': [{ skip: FOREIGN }, { result: file('./users.csv') }],
  '15-too-large': [{ fakeOnly: 'needs a body limit of 64 bytes', result: refused(413, { error: 'request body too large' }) }],
  '16-too-many': [{ fakeOnly: 'needs a limit of one request and another one running',
    result: { ...refused(429, { error: 'too many concurrent requests' }), retryAfter: 1 } }],
  '17-ping': [{ events: out({ n: 1 }, { n: 2 }), result: end() }],
  '18-confirm-option': [
    { events: out({ company: 101 }), result: end() },
    { uses: 2, options: { confirm: (items) => {
      assert.deepEqual(items, [{ command: 'company', prompt: 'Remove company 101?', repeated: false }]);
      return true;
    } }, events: out({ company: 101 }, { removed: 101 }), result: end() },
    { result: refused(400, { error: 'company: invalid arguments', where: 'script', line: 1, column: 21 }) },
  ],
  '19-detach': [
    { uses: 2, options: { confirm: () => true }, result: { kind: 'detached', id: 'job-1' } },
    { result: refused(400, { error: 'a detached script cannot use @path', where: 'script', line: 1, column: 5 }) },
  ],
  '20-repeat': [
    { uses: 2, options: { confirm: () => true }, events: out({ removed: 101 }), result: end() },
    { fakeOnly: 'the client never sends an id twice', anyRequest: true,
      result: { ...refused(409, { error: 'this request was already received' }), started: true } },
  ],
  '21-background': [
    { uses: 2, options: { confirm: () => true }, result: { kind: 'detached', id: 'job-1' } },
    { result: refused(400, { error: "'&' runs one command in the background; it cannot follow several", where: 'script', line: 1, column: 14 }) },
    { result: refused(400, { error: 'a detached script cannot use @path', where: 'script', line: 1, column: 5 }) },
  ],
};

/** Whether the client left the fake server `fk` before an answer was complete; it does not wait forever. */
export const left = (fk) => Promise.race([fk.closed, wait(2000, false, { ref: false })]);

/** The runs of a fixture that are not skipped, each with the exchanges it takes. */
export function runsOf(name, exchanges) {
  let from = 0;
  const runs = CASES[name].map((entry) => {
    const start = entry.folder ? 0 : from, stop = start + (entry.uses ?? 1);
    if (!entry.folder) from = stop;
    return { entry, exchanges: exchanges.slice(start, stop) };
  });
  assert.equal(from, exchanges.length, `${name}: every exchange is listed`);
  return runs.filter(({ entry }) => !entry.skip);
}

/** Calls `work` with a new folder that holds `files`, and gives what the folder holds after it. */
export async function inFolder(files, work) {
  const folder = mkdtempSync(join(tmpdir(), 'besh-client-'));
  try {
    for (const [name, text] of Object.entries(files)) writeFileSync(join(folder, name), text);
    await work(folder);
    return Object.fromEntries(readdirSync(folder).map((name) => [name, readFileSync(join(folder, name), 'utf8')]));
  } finally { rmSync(folder, { recursive: true, force: true }); }
}

/** Sends the first exchange's request with the client, as `entry` says, and checks what the client gives back. */
export async function replay(endpoint, run) {
  const { folder, saves } = run.entry;
  if (!folder) return send(endpoint, run);
  assert.deepEqual(await inFolder(folder, (path) => send(endpoint, run, localFiles({ folder: path }))), { ...folder, ...saves });
}

async function send(endpoint, { entry, exchanges: [{ req }] }, files) {
  const blank = req.body.indexOf('');
  const lines = req.body.slice(0, blank);
  const vars = Object.fromEntries(lines.filter((l) => l.startsWith('Var: '))
    .map((l) => [l.slice(5, l.indexOf('=')), JSON.parse(l.slice(l.indexOf('=') + 1))]));
  const headers = { ...req.headers };
  delete headers['content-type'];
  const controller = new AbortController();
  const events = [];
  const client = new BeshClient({ endpoint, headers, vars: entry.vars ?? vars, files });
  const script = req.body.slice(blank + 1).join('\n');
  const complete = lines.find((l) => l.startsWith('Complete: '))?.slice(10);
  const result = complete ? await client.complete(script, Number(complete)) : await client.run(script, {
    set: lines.find((l) => l.startsWith('Set: '))?.slice(5).split(' '),
    render: lines.find((l) => l.startsWith('Render: '))?.slice(8),
    detach: lines.includes('Detach: true'),
    signal: controller.signal,
    onOut: (record) => { events.push({ out: record }); if (entry.cancel) controller.abort(); },
    onErr: (message) => { events.push({ err: message }); },
    ...entry.options,
  });
  if (result.body) result.body = result.body.trimEnd(); // the fake ends every line, the real server does not
  assert.deepEqual(result, entry.result);
  assert.deepEqual(events, entry.events ?? []);
}
