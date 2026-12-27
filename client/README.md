# besh-client

Run [besh](https://github.com/dimipaun/besh) scripts from Node or a web page. The client sends the script, hands you the output while it arrives, asks your code before anything that needs a confirmation, and always tells you how the run ended. The screen or terminal around it is yours.

It does not transfer files: a script that reads `@path` is `unsupported`.

## Install

```sh
npm install besh-client
```

This works once 0.1.0 is published. Until then, run `npm ci && npm pack` in the `client/` folder of the repository and install the `.tgz` file it writes.

- **Node** 22.13 or later, with `import` or `require`.
- **Browsers:** Chrome 114, Firefox 135, Safari 18.4 or later. Only Chrome is tested.
- **Server:** besh 0.3.0 or later. With 0.2.0 it works from Node and from a page on the server's own origin, but a request that arrives twice runs twice; a page on another origin fails with `cutOff`.
- **TypeScript:** the types are included. A CommonJS project with `"module": "node16"` fails with error TS1479: use `"node20"` or `"nodenext"` instead.

## In Node

Save this as `example.mjs`, put scripts of your own server in the last three lines, and run it with `BESH_URL` and `BESH_TOKEN` set. It prints output as it arrives, asks before a script that needs a confirmation, and starts a background job.

```js
import { createInterface } from 'node:readline/promises';
import { BeshClient, clean, oneLine } from 'besh-client';

const client = new BeshClient({
  endpoint: process.env.BESH_URL,
  headers: { Authorization: `Bearer ${process.env.BESH_TOKEN}` },
});

async function confirm(items) {
  const terminal = createInterface({ input: process.stdin, output: process.stdout });
  try {
    if (items[0].repeated) console.log('The server asks again:');
    for (const { prompt } of items) console.log(prompt);
    const answer = await terminal.question('Continue? [y/N] ');
    return answer.trim().toLowerCase() === 'y';
  } finally {
    terminal.close();
  }
}

function describe(result) {
  switch (result.kind) {
    case 'end': return `finished with status ${result.status}`;
    case 'detached': return `runs in the background as ${oneLine(result.id)}`;
    case 'refused': return `refused (${result.httpStatus}): ${oneLine(result.error ?? result.body)}`;
    case 'cutOff': return result.reason;
    default: return result.kind;
  }
}

async function run(script, options) {
  const result = await client.run(script, {
    ...options,
    confirm,
    onOut: (record) => console.log(clean(JSON.stringify(record))),
    onErr: (message) => console.error(clean(message)),
  });
  console.log(`${script}: ${describe(result)}`);
  if (result.started) console.log('It may have run. Check before you run it again.');
}

await run('slow-count');
await run('company --remove 101');
await run('slow-count', { detach: true });
```

## In a browser

A complete page. Serve the package's `dist` folder, here as `/besh-client/`, and put your endpoint in `data-endpoint`. The server must allow the page's origin, even when the page comes from the same server.

```html
<!doctype html>
<html lang="en">
<meta charset="utf-8">
<title>besh</title>
<script type="importmap">
  { "imports": { "besh-client": "/besh-client/index.js" } }
</script>
<main data-endpoint="/besh">
  <p><label>Token <input id="token" type="password" autocomplete="off"></label></p>
  <p><label>Script <input id="script" size="60" value="company --remove 101"></label></p>
  <button id="run">Run</button>
  <pre id="output" role="log"></pre>
</main>
<script type="module">
  import { BeshClient, clean } from 'besh-client';

  const [token, script, button, output] = ['token', 'script', 'run', 'output'].map((id) => document.getElementById(id));
  const print = (text) => { output.textContent += `${clean(text)}\n`; };

  const client = new BeshClient({
    endpoint: document.querySelector('main').dataset.endpoint,
    headers: () => ({ Authorization: `Bearer ${token.value}` }),
  });

  button.addEventListener('click', async () => {
    button.disabled = true;
    output.textContent = '';
    try {
      const result = await client.run(script.value, {
        onOut: (record) => print(JSON.stringify(record)),
        onErr: print,
        confirm: (items) => window.confirm(items.map(({ prompt }) => prompt).join('\n')),
      });
      if (result.kind === 'end') print(`Finished with status ${result.status}.`);
      else print(`${result.kind}: ${result.error ?? result.reason ?? result.body ?? ''}`);
      if (result.started) print('It may have run. Check before you run it again.');
    } catch (error) {
      print(`Error: ${error.message}`);
    } finally {
      button.disabled = false;
    }
  });
</script>
</html>
```

## Results

`run` gives you one of these. Look at `kind` first.

| `kind` | What happened | Send it again? |
| --- | --- | --- |
| `end` | The script ran. `status` is 0 when it succeeded, `vars` holds its variables, and `skippedFiles` names the files it wrote with `> @path`, which the client does not fetch. | Not needed. After another `status`, a part of it may have taken effect: check first. |
| `detached` | The server accepted the script as a background job. `id` is its name for the job. | No, that can start a second job. |
| `refused`, `started: false` | The server said no and nothing ran. `httpStatus` and `body` say why; `error`, `where`, `line`, `column`, `denied`, `variable` and `retryAfter` are there when the server gave them. | Yes, once you have fixed the cause. After a 429, wait `retryAfter` seconds. |
| `refused`, `started: true` | The server, or a proxy before it, failed (a 5xx), or the browser sent the request twice and the server refused the second one (a 409, see below). | **Not by yourself.** The script may have run: check first. |
| `declined` | Your `confirm` did not return `true`, your `variable` returned `undefined`, there is no such callback, or the server kept asking. Nothing ran. | Yes, if the user wants to. |
| `unsupported` | The script needs something this client cannot send, such as a file. Nothing ran. | No, change the script. |
| `cancelled` | Your `signal` was aborted. | With `started: false`, yes. With `started: true`, **not by yourself**: the script may have run, so check first. |
| `cutOff` | No complete answer came. `reason` says where it stopped. | **Not by yourself.** The script may have run: check first. |

`complete(script, offset)` runs nothing, so you can always ask again. It gives `candidates`, or `refused`, `cancelled` or `cutOff`.

`run` rejects when you use it wrongly, for example for a second script while one is running, and when one of your callbacks throws. An error from `onOut` or `onErr` comes after the script started, so check before you send it again.

**A background job without an answer.** When a run with `detach: true` ends as `cutOff`, or as anything else with `started: true`, the job may exist. List the jobs on your server before you send it again.

**`cutOff` when nothing ran.** A redirect to a login page, an origin the server does not allow and a failed CORS preflight all look like a lost connection. If every run ends as `cutOff`, check these first.

**Browsers can send a request twice.** When a connection breaks before an answer starts, Chrome may send the same request again without telling the page, also after a confirmation. The client gives every request an id, and besh 0.3.0 or later refuses the second one with a 409, so the script does not run twice. In rare cases the second one is refused before that check, for example with a 401 because the login just expired: then the result says `started: false` although the script ran. An older server, or another server process behind a load balancer, does not recognise it: there, make commands that delete or change something safe to repeat.

## Showing server text

Output and errors reach you exactly as the server sent them, and they can hold characters that rewrite a terminal or reverse the text around them.

- `clean(text)` replaces those characters with `?` and keeps tabs and line breaks. Use it for everything you print.
- `oneLine(text)` does the same and puts the text on one line. Use it inside a sentence of your own.
- `command` and `prompt` in `confirm` have been through `oneLine` already.
- In a page, insert server text with `textContent`, never as HTML. `clean` does not make HTML safe.

## Good to know

**Options**

- `new BeshClient({ endpoint, headers, credentials, fetch, vars, limits })`. `credentials` is `'same-origin'` by default: a page that signs in with a cookie on another origin needs `'include'`. `vars` are the variables to start with. `limits` caps what the client reads: `line` (1,048,576 characters), `depth` of the JSON (64 levels) and `errorBody` (65,536 bytes).
- `run(script, { set, render, detach, signal, onOut, onErr, confirm, variable })`. `set` takes shell flags, such as `['errexit']`. With `render: 'text'` the server sends its output as lines of text, `{ line: '…' }`. `variable(name)` gives a value the script lacks.

**Credentials**

- A `headers` object is read at each request. For credentials that expire, give a function: it is called before each request, and once more in a run after a 401, with `{ unauthorized: true }`, so that you can get a new token. With an object, a 401 is `refused` at once.
- `Host`, `Content-Length` and similar headers cannot be set. Node ignores `Host`, and the others give `cutOff`. Browsers ignore them all.

**Variables**

- After an `end`, `client.vars` holds the script's variables, and the next script starts with them. It is a copy: to change a variable, assign `client.vars = { ...client.vars, name: value }`.
- JavaScript rounds integers above 2^53. A variable you leave alone still goes back to the server exactly. In records you see the rounded number, so let the script carry large ids in a variable or as text.
- Changing one field inside a record variable writes the whole record again, and rounds the large integers in it.
- Variables you save yourself and give to a new client are rounded too. And assigning exactly the rounded number you see changes nothing: assign `client.vars` without the variable first, then with it.

**Time and limits**

- A slow `onOut` or `onErr` can make the script wait, while its time limit on the server (30 seconds by default) keeps counting. Collect the records and do slow work after the run.
- A server can limit how many requests a user has at once. A run right after another one, or a `complete` during a run, can then be `refused` with status 429.
- The client has no timeout. Even an error answer that never ends holds the call until you cancel, so where that matters give a `signal`, such as `AbortSignal.timeout(60_000)`.

**Your own `fetch`**

- A `fetch` you pass in must hand on `signal` and `redirect: 'error'`, and must not read the response body.

The [protocol](https://github.com/dimipaun/besh/blob/main/docs/protocol.md) has the details. Changes are in [CHANGELOG.md](https://github.com/dimipaun/besh/blob/main/client/CHANGELOG.md).
