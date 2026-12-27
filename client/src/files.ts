/// <reference types="node" />
import { randomUUID } from 'node:crypto';
import { constants, type Stats } from 'node:fs';
import { link, lstat, open, realpath, rename, unlink } from 'node:fs/promises';
import { basename, dirname, isAbsolute, join, resolve, sep } from 'node:path';
import { stageUrl } from './stage.js';
import { oneLine } from './text.js';
import { typedPaths } from './typed.js';
import type { FileTransfer } from './types.js';

export interface LocalFilesOptions {
  /** Nothing outside this folder is read or written. */
  folder: string;
  /** Whether to replace a file that exists: only `true` does. Without it, such a file is kept. */
  overwrite?(name: string): boolean | Promise<boolean>;
  /** Largest file, in bytes, up or down. 50 MiB when absent. */
  maxBytes?: number;
}

// A reason is always one of these texts: an error's own message can hold the URL, which is a secret.
const BAD_PATH = 'the path is not allowed';
const BAD_URL = 'the URL is not allowed';
const NOT_FILE = 'it is not a regular file';
const NO_READ = 'it cannot be read';
const TOO_LARGE = 'it is larger than the limit';
const UPLOAD_FAILED = 'the upload failed';
const DOWNLOAD_FAILED = 'the download failed';
const EXISTS = 'it exists already';
const NO_WRITE = 'it cannot be written';

const discard = (res: Response): void => { res.body?.cancel().catch(() => {}); };

/** What is at `path` itself, not behind a symlink; undefined when nothing is. */
const statOf = (path: string): Promise<Stats | undefined> => lstat(path).catch((error) => {
  if (error.code === 'ENOENT') return undefined;
  throw error;
});

/** The full path of `name`, or undefined when it is not inside `folder` after symlinks. Rejects when its folder is missing. */
async function pathIn(folder: string, name: string): Promise<string | undefined> {
  if (!name || /[\u0000-\u001f]/.test(name) || isAbsolute(name) || /^[A-Za-z]:|^[\\/]|[\\/]$/.test(name)
    || name.split(/[\\/]/).includes('..')) return undefined;
  const full = resolve(folder, name);
  const root = await realpath(folder);
  const dir = await realpath(dirname(full));
  if (dir !== root && !dir.startsWith(root.endsWith(sep) ? root : root + sep)) return undefined;
  return join(dir, basename(full));
}

/** The content of a regular file, or the reason there is none. */
async function read(path: string, maxBytes: number): Promise<Uint8Array<ArrayBuffer> | string> {
  if (!(await lstat(path)).isFile()) return NOT_FILE;
  // It can change after that check: do not follow a symlink, nor hang on a FIFO.
  const file = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    if (!(await file.stat()).isFile()) return NOT_FILE;
    const parts = [];
    for (let size = 0; ;) { // counted here, because the file can grow
      const { bytesRead, buffer } = await file.read(Buffer.allocUnsafe(65536), 0, 65536, null);
      if (!bytesRead) return Buffer.concat(parts);
      if ((size += bytesRead) > maxBytes) return TOO_LARGE;
      parts.push(buffer.subarray(0, bytesRead));
    }
  } finally { await file.close(); }
}

/** Writes the body to a temporary file and puts that at `target`, where `existing` was when the user was asked. */
async function save(
  res: Response, { folder, name, target, existing, maxBytes, signal }: {
    folder: string; name: string; target: string; existing: Stats | undefined; maxBytes: number; signal: AbortSignal;
  },
): Promise<string | undefined> {
  const reader = res.body?.getReader();
  const temporary = join(dirname(target), `.besh-${randomUUID()}.tmp`);
  try {
    // A folder on the path can have become a symlink since the first check.
    // shortcut: one that does so between this check and the open still leads outside; to close that, Node needs an openat.
    if (await pathIn(folder, name) !== target) return BAD_PATH;
    const file = await open(temporary, 'wx', 0o600);
    let now: Stats | undefined;
    try {
      for (let size = 0; ;) {
        let next;
        try { next = await reader?.read(); } catch { return DOWNLOAD_FAILED; }
        if (!next || next.done) break;
        if ((size += next.value.length) > maxBytes) return TOO_LARGE;
        await file.writeFile(next.value); // unlike `write`, it always writes all of it
      }
      now = existing && await statOf(target);
      if (existing && now) {
        // The user agreed to lose the file that was there, not another one or what was written to it since.
        if ((['dev', 'ino', 'size', 'mtimeMs'] as const).some((key) => now![key] !== existing[key]) || !now.isFile()) return EXISTS;
        await file.chmod(now.mode & 0o777);
      }
    } finally { await file.close(); }
    if (signal.aborted) return DOWNLOAD_FAILED;
    if (now) await rename(temporary, target);
    else await link(temporary, target); // unlike `rename`, it never replaces a file
    return undefined;
  } catch (error) {
    return (error as NodeJS.ErrnoException).code === 'EEXIST' ? EXISTS : NO_WRITE;
  } finally {
    reader?.cancel().catch(() => {});
    await unlink(temporary).catch(() => {}); // it is gone after a rename, and stays behind if its folder was renamed meanwhile
  }
}

/** Reads and writes the files a script names, in one folder. For the `files` option of `BeshClient`. */
export function localFiles(options: LocalFilesOptions): FileTransfer {
  const { folder, overwrite, maxBytes = 50 * 1024 * 1024 } = options;
  if (typeof folder !== 'string' || !folder) throw new TypeError('folder must be a path');
  if (overwrite !== undefined && typeof overwrite !== 'function') throw new TypeError('overwrite must be a function');
  if (typeof maxBytes !== 'number' || !(maxBytes > 0)) throw new TypeError('maxBytes must be a number above 0');
  const root = resolve(folder);

  // The URL is a secret that gives access by itself, so no credentials go with it and no redirect is followed.
  const send = (url: URL, init: RequestInit): Promise<Response> =>
    globalThis.fetch(url.href, { ...init, redirect: 'error', credentials: 'omit' });

  return {
    typed: typedPaths,

    async upload(name, uploadUrl, { endpoint, signal }) {
      let url, content;
      try { url = stageUrl(uploadUrl, endpoint); } catch { return BAD_URL; }
      try {
        const path = await pathIn(root, name);
        if (!path) return BAD_PATH;
        content = await read(path, maxBytes);
      } catch { return NO_READ; }
      if (typeof content === 'string') return content;
      try {
        const res = await send(url, { method: 'PUT', body: content, signal });
        discard(res);
        return res.ok ? undefined : UPLOAD_FAILED;
      } catch { return UPLOAD_FAILED; }
    },

    async download(name, downloadUrl, { endpoint, signal }) {
      let url, target, existing;
      try { url = stageUrl(downloadUrl, endpoint); } catch { return BAD_URL; }
      try {
        target = await pathIn(root, name);
        if (!target) return BAD_PATH;
        existing = await statOf(target);
      } catch { return NO_WRITE; }
      if (existing) {
        if (!existing.isFile()) return NOT_FILE;
        if (signal.aborted) return DOWNLOAD_FAILED;
        if (await overwrite?.call(options, oneLine(name)) !== true) return EXISTS; // its own error is the only one that leaves here
      }
      let res;
      // Uncompressed, because `fetch` gives a compressed body that was cut short as if it were whole.
      try { res = await send(url, { headers: { 'Accept-Encoding': 'identity' }, signal }); } catch { return DOWNLOAD_FAILED; }
      const whole = res.status === 200 && (res.headers.get('content-encoding') ?? 'identity').toLowerCase() === 'identity';
      if (whole && !(Number(res.headers.get('content-length')) > maxBytes)) {
        return save(res, { folder: root, name, target, existing, maxBytes, signal });
      }
      discard(res);
      return whole ? TOO_LARGE : DOWNLOAD_FAILED;
    },
  };
}
