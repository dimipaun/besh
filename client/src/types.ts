export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
export type Vars = Record<string, Json>;
export type Flag = 'errexit' | 'nounset' | 'pipefail';
type Awaitable<T> = T | Promise<T>;

export type HeaderSource =
  | Record<string, string>
  | ((context: { unauthorized: boolean }) => Awaitable<Record<string, string>>);

export interface Limits {
  /** Longest NDJSON line, in characters. */
  line: number;
  /** Deepest JSON nesting, in levels. */
  depth: number;
  /** Longest error body, in bytes. */
  errorBody: number;
}

export interface ClientOptions {
  endpoint: string;
  headers?: HeaderSource;
  credentials?: 'omit' | 'same-origin' | 'include';
  fetch?: typeof fetch;
  vars?: Vars;
  limits?: Partial<Limits>;
}

export interface ConfirmItem { command: string; prompt: string; repeated: boolean }
export interface MissingItem { kind: string; name: string }

export interface RunOptions {
  set?: Flag[];
  render?: 'text';
  detach?: boolean;
  signal?: AbortSignal;
  /** A returned promise is awaited before the next event is read. */
  onOut?(record: Record<string, Json>): unknown;
  /** A returned promise is awaited before the next event is read. */
  onErr?(message: string): unknown;
  confirm?(items: ConfirmItem[]): Awaitable<boolean>;
  variable?(name: string): Awaitable<Json | undefined>;
}

export interface End { kind: 'end'; status: number; vars: Vars; skippedFiles: string[] }
export interface Detached { kind: 'detached'; id: string }
export interface Refused {
  kind: 'refused';
  httpStatus: number;
  started: boolean;
  body: string;
  error?: string;
  where?: 'header' | 'script';
  line?: number;
  column?: number;
  denied?: string[];
  /** Whole seconds. */
  retryAfter?: number;
  variable?: string;
}
export interface Declined { kind: 'declined'; items: MissingItem[] }
export interface Unsupported { kind: 'unsupported'; items: MissingItem[] }
export interface Cancelled { kind: 'cancelled'; started: boolean }
export interface CutOff { kind: 'cutOff'; started: boolean; reason: string }
export interface Candidate { text: string; description: string }
export interface Candidates { kind: 'candidates'; candidates: Candidate[]; localFile: boolean }

export type RunResult = End | Detached | Refused | Declined | Unsupported | Cancelled | CutOff;
export type CompleteResult = Candidates | Refused | Cancelled | CutOff;

/** Internal (not exported by index.ts): one checked event. `end.vars` maps a name to its exact JSON text (D35). */
export type WireEvent =
  | { type: 'out'; record: Record<string, Json> }
  | { type: 'err'; message: string }
  | { type: 'file'; name: string }
  | { type: 'candidate'; text: string; description: string }
  | { type: 'detached'; id: string }
  | { type: 'localFile' }
  | { type: 'end'; status: number; vars: Map<string, string> };
