// The client in the installed Chrome, on a page of another origin than the server's.
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import http from 'node:http';
import { test } from 'node:test';
import { chromium } from 'playwright-core';
import { startDemo } from './demo.mjs';

const read = (path) => readFileSync(new URL(`../../${path}`, import.meta.url), 'utf8');

/** Serves the pages, and dist/ where the README has it. `asked` gets the path of every request. */
async function serve(t, pages, asked) {
  const server = http.createServer((req, res) => {
    asked.push(req.url);
    const file = /^\/besh-client\/(\w+\.js)$/.exec(req.url)?.[1];
    const text = file ? read(`dist/${file}`) : pages[req.url];
    res.writeHead(text === undefined ? 404 : 200, { 'Content-Type': file ? 'text/javascript' : 'text/html' }).end(text);
  });
  t.after(() => { server.close(); server.closeAllConnections(); });
  await once(server.listen(0, '127.0.0.1'), 'listening');
  return server.address().port;
}

test('the client in Chrome', async (t) => {
  const pages = { '/': '<!doctype html><title>blank</title>' };
  const asked = [];
  const port = await serve(t, pages, asked);
  const origin = `http://localhost:${port}`;
  const endpoint = await startDemo(t, `--origin ${origin}`);
  pages['/readme'] = /^```html\n(.*?)^```$/ms.exec(read('README.md'))[1]
    .replace('data-endpoint="/besh"', `data-endpoint="${endpoint}"`);
  const browser = await chromium.launch({ channel: 'chrome' });
  t.after(() => browser.close());

  /** Tests on a page of its own. An uncaught error of the page fails the test. */
  const inChrome = (name, url, work) => t.test(name, { timeout: 60_000 }, async () => {
    const page = await browser.newPage();
    try {
      const uncaught = new Promise((_, reject) => { page.on('pageerror', reject); });
      await Promise.race([uncaught, page.goto(url).then(() => work(page))]);
    } finally {
      await page.close();
    }
  });

  /** Runs a script in the page. With `cancel`, it cancels at the first record and then runs another script. */
  const run = (page, script, { cancel = false } = {}) => page.evaluate(async ([endpoint, script, cancel]) => {
    const { BeshClient } = await import('/besh-client/index.js');
    const client = new BeshClient({ endpoint, headers: { Authorization: 'Bearer test-token-not-secret' } });
    const controller = new AbortController();
    const records = [], times = [], asked = [];
    const result = await client.run(script, {
      signal: controller.signal,
      onOut: (record) => {
        records.push(record);
        times.push(performance.now());
        if (cancel) controller.abort();
      },
      confirm: (items) => { asked.push(...items); return true; },
    });
    times.push(performance.now());
    return { result, records, times, asked, next: cancel ? await client.run('company --info 101') : undefined };
  }, [endpoint, script, cancel]);

  const END = { kind: 'end', status: 0, vars: {}, skippedFiles: [] };

  await inChrome('hands over a record before the server ends', origin, async (page) => {
    const { result, records, times } = await run(page, 'slow-count');
    assert.deepEqual(result, END);
    assert.deepEqual(records, [{ n: 1 }, { n: 2 }]);
    // The server is silent for 1.5 s between the two; a buffered answer hands them over together.
    assert.ok(times[1] - times[0] > 500, `the second record came ${times[1] - times[0]} ms after the first`);
  });

  await inChrome('confirms a command', origin, async (page) => {
    const { result, records, asked } = await run(page, 'company --remove 101');
    assert.deepEqual(asked, [{ command: 'company', prompt: 'Remove company 101?', repeated: false }]);
    assert.deepEqual(result, END);
    assert.deepEqual(records, [{ removed: 101 }]);
  });

  await inChrome('cancels a script, closes its connection and can run the next one', origin, async (page) => {
    const closed = page.waitForEvent('requestfailed');
    const [{ result, records, times, next }, request] = await Promise.all([run(page, 'slow-count', { cancel: true }), closed]);
    assert.deepEqual(result, { kind: 'cancelled', started: true });
    assert.deepEqual(records, [{ n: 1 }]);
    assert.ok(times[1] - times[0] < 1000, `the result came ${times[1] - times[0]} ms after the cancel`);
    assert.equal(request.postData(), '\nslow-count');
    assert.equal(request.failure().errorText, 'net::ERR_ABORTED');
    assert.deepEqual(next, END);
  });

  await inChrome('is cut off on a page of an origin that the server does not allow', `http://127.0.0.1:${port}`, async (page) => {
    const { result } = await run(page, 'slow-count');
    assert.equal(result.kind, 'cutOff');
  });

  await inChrome('runs the example of the README', `${origin}/readme`, async (page) => {
    const prompts = [];
    page.on('dialog', (dialog) => { prompts.push(dialog.message()); return dialog.accept(); });
    await page.fill('#token', 'test-token-not-secret');
    await page.click('#run');
    await page.waitForSelector('#run:enabled'); // the click disabled it at once
    assert.equal(await page.textContent('#output'), '{"removed":101}\nFinished with status 0.\n');
    assert.deepEqual(prompts, ['Remove company 101?']);
  });

  await t.test('never loads the code for files', () => {
    assert.ok(asked.includes('/besh-client/index.js') && asked.includes('/besh-client/client.js'), String(asked));
    for (const file of ['files', 'typed']) assert.ok(!asked.includes(`/besh-client/${file}.js`), file);
  });
});
