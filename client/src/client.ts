import { NAME, parseJson, readEvents, readText } from './events.js';
import { buildBody, CONTROL, VarStore } from './request.js';
import { oneLine } from './text.js';
import type {
  Cancelled, Candidates, ClientOptions, CompleteResult, CutOff, FileOutcome, FileTransfer, HeaderSource, Limits, MissingItem, Refused,
  RunOptions, RunResult, Vars, WireEvent,
} from './types.js';

const MAX_ASKS = 5;
const MAX_SKIPPED = 200;
const MAX_CANDIDATES = 200;

/** One call of the client, from its start to its result. */
interface Call {
  /** Aborted when the caller cancels: that closes the connection. */
  signal: AbortSignal;
  /** Whether the script may have run: false only when every POST sent so far got a 4xx other than 409. */
  started: boolean;
  /** Whether the one retry after a 401 is used up. */
  retried: boolean;
  /** Throws once the caller has cancelled. It comes right before every callback and every POST. */
  check(): void;
}

interface Item extends MissingItem { prompt: string; token: string; upload: string }

// The reason is always one of these texts: an error's own message can hold a header value.
const cutOff = (call: Call, reason: string): CutOff => ({ kind: 'cutOff', started: call.started, reason });
const FAILED = 'the request failed before an answer came';
const NOT_BESH = 'the answer is not a besh answer';
const BROKEN = 'the answer broke off or is not valid';
const NO_END = 'the answer stopped without an end event';
const NO_JOB = 'the answer ended without a detached event';
const NOT_INPUT = 'the script does not name it as an input';
const NOT_TARGET = 'the script does not name it as a target';
const KEPT_ASKING = 'the server kept asking for it';

const discard = (res: Response): void => { res.body?.cancel().catch(() => {}); };

/** Server JSON for reading fields off: it has none when it is not an object. */
function fieldsOf(text: string, depth: number): Record<string, unknown> {
  try { return Object(parseJson(text, depth)); } catch { return {}; }
}

/** An http or https URL without a user name or password, or undefined. */
function webUrl(text: unknown, base?: string): string | undefined {
  let url: URL | undefined;
  try { if (typeof text === 'string') url = new URL(text, base); } catch { /* its message can hold the URL */ }
  return url && /^https?:$/.test(url.protocol) && !url.username && !url.password ? url.href : undefined;
}

/** The items of a 428, or undefined when the client cannot use one of them. */
function itemsOf(missing: unknown, withFiles: boolean): Item[] | undefined {
  if (!Array.isArray(missing) || !missing.length) return undefined;
  const items = missing.map((item) => Object(item) as Record<string, unknown>);
  const usable = items.every(({ kind, name, prompt, token, upload }) => typeof kind === 'string' && typeof name === 'string'
    && (kind !== 'variable' || (NAME.test(name) && name !== '__proto__'))
    && (kind !== 'file' || !withFiles || webUrl(upload) !== undefined)
    && (kind !== 'confirm' || (typeof prompt === 'string' && typeof token === 'string' && token !== '' && !CONTROL.test(token))));
  const files = items.filter(({ kind }) => kind === 'file').map(({ name }) => name);
  if (withFiles && new Set(files).size < files.length) return undefined; // each repeat would be one more upload
  return usable ? items as unknown as Item[] : undefined;
}

const named = (items: Item[]): MissingItem[] => items.map(({ kind, name }) => ({ kind, name }));

function endpointOf(endpoint: string): string {
  const url = webUrl(endpoint, globalThis.location?.href);
  if (!url) throw new TypeError('endpoint must be an http or https URL without a user name or password');
  return url;
}

function limitsOf({ line = 1024 * 1024, depth = 64, errorBody = 64 * 1024 }: Partial<Limits> = {}): Limits {
  for (const limit of [line, depth, errorBody]) {
    if (typeof limit !== 'number' || !(limit > 0)) throw new TypeError('a limit must be a number above 0');
  }
  if (depth > 1000) throw new TypeError('limits.depth must not be above 1000'); // the deepest a variable can be
  return { line, depth, errorBody };
}

/** A client of one besh endpoint. It runs one script at a time and carries the variables from one to the next. */
export class BeshClient {
  readonly #endpoint: string;
  readonly #headers: HeaderSource;
  readonly #credentials: 'omit' | 'same-origin' | 'include';
  readonly #fetch: typeof fetch | undefined;
  readonly #limits: Limits;
  readonly #files: FileTransfer | undefined;
  #vars = new VarStore();
  #running = false;

  constructor({ endpoint, headers = {}, credentials = 'same-origin', fetch, vars = {}, limits, files }: ClientOptions) {
    if (!('rawJSON' in JSON)) throw new Error('besh-client needs JSON.rawJSON: Node 22.13, Chrome 114, Firefox 135, Safari 18.4 or later');
    this.#endpoint = endpointOf(endpoint);
    if (typeof headers !== 'function' && (typeof headers !== 'object' || !headers)) throw new TypeError('headers must be an object or a function');
    if (!['omit', 'same-origin', 'include'].includes(credentials)) throw new TypeError('unknown value of credentials');
    if (fetch !== undefined && typeof fetch !== 'function') throw new TypeError('fetch must be a function');
    if (files !== undefined && !(['typed', 'upload', 'download'] as const).every((name) => typeof files?.[name] === 'function')) {
      throw new TypeError('files must have the functions typed, upload and download');
    }
    this.#headers = headers;
    this.#credentials = credentials;
    this.#fetch = fetch;
    this.#limits = limitsOf(limits);
    this.#files = files;
    this.#vars.set(vars);
  }

  /** The variables the next script starts with. This is a copy: assign an object to change them. */
  get vars(): Vars { return this.#vars.get(); }
  set vars(vars: Vars) { this.#vars.set(vars); }

  /** Runs a script. It rejects only for wrong use, and with the error of a callback that throws. */
  async run(script: string, options: RunOptions = {}): Promise<RunResult> {
    if (this.#running) throw new TypeError('this client is already running a script');
    if (typeof script !== 'string') throw new TypeError('the script must be a string');
    const { set, render, detach, signal, onOut, onErr, confirm, variable } = options;
    for (const callback of [onOut, onErr, confirm, variable]) {
      if (callback !== undefined && typeof callback !== 'function') throw new TypeError('a callback must be a function');
    }
    // The run's own copies: what the caller changes meanwhile must not change the request (rule 3).
    const request = { script, vars: this.#vars.copy(), flags: { set: set && [...set], render, detach } };
    this.#running = true;
    try {
      const result = await this.#cancellable(signal, (call) => this.#resolve(call, request, { onOut, onErr, confirm, variable }));
      // Only here, where it is settled that the run was not cancelled.
      if (result.kind === 'end') this.#vars = request.vars;
      return result;
    } finally {
      this.#running = false;
    }
  }

  /** Asks for the completions at an offset of a script. It runs nothing, may overlap a run, and rejects as `run` does. */
  async complete(script: string, offset: number, { signal }: { signal?: AbortSignal } = {}): Promise<CompleteResult> {
    if (typeof script !== 'string') throw new TypeError('the script must be a string');
    // Without an offset the request would run the script.
    if (typeof offset !== 'number') throw new TypeError('the offset must be a number');
    const { body, varAt } = buildBody(script, this.#vars, { complete: offset });
    const result = await this.#cancellable(signal, async (call) => {
      const res = await this.#post(call, body);
      if ('kind' in res) return res;
      if (res.status !== 200) return this.#refused(call, res, varAt);
      const found: Candidates = { kind: 'candidates', candidates: [], localFile: false };
      return this.#stream(call, res, (event) => {
        if (event.type === 'candidate' && found.candidates.length < MAX_CANDIDATES) {
          found.candidates.push({ text: event.text, description: event.description });
        } else if (event.type === 'localFile') found.localFile = true;
        return event.type === 'end' ? found : undefined;
      });
    });
    return 'started' in result ? { ...result, started: false } : result;
  }

  /** Does `work`, or stops waiting for it as soon as the caller cancels. */
  async #cancellable<T>(signal: AbortSignal | undefined, work: (call: Call) => Promise<T>): Promise<T | Cancelled> {
    const controller = new AbortController();
    let cancel!: () => void;
    const cancelled = new Promise<Cancelled>((resolve) => {
      cancel = () => {
        resolve({ kind: 'cancelled', started: call.started });
        controller.abort();
      };
    });
    const call: Call = {
      signal: controller.signal,
      started: false,
      retried: false,
      check() {
        if (signal?.aborted) cancel(); // its event can come late, or never when another listener stops it
        controller.signal.throwIfAborted();
      },
    };
    signal?.addEventListener('abort', cancel);
    try {
      // The race also handles a late rejection of `work`.
      return await Promise.race([cancelled, work(call)]);
    } finally {
      signal?.removeEventListener('abort', cancel);
    }
  }

  /** Posts the script, and again after each 428 the caller answers. */
  async #resolve(
    call: Call,
    { script, vars, flags }: { script: string; vars: VarStore; flags: Pick<RunOptions, 'set' | 'render' | 'detach'> },
    { onOut, onErr, confirm, variable }: Pick<RunOptions, 'onOut' | 'onErr' | 'confirm' | 'variable'>,
  ): Promise<RunResult> {
    const files = flags.detach ? undefined : this.#files; // a background job has no files
    const typed = files?.typed(script);
    const context = { endpoint: this.#endpoint, signal: call.signal };
    const uploaded = new Map<string, string>(); // the URL of each file
    let token: string | undefined;
    let repeated = false;
    for (let asks = 0; ;) {
      const { body, varAt } = buildBody(script, vars, { ...flags, confirm: token, files: uploaded });
      token = undefined;
      const res = await this.#post(call, body);
      if ('kind' in res) return res;
      if (res.status === 200) {
        const outcomes = new Map<string, FileOutcome>();
        let untyped = 0;
        return this.#stream<RunResult>(call, res, async (event) => {
          if (event.type === 'out') await onOut?.(event.record);
          else if (event.type === 'err') await onErr?.(event.message);
          else if (event.type === 'file' && !outcomes.has(event.name)) {
            const { name, download } = event;
            let reason: string | undefined = NOT_TARGET;
            if (typed?.targets.has(name)) reason = await files!.download(name, download, context);
            else if (untyped++ >= MAX_SKIPPED) return undefined;
            outcomes.set(name, reason === undefined ? { name, saved: true } : { name, saved: false, reason });
          } else if (event.type === 'detached' && flags.detach) return { kind: 'detached', id: event.id };
          else if (event.type === 'end') {
            if (flags.detach) return cutOff(call, NO_JOB);
            vars.replace(event.vars);
            const all = [...outcomes.values()];
            const skippedFiles = all.filter(({ saved }) => !saved).map(({ name }) => name);
            return { kind: 'end', status: event.status, vars: vars.get(), skippedFiles, ...(files && { files: all }) };
          }
          return undefined;
        });
      }
      if (res.status !== 428) {
        const refused = await this.#refused(call, res, varAt);
        if (res.status === 400 && refused.kind === 'refused' && refused.where === 'header') {
          const { file } = fieldsOf(refused.body, this.#limits.depth);
          if (typeof file === 'string' && uploaded.delete(file)) continue; // it has expired: the server asks for it again
        }
        return refused;
      }

      const { text, whole } = await readText(res.body, this.#limits.line);
      const items = whole ? itemsOf(fieldsOf(text, this.#limits.depth).missing, !!files) : undefined;
      if (!items) return this.#refused(call, res, varAt);
      const unknown = items.filter(({ kind }) => kind !== 'variable' && kind !== 'confirm' && !(files && kind === 'file'));
      if (unknown.length) return { kind: 'unsupported', items: named(unknown) };
      const needed = items.filter(({ kind }) => kind === 'file');
      const foreign = needed.find(({ name }) => !typed!.inputs.has(name));
      if (foreign) return { kind: 'fileFailed', name: foreign.name, reason: NOT_INPUT };
      const variables = items.filter(({ kind }) => kind === 'variable');
      const declined: RunResult = { kind: 'declined', items: named(variables.length ? variables : items) };
      if (++asks === MAX_ASKS) {
        return needed.length && !variables.length ? { kind: 'fileFailed', name: needed[0]!.name, reason: KEPT_ASKING } : declined;
      }

      for (const { name } of variables) {
        call.check();
        const value = await variable?.(name);
        if (value === undefined) return declined;
        vars.put(name, value);
      }
      for (const { name, upload } of needed) {
        call.check();
        const url = webUrl(upload)!;
        const reason = await files!.upload(name, url, context);
        if (reason !== undefined) return { kind: 'fileFailed', name, reason };
        uploaded.set(name, url);
      }
      if (variables.length || needed.length) continue; // the server asks again for a confirmation beside them
      call.check();
      const answer = await confirm?.(items.map(({ name, prompt }) => ({ command: oneLine(name), prompt: oneLine(prompt), repeated })));
      if (answer !== true) return declined;
      repeated = true;
      token = items[0]!.token; // one token covers the whole script
    }
  }

  /** Sends one request, and once more after the first 401 of the call when `headers` can give new credentials. */
  async #post(call: Call, body: string): Promise<Response | CutOff> {
    // A browser may send a POST again by itself; by this id the server refuses the second one (F120). The retry keeps it,
    // because the 401 can be the answer to that second one.
    const id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
    for (let unauthorized = false; ; unauthorized = true) {
      call.check();
      const source = this.#headers;
      const given = typeof source === 'function' ? await source({ unauthorized }) : source;
      let headers: Headers;
      try { headers = new Headers(given); } catch { throw new TypeError('a header has an invalid name or value'); }
      headers.set('Content-Type', 'application/x-besh');
      headers.set('Besh-Request-Id', id);
      const send = this.#fetch ?? globalThis.fetch; // a browser's fetch fails when it is called as a method
      call.check();
      call.started = true;
      let res: Response;
      try {
        res = await send(this.#endpoint, {
          method: 'POST', headers, body, credentials: this.#credentials, redirect: 'error', signal: call.signal,
        });
      } catch { return cutOff(call, FAILED); }
      if (call.signal.aborted) discard(res); // from a fetch that ignores its signal
      call.check();
      if (res.status >= 400 && res.status < 500 && res.status !== 409) call.started = false; // 409: the first one may have run
      if (res.status !== 401 || call.retried || typeof source !== 'function') return res;
      call.retried = true;
      discard(res);
    }
  }

  /** The result for an answer that is not a 200, nor a 428 to resolve. */
  async #refused(call: Call, res: Response, varAt: (line: number) => string | undefined): Promise<Refused | CutOff> {
    if (res.status < 400 || res.status > 599) {
      discard(res);
      return cutOff(call, NOT_BESH);
    }
    if (res.status === 428) { // without its body, which can hold a token or an upload URL
      discard(res);
      return { kind: 'refused', httpStatus: 428, started: call.started, body: '' };
    }
    const { text, whole } = await readText(res.body, this.#limits.errorBody);
    const result: Refused = { kind: 'refused', httpStatus: res.status, started: call.started, body: text };
    const { error, where, line, column, denied } = whole ? fieldsOf(text, this.#limits.depth) : {};
    const position = (n: unknown): n is number => Number.isSafeInteger(n) && (n as number) > 0;
    if (typeof error === 'string') result.error = error;
    if (where === 'header' || where === 'script') result.where = where;
    if (position(line)) result.line = line;
    if (position(column)) result.column = column;
    if (Array.isArray(denied) && denied.every((name) => typeof name === 'string')) result.denied = denied;
    const variable = where === 'header' && position(line) ? varAt(line) : undefined;
    if (variable !== undefined) result.variable = variable;
    const retryAfter = res.headers.get('retry-after') ?? '';
    if (/^\d{1,15}$/.test(retryAfter)) result.retryAfter = Number(retryAfter); // the other form is a date
    return result;
  }

  /** Hands the events of a 200 to `handle`, one at a time, until it returns a result. */
  async #stream<T extends object>(
    call: Call, res: Response, handle: (event: WireEvent) => T | undefined | Promise<T | undefined>,
  ): Promise<T | CutOff> {
    const type = res.headers.get('content-type')?.split(';')[0]!.trim().toLowerCase();
    if (!res.body || type !== 'application/x-ndjson') {
      discard(res);
      return cutOff(call, NOT_BESH);
    }
    const events = readEvents(res.body, this.#limits);
    try {
      for (;;) {
        let next;
        try { next = await events.next(); } catch { return cutOff(call, BROKEN); }
        if (next.done) return cutOff(call, NO_END);
        call.check();
        const result = await handle(next.value);
        if (result) return result;
      }
    } finally {
      void events.return(undefined); // closes the connection when it stops before the end
    }
  }
}
