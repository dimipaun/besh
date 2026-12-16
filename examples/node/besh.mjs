#!/usr/bin/env node
// Besh example client (unpublished). Node 22+, standard library only. Contract: docs/protocol.md.
import { constants as C } from 'node:fs';
import { link, lstat, open, readFile, realpath, rename, unlink } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { basename, dirname, isAbsolute, resolve, sep } from 'node:path';
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';

const MiB = 1024 * 1024;
const NAME = /^[A-Za-z_][A-Za-z0-9_]*$/;

/** Strip terminal control characters a hostile server could use to rewrite the screen. */
export const clean = (s) => String(s).replace(/[\u0000-\u0008\u000b-\u001f\u007f-\u009f]/g, '?');

/** Only http(s) URLs without embedded credentials. */
export function safeUrl(s) {
  let u;
  try { u = new URL(s); } catch { throw new Error('not a URL'); }
  if (u.protocol !== 'http:' && u.protocol !== 'https:') throw new Error('only http and https URLs are accepted');
  if (u.username || u.password) throw new Error('URL carries credentials');
  return u;
}

/** Capability URLs are bearer secrets: show the origin only. */
export function redact(s) {
  try { return `${new URL(s).origin}/...`; } catch { return '<url>'; }
}

/**
 * The `@` words the user typed literally, outside quotes: inputs, and `> @path` targets.
 * Conservative: a word holding any quote, backslash, `$`, backtick or brace is not literal.
 * A comment starts at a `#` at a word start.
 */
export function typedPaths(script) {
  const inputs = new Set(), targets = new Set();
  let prev = null, i = 0;
  while (i < script.length) {
    const c = script[i];
    if (c === '\n' || c === ';' || c === '|' || c === '&') { prev = { op: c }; i++; continue; }
    if (c === '>') { const dbl = script[i + 1] === '>'; i += dbl ? 2 : 1; prev = { op: dbl ? '>>' : '>' }; continue; }
    if (c === '<') { prev = { op: '<' }; i++; continue; }
    if (/\s/.test(c)) { i++; continue; }
    if (c === '#') { while (i < script.length && script[i] !== '\n') i++; continue; }
    let word = '', plain = true;
    while (i < script.length && !/[\s|;&<>]/.test(script[i])) {
      const d = script[i];
      if (/['"\\$`{}()]/.test(d)) plain = false;
      if (d === "'" || d === '"') { // skip a quoted run so its spaces stay inside the word
        const j = script.indexOf(d, i + 1);
        if (j < 0) { i = script.length; break; }
        word += script.slice(i, j + 1); i = j + 1; continue;
      }
      word += d; i++;
    }
    if (plain && word.length > 1 && word[0] === '@') {
      if (prev?.op !== '>>') (prev?.op === '>' ? targets : inputs).add(word.slice(1)); // `>>` target: neither (ambiguous)
    }
    prev = { word };
  }
  return { inputs, targets };
}

/** A local path must be relative, free of `..`, and inside the working directory after symlinks. */
async function safePath(cwd, name) {
  if (typeof name !== 'string' || !name || /[\u0000-\u001f]/.test(name) || isAbsolute(name) || /^[A-Za-z]:|^[\\/]/.test(name)
    || name.split(/[\\/]/).includes('..') || /[\\/]$/.test(name)) throw new Error('path must be relative, without .. and not a directory');
  const full = resolve(cwd, name);
  let dir, root;
  try { dir = await realpath(dirname(full)); root = await realpath(cwd); } catch { throw new Error('directory does not exist'); }
  if (dir !== root && !dir.startsWith(root + sep)) throw new Error('path leaves the working directory');
  return resolve(dir, basename(full));
}

async function readBounded(res, cap) {
  const parts = []; let n = 0;
  for await (const chunk of res.body ?? []) {
    n += chunk.length;
    if (n > cap) throw new Error('response too large');
    parts.push(chunk);
  }
  return Buffer.concat(parts).toString('utf8');
}

const depthOf = (line) => { // cheap bound on JSON nesting, before parsing
  let d = 0, max = 0, inStr = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (inStr) { if (c === '\\') i++; else if (c === '"') inStr = false; }
    else if (c === '"') inStr = true;
    else if (c === '{' || c === '[') max = Math.max(max, ++d);
    else if (c === '}' || c === ']') d--;
  }
  return max;
};

export class Client {
  vars = {};
  constructor({ endpoint, headers = {}, cwd = process.cwd(), render = true, maxBytes = 50 * MiB, maxLine = MiB,
    maxDepth = 64, out = (s) => console.log(s), err = (s) => console.error(s), ask = null, trace = null } = {}) {
    Object.assign(this, { endpoint: safeUrl(endpoint).href, headers, cwd, render, maxBytes, maxLine, maxDepth, out, err, ask, trace });
  }

  #post(script, { vars, set, files, confirm, complete, signal }) {
    const lines = [];
    if (confirm) lines.push(`Confirm: ${confirm}`);
    for (const [k, v] of Object.entries(vars)) if (NAME.test(k) && v !== undefined) lines.push(`Var: ${k}=${JSON.stringify(v)}`);
    for (const [p, h] of files) lines.push(`File: ${/[=\s"]|[^\x20-\x7e]/.test(p) ? JSON.stringify(p) : p}=${h}`);
    if (set) lines.push(`Set: ${set}`);
    if (this.render && complete === undefined) lines.push('Render: text');
    if (complete !== undefined) lines.push(`Complete: ${complete}`);
    const headers = new Headers({ 'Content-Type': 'application/x-besh' });
    for (const [k, v] of Object.entries(this.headers)) headers.set(k, v);
    return fetch(this.endpoint, { method: 'POST', headers, body: lines.map((l) => l + '\n').join('') + '\n' + script, redirect: 'error', signal });
  }

  /** Run one script: resolve 428s, stream the result. Returns { status, end, cutOff, ... }. */
  async run(script, { set, files = {}, discard = [], signal, maxPosts = Infinity, complete } = {}) {
    const typed = typedPaths(script);
    const handles = new Map(Object.entries(files));
    for (const d of discard) handles.set(d, '/dev/null');
    const vars = { ...this.vars };
    let confirm;
    for (let posts = 0; ; ) {
      if (posts >= maxPosts) return { stopped: true };
      if (++posts > 20) { this.err('besh: too many resolve rounds'); return { failed: true }; }
      let res;
      try { res = await this.#post(script, { vars, set, files: handles, confirm, complete, signal }); }
      catch (e) { if (signal?.aborted) return { aborted: true }; this.err(`besh: request failed: ${clean(e.cause?.code ?? e.message)}`); return { failed: true }; }
      if (res.status === 200) return this.#stream(res, typed, handles, signal, complete !== undefined);
      let body;
      try { body = JSON.parse(await readBounded(res, this.maxLine)); } catch { body = {}; }
      this.trace?.({ status: res.status, body });
      if (posts >= maxPosts) return { stopped: true, status: res.status, body };
      if (res.status === 428 && Array.isArray(body.missing)) {
        const r = await this.#resolve(body.missing, typed, handles, vars, signal);
        if (r.confirm) confirm = r.confirm;
        if (r.stop) return { status: 428, ...r.stop };
        continue;
      }
      if (res.status === 400 && body.where === 'header') {
        const m = /^(?:invalid|duplicate) Var(?: name)?: (\S+)/.exec(String(body.error));
        if (typeof body.file === 'string' && handles.delete(body.file)) continue;
        if (m && m[1] in vars) { delete vars[m[1]]; continue; }
      }
      const pos = body.line ? ` (${body.where ?? 'script'} ${body.line}:${body.column})` : '';
      const ra = res.headers.get('retry-after');
      this.err(`besh: HTTP ${res.status}: ${clean(body.error ?? 'error')}${pos}${ra ? `, retry after ${clean(ra)}s` : ''}`);
      return { status: res.status, body };
    }
  }

  async complete(script, offset, o = {}) { return this.run(script, { ...o, complete: offset }); }

  async #resolve(missing, typed, handles, vars, signal) {
    const out = {};
    const confirms = [];
    for (const m of missing) {
      if (!m || typeof m !== 'object') continue;
      if (m.kind === 'file') {
        if (!typed.inputs.has(m.name)) { // F48: only literally typed input @paths are uploaded
          this.err(`besh: refused to upload ${JSON.stringify(clean(m.name))}: you did not type it as an input @path`);
          return { stop: { refused: true } };
        }
        try { handles.set(m.name, await this.#upload(m.name, m.upload, signal)); }
        catch (e) { this.err(`besh: upload of ${JSON.stringify(m.name)} failed: ${clean(e.message)}`); return { stop: { failed: true } }; }
      } else if (m.kind === 'variable') {
        if (!NAME.test(m.name) || !this.ask) { this.err(`besh: missing variable ${clean(m.name)}`); return { stop: { failed: true } }; }
        const a = (await this.ask(`value for $${m.name} (JSON or text): `)) ?? '';
        try { vars[m.name] = JSON.parse(a); } catch { vars[m.name] = a; }
      } else if (m.kind === 'confirm') confirms.push(m);
    }
    if (!confirms.length || missing.some((m) => m?.kind === 'file' || m?.kind === 'variable')) return out;
    for (const m of confirms) { // one token covers all; ask every prompt
      const a = this.ask ? await this.ask(`${clean(m.prompt)} [y/N] `) : '';
      if (!/^y(es)?$/i.test(String(a).trim())) return { stop: { declined: true } };
    }
    return { confirm: String(confirms[0].token) };
  }

  async #upload(name, url, signal) {
    safeUrl(url);
    const path = await safePath(this.cwd, name);
    const fh = await open(path, C.O_RDONLY | C.O_NOFOLLOW);
    let bytes;
    try {
      if ((await fh.stat()).size > this.maxBytes) throw new Error('file exceeds the size cap');
      bytes = await fh.readFile();
    } finally { await fh.close(); }
    // No credentials, no redirects: the URL is a bearer capability.
    const r = await fetch(url, { method: 'PUT', body: bytes, redirect: 'error', credentials: 'omit', signal });
    await r.body?.cancel();
    if (!r.ok) throw new Error(`PUT answered ${r.status} from ${redact(url)}`);
    return url;
  }

  async #download(name, url, signal) {
    safeUrl(url);
    const target = await safePath(this.cwd, name);
    const existing = await lstat(target).catch(() => null);
    if (existing && (existing.isSymbolicLink() || !existing.isFile())) throw new Error('target is a symlink or not a regular file');
    if (existing && !/^y(es)?$/i.test(String((await this.ask?.(`${name} exists. Overwrite? [y/N] `)) ?? '').trim())) throw new Error('target exists');
    const res = await fetch(url, { redirect: 'error', credentials: 'omit', signal });
    if (!res.ok) { await res.body?.cancel(); throw new Error(`GET answered ${res.status} from ${redact(url)}`); }
    if (Number(res.headers.get('content-length')) > this.maxBytes) { await res.body?.cancel(); throw new Error('download exceeds the size cap'); }
    const tmp = resolve(dirname(target), `.besh-${randomUUID()}.tmp`);
    const fh = await open(tmp, C.O_WRONLY | C.O_CREAT | C.O_EXCL | C.O_NOFOLLOW, 0o600);
    try {
      let n = 0;
      for await (const chunk of res.body ?? []) {
        if ((n += chunk.length) > this.maxBytes) throw new Error('download exceeds the size cap');
        await fh.write(chunk);
      }
      await fh.close();
      if (existing) await rename(tmp, target); else { await link(tmp, target); await unlink(tmp); } // link never replaces
    } catch (e) { await fh.close().catch(() => {}); await unlink(tmp).catch(() => {}); throw e; }
  }

  async #stream(res, typed, handles, signal, completing) {
    const dec = new TextDecoder();
    const events = [], seen = new Set();
    let buf = '', end = null, cutReason = null;
    const result = { status: 200, refused: 0, candidates: [], localFile: false };
    const handle = async (line) => {
      if (depthOf(line) > this.maxDepth) throw new Error('JSON nested too deeply');
      const ev = JSON.parse(line);
      if (!ev || typeof ev !== 'object' || Array.isArray(ev) || typeof ev.type !== 'string') throw new Error('not an event');
      events.push(ev);
      if (ev.type === 'out') this.out(ev.record && typeof ev.record === 'object' && typeof ev.record.line === 'string' && Object.keys(ev.record).length === 1
        ? clean(ev.record.line) : clean(JSON.stringify(ev.record)));
      else if (ev.type === 'err') this.err(clean(ev.message));
      else if (ev.type === 'candidate') result.candidates.push({ text: String(ev.text), description: String(ev.description ?? '') });
      else if (ev.type === 'localFile') result.localFile = true;
      else if (ev.type === 'file') {
        const ok = typeof ev.name === 'string' && typed.targets.has(ev.name) && handles.get(ev.name) !== '/dev/null' && !seen.has(ev.name);
        if (!ok) { result.refused++; this.err(`besh: refused file event for ${JSON.stringify(clean(String(ev.name)))}: not a > @path target you typed`); return; }
        seen.add(ev.name);
        try { await this.#download(ev.name, ev.download, signal); this.err(`besh: wrote ${ev.name}`); }
        catch (e) { result.refused++; this.err(`besh: refused to write ${JSON.stringify(ev.name)}: ${clean(e.message)}`); }
      } else if (ev.type === 'end') {
        if (!Number.isInteger(ev.status) || !ev.vars || typeof ev.vars !== 'object' || Array.isArray(ev.vars)) throw new Error('bad end event');
        end = ev;
      } // ping and unknown types: ignored
    };
    try {
      for await (const chunk of res.body) {
        buf += dec.decode(chunk, { stream: true });
        for (let i; (i = buf.indexOf('\n')) >= 0 && !end; ) {
          const line = buf.slice(0, i); buf = buf.slice(i + 1);
          if (line.length > this.maxLine) throw new Error('line too long');
          if (line.trim()) await handle(line);
        }
        if (end) break;
        if (buf.length > this.maxLine) throw new Error('line too long');
      }
    } catch (e) {
      if (signal?.aborted) { this.trace?.({ status: 200, events }); return { aborted: true, ...result }; }
      cutReason = e.message;
    }
    await res.body?.cancel().catch(() => {});
    this.trace?.({ status: 200, events });
    if (!end) {
      this.err(`besh: response cut off (no end event${cutReason ? `: ${clean(cutReason)}` : ''}); results are partial`);
      return { ...result, cutOff: true };
    }
    if (!completing) this.vars = Object.fromEntries(Object.entries(end.vars).filter(([k]) => NAME.test(k))); // replace, not merge
    return { ...result, end, exit: end.status };
  }
}

export async function main(argv = process.argv.slice(2), env = process.env) {
  const o = { endpoint: env.BESH_URL, render: true, set: undefined, maxBytes: undefined };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--raw') o.render = false;
    else if (argv[i] === '--set') o.set = argv[++i];
    else if (argv[i] === '--max-bytes') o.maxBytes = Number(argv[++i]);
    else o.endpoint = argv[i];
  }
  if (!o.endpoint) { console.error('usage: besh.mjs [--raw] [--set flags] [--max-bytes N] <endpoint-url>'); return 2; }
  const rl = createInterface({ input: process.stdin });
  const lines = rl[Symbol.asyncIterator]();
  const ask = async (p) => { process.stderr.write(p); const r = await lines.next(); return r.done ? '' : r.value; };
  const client = new Client({ endpoint: o.endpoint, render: o.render, ask, ...(o.maxBytes ? { maxBytes: o.maxBytes } : {}),
    headers: env.BESH_TOKEN ? { Authorization: `Bearer ${env.BESH_TOKEN}` } : {} });
  for (;;) {
    process.stderr.write('besh> ');
    const r = await lines.next();
    if (r.done) break;
    if (!r.value.trim()) continue;
    const ac = new AbortController();
    const onInt = () => ac.abort(); // Ctrl-C closes the connection, which cancels the pipeline
    process.once('SIGINT', onInt);
    await client.run(r.value, { set: o.set, signal: ac.signal });
    process.off('SIGINT', onInt);
  }
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main();
