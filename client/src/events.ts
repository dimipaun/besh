import type { Json, Limits, WireEvent } from './types.js';

export const NAME = /^[A-Za-z_][A-Za-z0-9_]*$/;

// TypeScript 5.9 has no types for these two.
const exact = JSON as unknown as {
  parse(text: string, reviver: (key: string, value: unknown, context: { source: string }) => unknown): unknown;
  rawJSON(text: string): unknown;
};

// Every error text here is fixed: JSON.parse quotes the server's text in its own.
const invalid = () => new Error('a line is not a valid event');

const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

function depthOf(text: string): number {
  let depth = 0, max = 0, inString = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (inString) { if (c === '\\') i++; else if (c === '"') inString = false; }
    else if (c === '"') inString = true;
    else if (c === '{' || c === '[') max = Math.max(max, ++depth);
    else if (c === '}' || c === ']') depth--;
  }
  return max;
}

export function parseJson(text: string, depth: number): unknown {
  if (depthOf(text) > depth) throw new Error('JSON is nested too deeply');
  try { return JSON.parse(text); } catch { throw new Error('the text is not JSON'); }
}

/** The variables of an `end` line, each as JSON text in which every number is as the server wrote it. */
function exactVars(line: string): Map<string, string> {
  const { vars } = exact.parse(line, (_key, value, context) =>
    (typeof value === 'number' && Number.isFinite(value) ? exact.rawJSON(context.source) : value)) as { vars: object };
  const texts = new Map<string, string>();
  for (const [name, value] of Object.entries(vars)) {
    const text = JSON.stringify(value, (_key, inner) => {
      if (typeof inner === 'number') throw invalid(); // only one that is not finite is still a number
      return inner;
    });
    if (NAME.test(name) && name !== '__proto__') texts.set(name, text);
  }
  return texts;
}

/** The event on a line, or undefined for one to skip. */
function eventOf(line: string, depth: number): WireEvent | undefined {
  const e = parseJson(line, depth);
  if (!isObject(e) || typeof e.type !== 'string') throw invalid();
  switch (e.type) {
    case 'out':
      if (isObject(e.record)) return { type: 'out', record: e.record as Record<string, Json> };
      break;
    case 'err':
      if (typeof e.message === 'string') return { type: 'err', message: e.message };
      break;
    case 'file':
      if (typeof e.name === 'string' && typeof e.download === 'string') {
        return { type: 'file', name: e.name, download: e.download };
      }
      break;
    case 'candidate':
      if (typeof e.text === 'string' && typeof e.description === 'string') {
        return { type: 'candidate', text: e.text, description: e.description };
      }
      break;
    case 'detached':
      if (typeof e.id === 'string') return { type: 'detached', id: e.id };
      break;
    case 'localFile':
      return { type: 'localFile' };
    case 'end':
      if (Number.isInteger(e.status) && isObject(e.vars)) {
        return { type: 'end', status: e.status as number, vars: exactVars(line) };
      }
      break;
    default:
      return undefined;
  }
  throw invalid();
}

const isJson = (text: string): boolean => { try { JSON.parse(text); return true; } catch { return false; } };

/** The checked events of a 200 body, up to and with `end`. The body is cancelled however this stops. */
export async function* readEvents(body: ReadableStream<Uint8Array>, limits: Limits): AsyncGenerator<WireEvent> {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let line = '';
  const add = (text: string): void => {
    if (line.length + text.length > limits.line) throw new Error('a line is too long');
    line += text;
  };
  try {
    for (;;) {
      const { done, value } = await reader.read();
      const text = done ? decoder.decode() : decoder.decode(value, { stream: true });
      let from = 0;
      // Only the new text is searched: searching the whole line for every chunk takes quadratic time.
      for (let to; (to = text.indexOf('\n', from)) >= 0; from = to + 1) {
        add(text.slice(from, to));
        const event = line.trim() ? eventOf(line, limits.depth) : undefined;
        line = '';
        if (event) yield event;
        if (event?.type === 'end') return;
      }
      add(text.slice(from));
      if (done) {
        const event = isJson(line) ? eventOf(line, limits.depth) : undefined;
        if (event) yield event;
        return;
      }
    }
  } finally {
    reader.cancel().catch(() => {}); // not awaited: it may never settle
  }
}

/** The text of a body: cut at `maxBytes` (`whole` is false then), and empty when the body breaks off. */
export async function readText(
  body: ReadableStream<Uint8Array> | null, maxBytes: number,
): Promise<{ text: string; whole: boolean }> {
  if (!body) return { text: '', whole: true };
  if (body.locked) return { text: '', whole: false }; // the host's own fetch has read it
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let text = '', left = maxBytes;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return { text: text + decoder.decode(), whole: true };
      text += decoder.decode(value.subarray(0, left), { stream: true });
      if (value.length > left) return { text, whole: false };
      left -= value.length;
    }
  } catch {
    return { text: '', whole: false };
  } finally {
    reader.cancel().catch(() => {});
  }
}
