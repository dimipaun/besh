// The demo host (http/src/test/java/.../demo/DemoMain.java) as a process. It serves until its standard input closes, so it
// also stops when the test process dies.
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = fileURLToPath(new URL('../../..', import.meta.url));
const START = 5 * 60_000; // a cold Gradle downloads itself and the dependencies, and compiles
const STOP = 30_000;

/** Starts the demo host with the arguments of its command line and gives its URL. It stops after the test `t`. */
export async function startDemo(t, args = '') {
  const child = spawn('./gradlew', ['-q', ':http:demo', ...(args ? [`--args=${args}`] : [])], { cwd: ROOT });
  let stdout = '', stderr = '';
  child.stderr.setEncoding('utf8').on('data', (text) => { stderr += text; });
  child.stdin.on('error', () => {}); // it may have exited already
  const closed = new Promise((resolve) => { child.on('close', resolve); });
  t.after(async () => {
    child.stdin.end();
    const timer = setTimeout(() => child.kill(), STOP); // Gradle then stops the host
    await closed;
    clearTimeout(timer);
  });
  return new Promise((resolve, reject) => {
    const fail = (why) => reject(new Error(`the demo host ${why}\n${stdout}${stderr}`));
    const timer = setTimeout(fail, START, `printed no URL in ${START / 1000} s`);
    child.on('error', (error) => fail(`did not start: ${error.message}`));
    child.on('close', (code) => { clearTimeout(timer); fail(`exited with status ${code}`); });
    child.stdout.setEncoding('utf8').on('data', (text) => {
      stdout += text;
      const url = /^BESH_URL=(.+)$/m.exec(stdout.slice(0, stdout.lastIndexOf('\n') + 1))?.[1];
      if (url) { clearTimeout(timer); resolve(url); }
    });
  });
}
