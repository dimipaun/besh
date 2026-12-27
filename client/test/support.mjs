// Test support: the reader of docs/protocol/fixtures (format: docs/protocol.md, "Fixture format") and a fake besh server.
// Copied from examples/node/besh.test.mjs, which runs its tests on import; D38 removes the copy.
import assert from 'node:assert/strict';
import http from 'node:http';
import { readFileSync, readdirSync } from 'node:fs';

const FIXTURES = new URL('../../docs/protocol/fixtures/', import.meta.url);

function parseFixture(text) {
  const ex = [];
  let cur = null, mode = null, inBody = false;
  for (const line of text.split('\n')) {
    if (line.startsWith('>>> ')) { cur = { req: { headers: {}, body: [] }, res: { headers: {}, lines: [], disconnect: false } }; ex.push(cur); mode = 'req'; inBody = false; }
    else if (line.startsWith('<<< ')) { cur.res.status = Number(line.slice(4)); mode = 'res'; inBody = false; }
    else if (!cur) continue;
    else if (mode === 'req') {
      if (!inBody) { if (line === '') inBody = true; else { const i = line.indexOf(': '); cur.req.headers[line.slice(0, i).toLowerCase()] = line.slice(i + 2); } }
      else cur.req.body.push(line);
    } else if (!inBody) { if (line === '') inBody = true; else { const i = line.indexOf(': '); cur.res.headers[line.slice(0, i)] = line.slice(i + 2); } }
    else if (line === '!disconnect') cur.res.disconnect = true;
    else if (line !== '') cur.res.lines.push(line);
  }
  for (const e of ex) { while (e.req.body.at(-1) === '') e.req.body.pop(); }
  return ex;
}

/** Every fixture by its name without `.txt`. An exchange is `{ req: { headers, body }, res: { status, headers, lines, disconnect } }`. */
export function loadFixtures() {
  return new Map(readdirSync(FIXTURES).filter((f) => f.endsWith('.txt')).sort()
    .map((f) => [f.slice(0, -4), parseFixture(readFileSync(new URL(f, FIXTURES), 'utf8'))]));
}

const PH = /^<(upload-url|download-url|token)(:\d+)?>$/;
const subst = (s, binds) => s.replace(/<(upload-url|download-url|token)(:\d+)?>/g, (m) => { assert.ok(binds.has(m), `placeholder ${m} used before bound`); return binds.get(m); });
const splitBody = (s) => {
  const l = s.split('\n'), k = l.indexOf('');
  assert.ok(k >= 0, 'no blank line before the script');
  return { headers: l.slice(0, k).sort(), script: l.slice(k + 1).join('\n') };
};

/** Compare actual JSON to an expected one; a placeholder matches any non-empty string and binds it. */
export function matches(exp, act, binds, path = '$') {
  if (typeof exp === 'string' && PH.test(exp)) { assert.ok(typeof act === 'string' && act, `${path}: placeholder needs a string`); binds.set(exp, act); return; }
  if (exp && typeof exp === 'object') {
    assert.ok(act && typeof act === 'object' && Array.isArray(act) === Array.isArray(exp), `${path}: expected ${Array.isArray(exp) ? 'array' : 'object'}`);
    assert.deepEqual(Object.keys(act).sort(), Object.keys(exp).sort(), `${path}: keys`);
    for (const k of Object.keys(exp)) matches(exp[k], act[k], binds, `${path}.${k}`);
  } else assert.deepEqual(act, exp, path);
}

/**
 * An exchange that accepts any POST. `lines` is an array of objects or JSON texts, one per line, or an async iterable
 * of raw chunks. With chunks, the head goes out with the first one ('' sends it alone), a pending one holds the
 * response open, and a throw breaks the connection. `headers` replaces the default content type.
 */
export const answer = (status, lines = [], headers = { 'Content-Type': status === 200 ? 'application/x-ndjson' : 'application/json' }) =>
  ({ req: null, res: { status, headers, lines, disconnect: false } });

/**
 * Answers the n-th POST with the n-th exchange. `posts` holds `{ headers, body }` of each, `failures` what differed from
 * the exchange's request (nothing is compared when `req` is null), and `closed` resolves to true when the client
 * disconnects before a response is complete. Under /stage/ it takes a PUT at an upload URL it gave, and answers a GET at a
 * download URL it gave with `download`. `stage` holds the method and body of each.
 */
export async function fake(exchanges, download = '') {
  const binds = new Map(), failures = [], posts = [], stage = [];
  let closedResolve;
  const closed = new Promise((r) => { closedResolve = r; });
  const server = http.createServer(async (req, res) => {
    let broken = false;
    res.on('close', () => { if (!res.writableFinished && !broken) closedResolve(true); });
    try {
      const chunks = []; for await (const c of req) chunks.push(c);
      const body = Buffer.concat(chunks).toString('utf8');
      if (req.url.startsWith('/stage/')) {
        const kind = { PUT: '<upload-url', GET: '<download-url' }[req.method];
        const given = [...binds].some(([ph, url]) => ph.startsWith(kind) && url === `http://${req.headers.host}${req.url}`);
        const { authorization, cookie } = req.headers;
        stage.push(`${req.method} ${body}`);
        if (!given || authorization || cookie) { failures.push(`wrong request: ${req.method} ${req.url}`); res.writeHead(404).end(); }
        else if (req.method === 'PUT') res.writeHead(204).end();
        else res.end(download);
        return;
      }
      const e = exchanges[posts.length];
      const n = posts.push({ headers: req.headers, body });
      if (!e) { failures.push(`unexpected request #${n}`); res.writeHead(500); res.end(); return; }
      try {
        assert.equal(`${req.method} ${req.url}`, 'POST /besh', `request ${n}`);
        if (e.req) {
          for (const h of ['content-type', 'authorization', 'origin']) assert.equal(req.headers[h], e.req.headers[h], `request ${n}: header ${h}`);
          const a = splitBody(body), w = splitBody(subst(e.req.body.join('\n'), binds));
          assert.deepEqual(a.headers, w.headers, `request ${n}: besh headers`);
          assert.equal(a.script, w.script, `request ${n}: script`);
        }
      } catch (err) { failures.push(err.message); }
      // Replaced in the text, not in parsed JSON, which would round numbers (D35).
      const mint = (line) => line.replace(/"(<(?:upload-url|download-url|token)(?::\d+)?>)"/g, (_, ph) => {
        if (!binds.has(ph)) binds.set(ph, `http://${req.headers.host}/stage/${ph.replace(/\W+/g, '-')}-${binds.size + 1}`);
        return JSON.stringify(binds.get(ph));
      });
      const { status, headers, lines, disconnect } = e.res;
      const out = Array.isArray(lines) ? lines.map((l) => mint(typeof l === 'string' ? l : JSON.stringify(l)) + '\n') : lines;
      res.writeHead(status, headers);
      for await (const chunk of out) {
        if (res.destroyed) return;
        res.flushHeaders();
        res.write(chunk);
      }
      if (!disconnect) res.end();
    } catch { broken = req.complete; res.destroy(); }
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  return { url: `http://127.0.0.1:${server.address().port}/besh`, posts, stage, failures, closed,
    close: () => { server.closeAllConnections(); return new Promise((r) => server.close(r)); } };
}
