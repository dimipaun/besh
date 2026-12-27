import { NAME } from './events.js';
import type { Flag, Json, Vars } from './types.js';

export const CONTROL = /[\x00-\x1f\x7f-\x9f]/;
const FLAGS: readonly unknown[] = ['errexit', 'nounset', 'pipefail'] satisfies Flag[];
const MAX_DEPTH = 1000; // far above any server's limit; it also ends a cycle
// TypeScript 5.9 has no type for it.
const { isRawJSON } = JSON as unknown as { isRawJSON?(value: unknown): boolean };

function checkName(name: string): void {
  if (typeof name !== 'string' || !NAME.test(name) || name === '__proto__') throw new TypeError('invalid variable name');
}

/** Like JSON.stringify, but it throws where that would drop or change a value. */
function toJson(value: unknown, depth = 0): string {
  if (value === null || typeof value === 'boolean' || typeof value === 'string' || Number.isFinite(value)) return JSON.stringify(value);
  if (typeof value === 'object' && depth < MAX_DEPTH) {
    if (Array.isArray(value)) return `[${Array.from(value, (v) => toJson(v, depth + 1)).join()}]`;
    const proto = Object.getPrototypeOf(value);
    // Plain objects only, of any realm: a Date, a Map or a decimal class is not JSON.
    if ((proto === null || Object.getPrototypeOf(proto) === null) && !isRawJSON?.(value)) {
      return `{${Object.entries(value).map(([k, v]) => `${JSON.stringify(k)}:${toJson(v, depth + 1)}`).join()}}`;
    }
  }
  throw new TypeError('a variable value is not JSON');
}

/** The variables of a client, each as its exact JSON text, because JavaScript rounds large integers. */
export class VarStore {
  #texts = new Map<string, string>();

  get(): Vars {
    return Object.fromEntries(Array.from(this.#texts, ([name, text]) => [name, JSON.parse(text) as Json]));
  }

  /** A value equal to the one `get` shows keeps its exact text. */
  set(vars: Vars): void {
    const next = new Map<string, string>();
    for (const [name, value] of Object.entries(vars)) {
      checkName(name);
      const text = toJson(value);
      const old = this.#texts.get(name);
      next.set(name, old !== undefined && toJson(JSON.parse(old)) === text ? old : text);
    }
    this.#texts = next;
  }

  replace(texts: Map<string, string>): void {
    for (const [name, text] of texts) {
      checkName(name);
      let value: unknown;
      try { value = JSON.parse(text); } catch { /* its message quotes the text */ }
      toJson(value);
      if (/[\r\n]/.test(text)) throw new TypeError('a variable is not one line of JSON');
    }
    this.#texts = new Map(texts);
  }

  put(name: string, value: Json): void {
    checkName(name);
    this.#texts.set(name, toJson(value));
  }

  copy(): VarStore {
    const copy = new VarStore();
    copy.#texts = new Map(this.#texts);
    return copy;
  }

  texts(): ReadonlyMap<string, string> {
    return this.#texts;
  }
}

/** `varAt` gives the variable on a line of the body, counted from 1. */
export function buildBody(
  script: string,
  vars: VarStore,
  { set, render, detach, complete, confirm, files = new Map() }: {
    set?: Flag[]; render?: 'text'; detach?: boolean; complete?: number; confirm?: string; files?: ReadonlyMap<string, string>;
  },
): { body: string; varAt(line: number): string | undefined } {
  const flags = [...(set ?? [])];
  if (!flags.every((flag) => FLAGS.includes(flag))) throw new TypeError('unknown flag in set');
  if (render !== undefined && render !== 'text') throw new TypeError('render must be "text"');
  if (detach && (render !== undefined || complete !== undefined)) throw new TypeError('detach cannot be combined with render or complete');
  if (complete !== undefined && !(Number.isInteger(complete) && complete >= 0 && complete <= script.length)) {
    throw new TypeError('the offset is not a position in the script');
  }
  if (confirm !== undefined && CONTROL.test(confirm)) throw new TypeError('invalid confirmation token');

  const names = [...vars.texts().keys()];
  const lines = Array.from(vars.texts(), ([name, text]) => `Var: ${name}=${text}`);
  // After the Var lines: `varAt` counts on those being first.
  for (const [path, url] of files) lines.push(`File: ${/[="\s]|[^\x20-\x7e]/.test(path) ? JSON.stringify(path) : path}=${url}`);
  if (flags.length) lines.push(`Set: ${flags.join(' ')}`);
  if (render) lines.push('Render: text');
  if (complete !== undefined) lines.push(`Complete: ${complete}`);
  if (detach) lines.push('Detach: true');
  if (confirm !== undefined) lines.push(`Confirm: ${confirm}`);
  return { body: `${lines.map((line) => `${line}\n`).join('')}\n${script}`, varAt: (line) => names[line - 1] };
}
