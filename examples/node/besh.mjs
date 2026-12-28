#!/usr/bin/env node
// Besh example client: a terminal around besh-client, which speaks the protocol and guards the files. Needs `npm ci` in this folder first.
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';
import { BeshClient, clean, oneLine } from 'besh-client';
import { localFiles } from 'besh-client/files';

const MiB = 1024 * 1024;
const FLAGS = ['errexit', 'nounset', 'pipefail'];

/** Prints a notice of this client. It can quote server text, which must not rewrite the screen or start a line of its own. */
const say = (text) => console.error(oneLine(`besh: ${text}`));
const quoted = (name) => JSON.stringify(oneLine(name));
const isYes = (answer = '') => /^y(es)?$/i.test(answer.trim());

/** With `Render: text` a record is one `line` of text; any other is shown as JSON. */
const textOf = (record) => (typeof record.line === 'string' && Object.keys(record).length === 1 ? record.line : JSON.stringify(record));

/** What the user typed for a variable: JSON, or else text. */
function valueOf(typed) {
  try {
    const value = JSON.parse(typed);
    new BeshClient({ endpoint: 'http://localhost/', vars: { value } }); // throws for what the package cannot send: 1e400, or over 1000 levels
    return value;
  } catch { return typed; }
}

/** Says what the user must know about how a run ended. `stopped` means that they ended it at a prompt themselves. */
function report(result, stopped) {
  switch (result.kind) {
    case 'end':
      for (const { name, saved, reason } of result.files) if (!saved) say(`refused to write ${quoted(name)}: ${reason}`);
      break;
    case 'detached': say(`runs in the background as ${result.id}`); break;
    case 'refused': {
      const { httpStatus, error, where, line, column, retryAfter, variable } = result;
      const what = error ?? (httpStatus === 428 ? 'the server asked for something this client refuses' : 'error');
      const position = line && column ? ` (${where ?? '?'} ${line}:${column})` : '';
      say(`HTTP ${httpStatus}: ${what}${position}${retryAfter === undefined ? '' : `, retry after ${retryAfter}s`}`);
      if (variable !== undefined) say(`server rejected Var ${variable} and it was forgotten; run the script again if you do not need it`);
      break;
    }
    case 'fileFailed': say(`upload of ${quoted(result.name)} failed: ${result.reason}`); break;
    case 'unsupported':
      say(`the server asked for something this client does not know: ${result.items.map(({ kind, name }) => `${kind} ${quoted(name)}`).join(', ')}`);
      break;
    case 'declined': if (!stopped) say('too many resolve rounds'); break;
    case 'cutOff': say(`response cut off (${result.reason}); any results are partial`); break;
  }
  if (result.started) say('the script may have run: check before you run it again');
}

/** Any unexpected error (a hostile server can cause one) prints a fixed message: server text never reaches the terminal. */
export async function main(argv = process.argv.slice(2), env = process.env) {
  try { return await repl(argv, env); } catch { console.error('besh: internal error'); return 1; }
}

async function repl(argv, env) {
  const o = { endpoint: env.BESH_URL, render: 'text', set: undefined, maxBytes: undefined };
  const usage = 'usage: besh.mjs [--raw] [--set flags] [--max-bytes N] <endpoint-url>';
  if (argv.includes('--help') || argv.includes('-h')) { console.log(usage); return 0; }
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--raw') o.render = undefined;
    else if (argv[i] === '--set') o.set = argv[++i]?.split(/\s+/).filter(Boolean);
    else if (argv[i] === '--max-bytes') o.maxBytes = Number(argv[++i]);
    else o.endpoint = argv[i];
  }
  if (!o.endpoint) { console.error(usage); return 2; }
  if (!(o.set ?? []).every((flag) => FLAGS.includes(flag))) { console.error(`besh: --set takes ${FLAGS.join(', ')}`); return 2; }
  if (o.maxBytes !== undefined && !(o.maxBytes > 0)) { console.error('besh: --max-bytes takes a number above 0'); return 2; }
  if (env.BESH_TOKEN && /[\0\r\n]|[^\x00-\xff]/.test(env.BESH_TOKEN)) { console.error('besh: BESH_TOKEN is not a valid HTTP header value'); return 2; }
  const rl = createInterface({ input: process.stdin });
  const queue = [], waiters = []; let done = false, qBytes = 0, lost = 0;
  const MAX_LINES = 1000, MAX_LINE = 64 * 1024; // typed-ahead cap (with 1 MiB, counted in bytes) and one line's cap
  // Drop everything queued: running only the newest lines would run them without what the dropped ones set up.
  const discard = () => {
    const n = queue.length + lost; queue.length = 0; qBytes = 0; lost = 0;
    if (n) process.stderr.write(`besh: discarded ${n} line${n === 1 ? '' : 's'} of typed-ahead input\n`);
  };
  rl.on('line', (l) => {
    const n = Buffer.byteLength(l);
    // shortcut: readline buffers a newline-less paste before this fires, so the cap bounds what is kept, not what is read
    // Once anything was lost, every further line is dropped too, until the discard that reports it runs (the loop top or the next prompt):
    // lines of one paste must not run without the lines before them. A paste still arriving in later chunks after that discard is accepted.
    if (lost || n > MAX_LINE || queue.length >= MAX_LINES || qBytes + n > MiB) { lost++; return waiters.shift()?.({ lost: true }); }
    if (waiters.length) return waiters.shift()({ value: l });
    queue.push(l); qBytes += n;
  });
  rl.on('close', () => { done = true; for (const w of waiters.splice(0)) w({ done: true }); });
  const next = () => (queue.length ? (qBytes -= Buffer.byteLength(queue[0]), Promise.resolve({ value: queue.shift() })) : done ? Promise.resolve({ done: true }) : new Promise((r) => waiters.push(r)));
  // Typed-ahead input is discarded before a prompt: a pasted block must not answer a server-triggered question.
  // Undefined when there is no answer: end of input, a lost paste or Ctrl-C. An empty line is an answer.
  const ask = async (p) => {
    discard();
    process.stderr.write(oneLine(p));
    return (await next()).value;
  };
  const files = localFiles({
    folder: process.cwd(),
    maxBytes: o.maxBytes,
    overwrite: async (name) => isYes(await ask(`besh: ${name} exists. Overwrite? [y/N] `)),
  });
  const client = new BeshClient({
    endpoint: o.endpoint,
    headers: env.BESH_TOKEN ? { Authorization: `Bearer ${env.BESH_TOKEN}` } : {},
    files: { ...files, async download(name, ...rest) {
      const reason = await files.download(name, ...rest);
      if (reason === undefined) say(`wrote ${name}`); // here, because a run that breaks off later does not list its files
      return reason;
    } },
  });
  const run = async (script) => {
    const ac = new AbortController();
    // Ctrl-C closes the connection, which cancels the pipeline. An open prompt ends too: it must not take the next line typed.
    const onInt = () => { ac.abort(); for (const w of waiters.splice(0)) w({}); };
    process.once('SIGINT', onInt);
    let stopped = false;
    const result = await client.run(script, {
      set: o.set, render: o.render, signal: ac.signal,
      onOut: (record) => console.log(clean(textOf(record))),
      onErr: (message) => console.error(clean(message)),
      variable: async (name) => {
        const answer = await ask(`besh: value for $${name} (JSON or text): `);
        if (answer !== undefined) return valueOf(answer);
        stopped = true;
        if (!ac.signal.aborted) say('input ended before the variable was provided');
        return undefined;
      },
      confirm: async (items) => { // one token covers all; ask every prompt
        for (const { prompt } of items) if (!isYes(await ask(`besh: server asks: ${prompt} [y/N] `))) { stopped = true; return false; }
        return true;
      },
    });
    process.off('SIGINT', onInt);
    if (result.variable !== undefined) { // else the server would refuse every later script too
      const { [result.variable]: _, ...others } = client.vars;
      client.vars = others;
    }
    report(result, stopped);
  };
  try {
    for (;;) {
      if (lost) discard();
      process.stderr.write('besh> ');
      const r = await next();
      if (r.done) break;
      if (r.lost) continue;
      if (!r.value.trim()) continue;
      await run(r.value);
    }
  } finally { rl.close(); process.stdin.destroy(); }
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main();
