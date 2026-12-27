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

/** Any server-supplied value as text: String() throws on {"toString":1}, so never call it on server data. */
const str = (x) => { try { return typeof x === 'string' ? x : (JSON.stringify(x) ?? '?'); } catch { return '?'; } };

/** Strip terminal control characters a hostile server could use to rewrite the screen. */
export const clean = (s) => str(s).replace(/[\u0000-\u0008\u000b-\u001f\u007f-\u009f]/g, '?');
// Server text in a prompt: one line, fixed marker, so it cannot pass for the client's own prompt.
const said = (s) => `besh: server asks: ${clean(s).replace(/\s+/g, ' ')}`;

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

// Mirror of the server lexer (core/.../lang/lex/Lexer.java): the same word breaks, quoting and nesting rules.
// Anything the mirror is unsure of (a lex error, an unterminated quote) means: nothing is typed.
// It mirrors the lexer, not the parser: a script that lexes but does not parse may still name its `@` words.
const isBreak = (c) => c === ' ' || c === '\t' || c === '\r' || c === '\n' || c === '|' || c === ';' || c === '&' || c === '<' || c === '>'
  || c < ' ' || c === '\x7f';
const isControl = (c) => (c < ' ' && c !== '\t' && c !== '\r' && c !== '\n') || c === '\x7f';
const isWordEnd = (c) => isBreak(c) || c === "'" || c === '"' || c === '$';

/** Index after the group opened at `from` (one of ( { [ "), or -1 on a lex error. */
function group(s, from) {
  const open = [s[from]];
  let k = from + 1;
  while (open.length) {
    if (k >= s.length) return -1;
    const c = s[k], q = open[open.length - 1] === '"';
    if (q && c === '\\') k += 2;
    else if (q && c === '"') { open.pop(); k++; }
    else if (!q && c === "'") { const e = s.indexOf("'", k + 1); if (e < 0) return -1; k = e + 1; }
    else if (!q && c === '"') open.push(s[k++]);
    else if ((c === '(' || c === '{' || c === '[') ? !q : q && c === '$' && (s[k + 1] === '(' || s[k + 1] === '{')) {
      if (c === '$') k++;
      open.push(s[k++]);
    } else if (!q && (c === ')' || c === '}' || c === ']')) {
      const o = open.pop();
      if (c !== (o === '(' ? ')' : o === '{' ? '}' : ']')) return -1;
      k++;
    } else k++;
  }
  return k;
}

/**
 * The `@` words the user typed literally: inputs, and `> @path` targets. A path counts only when it starts a
 * token (not mid-word), and holds no quote, backslash, `$`, backtick, brace or parenthesis.
 */
export function typedPaths(s) {
  const inputs = new Set(), targets = new Set();
  const none = { inputs: new Set(), targets: new Set() };
  if (/\r(?!\n)/.test(s)) return none; // the server ends a line at a lone CR; this mirror does not
  let prev = null, i = 0;
  const op = (o, n) => { prev = o; i += n; };
  while (i < s.length) {
    const c = s[i];
    let e = -1; // end of a token the switch below skips
    if (c === '\\' && s[i + 1] === '\n') { i += 2; continue; }
    if (c === '\\' && s[i + 1] === '\r' && s[i + 2] === '\n') { i += 3; continue; }
    if (isControl(c)) return none;
    if (c === ' ' || c === '\t' || c === '\r') { i++; continue; }
    if (c === '\n') { if (prev === '>' || prev === '>>' || prev === '<') return none; op('\n', 1); continue; }
    if (c === '#' && (i === 0 || isBreak(s[i - 1]))) { while (i < s.length && s[i] !== '\n') i++; continue; }
    if (c === '|' || c === ';' || c === '<') { op(c === '|' && s[i + 1] === '|' ? '||' : c, c === '|' && s[i + 1] === '|' ? 2 : 1); continue; }
    if (c === '>') { op(s[i + 1] === '>' ? '>>' : '>', s[i + 1] === '>' ? 2 : 1); continue; }
    if (c === '&') { if (s[i + 1] !== '&') return none; op('&&', 2); continue; }
    if (c === "'") { e = s.indexOf("'", i + 1); if (e < 0) return none; e++; }
    else if (c === '"' || c === '[') e = group(s, i);
    else if (c === '$') {
      const n = s[i + 1] ?? '';
      if (n === '(' || n === '{') e = group(s, i + 1);
      else if (n === '?') e = i + 2;
      else if (/^[\p{L}_]$/u.test(n)) {
        e = i + 1;
        for (;;) {
          while (e < s.length && /^[\p{L}\p{Nd}_]$/u.test(s[e])) e++;
          if (!(s[e] === '.' && e + 1 < s.length && /^[\p{L}_]$/u.test(s[e + 1]))) break;
          e++;
        }
      } else e = i + 1;
    } else if (c === '{') {
      let j = i + 1;
      while (j < s.length && ' \t\n\r'.includes(s[j])) j++;
      e = s[j] === '"' || s[j] === "'" ? group(s, i) : i + 1;
    } else if (c === '}') e = i + 1;
    else if (c === '@') {
      e = i + 1;
      while (e < s.length && !isBreak(s[e])) e++;
      const word = s.slice(i, e);
      if (word.length > 1 && !/['"\\$`{}()]/.test(word) && (i === 0 || isBreak(s[i - 1])) && prev !== '>>') {
        (prev === '>' ? targets : inputs).add(word.slice(1)); // `>>` target: neither (ambiguous)
      }
    } else if (s.startsWith('...', i)) e = i + 3;
    else { e = i + 1; while (e < s.length && !isWordEnd(s[e])) e++; }
    if (e < 0) return none;
    i = e; prev = 'word';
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
    if (n > cap) { await res.body.cancel().catch(() => {}); throw new Error('response too large'); }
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

  /** Header lines in body order; `var` names the variable of a Var line, so a 400's body `line` can be mapped back. */
  #headerLines({ vars, set, files, confirm, complete }) {
    const lines = [];
    if (confirm) lines.push({ text: `Confirm: ${confirm}` });
    for (const [k, v] of Object.entries(vars)) if (NAME.test(k) && v !== undefined) lines.push({ text: `Var: ${k}=${JSON.stringify(v)}`, var: k });
    for (const [p, h] of files) lines.push({ text: `File: ${/[=\s"]|[^\x20-\x7e]/.test(p) ? JSON.stringify(p) : p}=${h}` });
    if (set) lines.push({ text: `Set: ${set}` });
    if (this.render && complete === undefined) lines.push({ text: 'Render: text' });
    if (complete !== undefined) lines.push({ text: `Complete: ${complete}` });
    return lines;
  }

  #post(script, lines, signal) {
    const headers = new Headers({ 'Content-Type': 'application/x-besh' });
    for (const [k, v] of Object.entries(this.headers)) headers.set(k, v);
    return fetch(this.endpoint, { method: 'POST', headers, body: lines.map((l) => l.text + '\n').join('') + '\n' + script, redirect: 'error', signal });
  }

  /** Run one script: resolve 428s, stream the result. Returns { status, end, cutOff, ... }. */
  async run(script, { set, files = {}, discard = [], signal, maxPosts = Infinity, complete } = {}) {
    if (complete !== undefined && (!Number.isInteger(complete) || complete < 0)) throw new TypeError('offset'); // no header injection
    // A completion never uploads or downloads (protocol.md): nothing counts as typed.
    const typed = complete === undefined ? typedPaths(script) : typedPaths('');
    const handles = new Map(Object.entries(files));
    for (const d of discard) handles.set(d, '/dev/null');
    const vars = { ...this.vars };
    let confirm;
    for (let posts = 0; ; ) {
      if (posts >= maxPosts) return { stopped: true };
      if (++posts > 20) { this.err('besh: too many resolve rounds'); return { failed: true }; }
      let res;
      const hl = this.#headerLines({ vars, set, files: handles, confirm, complete });
      try { res = await this.#post(script, hl, signal); }
      catch (e) { if (signal?.aborted) return { aborted: true }; this.err(`besh: request failed: ${clean(String(e.cause?.code ?? e.message))}`); return { failed: true }; }
      if (res.status === 200) return this.#stream(res, typed, handles, signal, complete !== undefined);
      let body;
      try { body = JSON.parse(await readBounded(res, this.maxLine)); } catch { body = {}; }
      if (!body || typeof body !== 'object' || Array.isArray(body)) body = {}; // null, 1, "x" parse fine and would throw below
      this.trace?.({ status: res.status, body });
      if (posts >= maxPosts) return { stopped: true, status: res.status, body };
      if (res.status === 428 && complete !== undefined) {
        this.err('besh: unexpected 428 on completion; nothing resolved');
        return { status: 428, failed: true };
      }
      if (res.status === 428 && Array.isArray(body.missing)) {
        const r = await this.#resolve(body.missing, typed, handles, vars, signal);
        if (r.confirm) confirm = r.confirm;
        if (r.stop) return { status: 428, ...r.stop };
        continue;
      }
      if (res.status === 400 && body.where === 'header') {
        const v = Number.isInteger(body.line) ? hl[body.line - 1]?.var : undefined; // docs/protocol.md: drop the Var at `line`, never read `error`
        if (typeof body.file === 'string' && handles.get(body.file) !== '/dev/null' && handles.delete(body.file)) continue;
        if (v !== undefined && Object.hasOwn(vars, v)) { delete vars[v]; this.err(`besh: server rejected Var ${v}; retrying without it`); continue; }
      }
      const pos = Number.isInteger(body.line) && Number.isInteger(body.column)
        ? ` (${body.where === 'header' || body.where === 'script' ? body.where : '?'} ${body.line}:${body.column})` : '';
      const ra = res.headers.get('retry-after');
      this.err(clean(`besh: HTTP ${res.status}: ${body.error === undefined ? 'error' : str(body.error)}${pos}${ra ? `, retry after ${ra}s` : ''}`).replace(/\s+/g, ' '));
      return { status: res.status, body };
    }
  }

  /** Offset: UTF-16 index into the script (docs/protocol.md). Without one this would be a plain run, so it throws. */
  async complete(script, offset, o = {}) {
    if (!Number.isInteger(offset) || offset < 0 || offset > String(script).length) throw new TypeError('offset');
    return this.run(script, { ...o, complete: offset });
  }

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
        catch (e) { this.err(`besh: upload of ${JSON.stringify(clean(m.name))} failed: ${clean(e.message)}`); return { stop: { failed: true } }; }
      } else if (m.kind === 'variable') {
        if (m.name === '__proto__') { this.err('besh: refused the variable name __proto__'); return { stop: { failed: true } }; }
        if (typeof m.name !== 'string' || !NAME.test(m.name) || !this.ask) { this.err(`besh: missing variable ${clean(m.name)}`); return { stop: { failed: true } }; }
        // An empty line is an empty value; EOF (null) is not an answer, and must not run the script with `$name` set to ''.
        const a = await this.ask(`besh: value for $${m.name} (JSON or text): `);
        if (a == null) { this.err('besh: input ended before the variable was provided'); return { stop: { failed: true } }; }
        try { vars[m.name] = JSON.parse(a); } catch { vars[m.name] = a; }
      } else if (m.kind === 'confirm') confirms.push(m);
    }
    if (!confirms.length || missing.some((m) => m?.kind === 'file' || m?.kind === 'variable')) return out;
    const token = str(confirms[0].token);
    if (/[\u0000-\u001f\u007f-\u009f]/.test(token)) { this.err('besh: refused a confirm token with control characters'); return { stop: { failed: true } }; }
    for (const m of confirms) { // one token covers all; ask every prompt
      const a = this.ask ? await this.ask(`${said(m.prompt)} [y/N] `) : '';
      if (!/^y(es)?$/i.test(String(a).trim())) return { stop: { declined: true } };
    }
    return { confirm: token };
  }

  /** Staging URLs must be http(s) and, unless same-origin as the endpoint, not loopback, link-local or private. */
  #stage(url) {
    const u = safeUrl(url);
    if (u.origin === new URL(this.endpoint).origin) return u;
    const h = u.hostname.replace(/^\[|\]$/g, '').replace(/\.+$/, '').toLowerCase().replace(/%.*$/, ''); // WHATWG decodes %2e; drop an IPv6 zone id
    let v4 = /^\d+\.\d+\.\d+\.\d+$/.test(h) ? h : null; // WHATWG URL already normalises 2130706433, 0x7f.1 ...
    // ::ffff:a.b.c.d, NAT64 64:ff9b::/96 and IPv4-compatible ::a.b.c.d all normalise to hex pairs
    const mapped = /^(?:::ffff:|64:ff9b::|::)([0-9a-f]{1,4}):([0-9a-f]{1,4})$/.exec(h);
    if (mapped) { const a = parseInt(mapped[1], 16), b = parseInt(mapped[2], 16); v4 = `${a >> 8}.${a & 255}.${b >> 8}.${b & 255}`; }
    const [a, b, c] = (v4 ?? '').split('.').map(Number);
    const bad = h === 'localhost' || h.endsWith('.localhost') || h === '::' || h === '::1' || /^f[cd]/.test(h) && h.includes(':') || /^f[ef]/.test(h) && h.includes(':') && !/^fe[0-7]/.test(h)
      || (v4 && (a === 0 || a === 10 || a === 127 || (a === 169 && b === 254) || (a === 172 && b >= 16 && b < 32) || (a === 192 && b === 168) || (a === 100 && b >= 64 && b < 128)
        || (a === 198 && (b === 18 || b === 19)) || (a === 192 && b === 0 && c === 0) || a >= 224));
    if (bad) throw new Error(`host ${h} is not allowed for a staging URL`);
    return u;
  }

  async #upload(name, url, signal) {
    const u = this.#stage(url);
    const path = await safePath(this.cwd, name);
    const fh = await open(path, C.O_RDONLY | C.O_NOFOLLOW | C.O_NONBLOCK); // NONBLOCK: a FIFO must not hang the open
    let bytes;
    try {
      if (!(await fh.stat()).isFile()) throw new Error('not a regular file');
      const parts = []; let n = 0; // read at most cap+1 bytes: a growing file cannot exceed the cap
      for (;;) {
        const { bytesRead, buffer } = await fh.read(Buffer.allocUnsafe(65536), 0, 65536, null);
        if (!bytesRead) break;
        if ((n += bytesRead) > this.maxBytes) throw new Error('file exceeds the size cap');
        parts.push(buffer.subarray(0, bytesRead));
      }
      bytes = Buffer.concat(parts);
    } finally { await fh.close(); }
    // No credentials, no redirects: the URL is a bearer capability.
    const r = await fetch(u.href, { method: 'PUT', body: bytes, redirect: 'error', credentials: 'omit', signal });
    await r.body?.cancel();
    if (!r.ok) throw new Error(`PUT answered ${r.status} from ${redact(url)}`);
    return u.href;
  }

  async #download(name, url, signal) {
    const u = this.#stage(url);
    const target = await safePath(this.cwd, name);
    const existing = await lstat(target).catch(() => null);
    if (existing && (existing.isSymbolicLink() || !existing.isFile())) throw new Error('target is a symlink or not a regular file');
    if (existing && !/^y(es)?$/i.test(String((await this.ask?.(`besh: ${clean(name).replace(/\s+/g, ' ')} exists. Overwrite? [y/N] `)) ?? '').trim())) throw new Error('target exists');
    const res = await fetch(u.href, { redirect: 'error', credentials: 'omit', signal });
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
      this.trace && events.push(ev);
      if (ev.type === 'out') this.out(ev.record && typeof ev.record === 'object' && typeof ev.record.line === 'string' && Object.keys(ev.record).length === 1
        ? clean(ev.record.line) : clean(JSON.stringify(ev.record)));
      else if (ev.type === 'err') this.err(clean(ev.message));
      else if (ev.type === 'candidate') { if (result.candidates.length < 200) result.candidates.push({ text: clean(ev.text), description: clean(ev.description ?? '') }); } // 200 is the server's own cap
      else if (ev.type === 'localFile') result.localFile = true;
      else if (ev.type === 'file') {
        const ok = !completing && typeof ev.name === 'string' && typed.targets.has(ev.name) && handles.get(ev.name) !== '/dev/null' && !seen.has(ev.name);
        if (!ok) { result.refused++; this.err(`besh: refused file event for ${JSON.stringify(clean(ev.name))}: not a > @path target you typed`); return; }
        seen.add(ev.name);
        try { await this.#download(ev.name, ev.download, signal); this.err(`besh: wrote ${clean(ev.name)}`); }
        catch (e) { result.refused++; this.err(`besh: refused to write ${JSON.stringify(clean(ev.name))}: ${clean(e.message)}`); }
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

/** Any unexpected error (a hostile server can cause one) prints a fixed message: server text never reaches the terminal. */
export async function main(argv = process.argv.slice(2), env = process.env) {
  try { return await repl(argv, env); } catch { console.error('besh: internal error'); return 1; }
}

async function repl(argv, env) {
  const o = { endpoint: env.BESH_URL, render: true, set: undefined, maxBytes: undefined };
  const usage = 'usage: besh.mjs [--raw] [--set flags] [--max-bytes N] <endpoint-url>';
  if (argv.includes('--help') || argv.includes('-h')) { console.log(usage); return 0; }
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--raw') o.render = false;
    else if (argv[i] === '--set') o.set = argv[++i];
    else if (argv[i] === '--max-bytes') o.maxBytes = Number(argv[++i]);
    else o.endpoint = argv[i];
  }
  if (!o.endpoint) { console.error(usage); return 2; }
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
  const ask = async (p) => {
    discard();
    process.stderr.write(p);
    const r = await next();
    return r.done || r.lost ? null : r.value; // EOF or a lost paste is null, never ''
  };
  const client = new Client({ endpoint: o.endpoint, render: o.render, ask, ...(o.maxBytes ? { maxBytes: o.maxBytes } : {}),
    headers: env.BESH_TOKEN ? { Authorization: `Bearer ${env.BESH_TOKEN}` } : {} });
  try {
    for (;;) {
      if (lost) discard();
      process.stderr.write('besh> ');
      const r = await next();
      if (r.done) break;
      if (r.lost) continue;
      if (!r.value.trim()) continue;
      const ac = new AbortController();
      const onInt = () => ac.abort(); // Ctrl-C closes the connection, which cancels the pipeline
      process.once('SIGINT', onInt);
      await client.run(r.value, { set: o.set, signal: ac.signal });
      process.off('SIGINT', onInt);
    }
  } finally { rl.close(); process.stdin.destroy(); }
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main();
