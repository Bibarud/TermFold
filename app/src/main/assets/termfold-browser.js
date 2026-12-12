#!/opt/node/bin/node
// termfold-browser: lets agents use TermFold's preview browser.
//
//   termfold-browser open http://localhost:5173     termfold-browser snapshot
//   termfold-browser click 12                       termfold-browser fill 15 "hi@example.com"
//   termfold-browser screenshot                     termfold-browser console --errors
//   termfold-browser mcp                            (an MCP server on stdio, for agents)
//
// It talks to the TermFold app over loopback, with the key the app writes to
// ~/.termfold/browser.json. Installed by TermFold; changes here are overwritten.
'use strict';
const fs = require('fs');
const http = require('http');
const path = require('path');
const os = require('os');

const VERSION = '1';

function config() {
  const file = path.join(os.homedir() || '/root', '.termfold', 'browser.json');
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (e) {
    throw new Error('The TermFold browser is not available (no ' + file + '). Is the TermFold app open?');
  }
}

function call(action, args) {
  const { port, token } = config();
  // The agent's working folder: screenshots and relative uploads go to its project.
  const body = Buffer.from(JSON.stringify({ token, action, args: Object.assign({ cwd: process.cwd() }, args || {}) }));
  return new Promise((resolve, reject) => {
    const req = http.request(
      { host: '127.0.0.1', port, path: '/v1', method: 'POST', headers: { 'Content-Type': 'application/json', 'Content-Length': body.length } },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          try {
            resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
          } catch (e) {
            reject(new Error('Unreadable answer from TermFold.'));
          }
        });
      },
    );
    req.setTimeout(120000, () => req.destroy(new Error('TermFold did not answer in time.')));
    req.on('error', (e) => reject(new Error('Could not reach the TermFold browser (' + e.message + '). Is the TermFold app open?')));
    req.end(body);
  });
}

// ---- Tools -------------------------------------------------------------------------------------

const REF = { type: 'integer', minimum: 1 };
const TEXT_TARGET = { type: 'string', minLength: 1 };
const SELECTOR = { type: 'string', minLength: 1 };

const TOOLS = [
  { name: 'browser_open', action: 'open', description: 'Open URL, localhost port or project file.', props: { url: { type: 'string' } }, required: ['url'] },
  { name: 'browser_snapshot', action: 'snapshot', description: 'Visible controls by ref. find searches all, scope limits to a ref/CSS subtree, changed returns deltas (+ new, ~ updated, - removed), all includes offscreen. Full list: /tmp/termfold-browser/snapshot.txt.', props: { find: { type: 'string' }, scope: { type: 'string' }, changed: { type: 'boolean' }, all: { type: 'boolean' }, links: { type: 'boolean' } } },
  { name: 'browser_outline', action: 'outline', description: 'Page headings.', props: {} },
  { name: 'browser_click', action: 'click', description: 'Tap by ref, unique text, CSS or CSS-pixel x/y.', props: { ref: REF, text: TEXT_TARGET, selector: SELECTOR, x: { type: 'number' }, y: { type: 'number' } } },
  { name: 'browser_fill', action: 'fill', description: 'Replace field text by ref or selector. For real-site passwords warn the user and recommend changing it.', props: { ref: REF, selector: SELECTOR, text: { type: 'string' }, submit: { type: 'boolean' } }, required: ['text'] },
  { name: 'browser_type', action: 'type', description: 'Type into focused control.', props: { text: { type: 'string' } }, required: ['text'] },
  { name: 'browser_press', action: 'press', description: 'Key or chord, e.g. Enter, Control+A.', props: { key: { type: 'string' } }, required: ['key'] },
  { name: 'browser_select', action: 'select', description: 'Select by label or value.', props: { ref: REF, selector: SELECTOR, value: { type: 'string' } }, required: ['value'] },
  { name: 'browser_check', action: 'check', description: 'Set checkbox, radio or switch. Default checked.', props: { ref: REF, text: TEXT_TARGET, selector: SELECTOR, checked: { type: 'boolean' } } },
  { name: 'browser_hover', action: 'hover', description: 'Hover target.', props: { ref: REF, text: TEXT_TARGET, selector: SELECTOR } },
  { name: 'browser_scroll', action: 'scroll', description: 'Scroll by screens or to target.', props: { direction: { type: 'string', enum: ['up', 'down', 'top', 'bottom'] }, amount: { type: 'number' }, ref: REF, text: TEXT_TARGET, selector: SELECTOR } },
  { name: 'browser_wait', action: 'wait', description: 'Wait for text, CSS or page load. Timeout in seconds.', props: { text: { type: 'string' }, selector: SELECTOR, timeout: { type: 'number' } } },
  { name: 'browser_screenshot', action: 'screenshot', description: 'Capture viewport or target. Use if_changed to skip repeats. Save only on request.', props: { ref: REF, text: TEXT_TARGET, selector: SELECTOR, save: { type: 'boolean' }, if_changed: { type: 'boolean' } }, image: true },
  { name: 'browser_text', action: 'text', description: 'Read text by CSS or page, default 8000 chars.', props: { selector: SELECTOR, max: { type: 'number' } } },
  { name: 'browser_console', action: 'console', description: 'Page console.', props: { errors_only: { type: 'boolean' } } },
  { name: 'browser_network', action: 'network', description: 'Requests and status.', props: { failed_only: { type: 'boolean' } } },
  { name: 'browser_eval', action: 'eval', description: 'Evaluate page JavaScript, returning JSON.', props: { script: { type: 'string' } }, required: ['script'] },
  { name: 'browser_navigate', action: null, description: 'Browser history.', props: { action: { type: 'string', enum: ['back', 'forward', 'reload'] } }, required: ['action'] },
  { name: 'browser_viewport', action: 'viewport', description: 'Set layout width.', props: { mode: { type: 'string', enum: ['phone', 'desktop', 'fit'] } }, required: ['mode'] },
  { name: 'browser_upload', action: 'upload', description: 'Choose guest file by path for a file input.', props: { ref: REF, selector: SELECTOR, text: TEXT_TARGET, path: { type: 'string' } }, required: ['path'] },
];

function resolveUrl(url) {
  if (!url) return url;
  // Relative file paths are relative to where the agent is working.
  if (url.startsWith('./') || url.startsWith('../') || (!url.includes('://') && !url.startsWith('/') && !url.startsWith('~') && /\.(html?|svg)$/i.test(url))) {
    return path.resolve(process.cwd(), url);
  }
  return url;
}

async function runTool(tool, args) {
  args = Object.assign({}, args || {});
  let action = tool.action;
  if (tool.name === 'browser_navigate') {
    if (!['back', 'forward', 'reload'].includes(args.action)) throw new Error('Invalid navigation.');
    action = args.action;
  }
  for (const key of tool.required || []) {
    if (args[key] == null) throw new Error('Missing ' + key);
  }
  for (const [key, spec] of Object.entries(tool.props)) {
    const value = args[key];
    if (value === undefined) continue;
    const valid = spec.type === 'integer' ? Number.isSafeInteger(value) : typeof value === spec.type;
    if (!valid || value < spec.minimum || value.length < spec.minLength || (spec.enum && !spec.enum.includes(value))) {
      throw new Error('Invalid ' + key);
    }
  }
  if (['fill', 'select'].includes(action) && args.ref == null && !args.selector) {
    throw new Error('Supply a ref or selector.');
  }
  if (action === 'open') args.url = resolveUrl(args.url);
  if (tool.image) args.image = true;
  return call(action, args);
}

// ---- MCP server --------------------------------------------------------------------------------

function mcp() {
  const send = (msg) => process.stdout.write(JSON.stringify(msg) + '\n');
  const rl = require('readline').createInterface({ input: process.stdin });
  rl.on('line', async (line) => {
    if (!line.trim()) return;
    let msg;
    try {
      msg = JSON.parse(line);
    } catch (e) {
      return;
    }
    if (!msg || typeof msg !== 'object') return;
    const { id, method, params } = msg;
    if (id === undefined) return; // notifications
    try {
      if (method === 'initialize') {
        send({ jsonrpc: '2.0', id, result: {
          protocolVersion: (params && params.protocolVersion) || '2025-06-18',
          capabilities: { tools: {} },
          serverInfo: { name: 'termfold-browser', version: VERSION },
          instructions: 'Actions are visible to the user. Prefer snapshot refs over text or CSS selectors. After actions use changed snapshots, targeted text or console errors before screenshots.',
        } });
      } else if (method === 'ping') {
        send({ jsonrpc: '2.0', id, result: {} });
      } else if (method === 'tools/list') {
        send({ jsonrpc: '2.0', id, result: { tools: TOOLS.map((t) => ({
          name: t.name,
          description: t.description,
          inputSchema: { type: 'object', properties: t.props, required: t.required || [] },
        })) } });
      } else if (method === 'tools/call') {
        const tool = TOOLS.find((t) => t.name === params.name);
        if (!tool) throw new Error('Unknown tool ' + params.name);
        const res = await runTool(tool, params.arguments);
        const content = [];
        if (res.error) content.push({ type: 'text', text: res.error });
        if (res.text) content.push({ type: 'text', text: res.text });
        if (res.image) content.push({ type: 'image', data: res.image, mimeType: res.mime || 'image/jpeg' });
        if (!content.length) content.push({ type: 'text', text: 'Done.' });
        send({ jsonrpc: '2.0', id, result: { content, isError: !!res.error } });
      } else {
        send({ jsonrpc: '2.0', id, error: { code: -32601, message: 'Method not found: ' + method } });
      }
    } catch (e) {
      if (method === 'tools/call') send({ jsonrpc: '2.0', id, result: { content: [{ type: 'text', text: e.message }], isError: true } });
      else send({ jsonrpc: '2.0', id, error: { code: -32603, message: e.message } });
    }
  });
}

// ---- Command line ------------------------------------------------------------------------------

const HELP = `termfold-browser: use TermFold's browser (the preview the user sees).

  open <url|port|file>          open a page (5173, localhost:3000, ./index.html, https://...)
  snapshot [--find <text>] [--scope <ref|css>] [--changed] [--all] [--links]
                                numbered buttons, links and fields on screen (short); the full list is
                                saved to /tmp/termfold-browser/snapshot.txt to grep. --changed shows only
                                what differs from the last snapshot
  outline                       just the page's headings
  click <ref|"text">            tap an element (number from snapshot, or its visible text)
  fill <ref> <text> [--submit]  replace a field's contents (and press Enter)
  type <text>                   type into the focused element
  press <key>                   Enter, Tab, Escape, ArrowDown, Control+A ...
  select <ref> <option>         choose in a dropdown
  check <ref> [--off]           tick (or untick) a checkbox or switch
  hover <ref>                   move the pointer over an element
  scroll <up|down|top|bottom|ref> [amount]
  wait <text> [seconds]         wait for text to appear (--selector <css> for a selector)
  screenshot [ref|"text"] [--if-changed] [--save]
                                screenshot (of one element if given) to a temporary file; prints its path
                                (open it to look). --if-changed skips it when nothing changed;
                                --save keeps a full-quality copy in the project's screenshots/ folder
  text [--selector <css>] [--max <chars>]
                                readable text of the page or one part (default 8000 characters)
  console [--errors]            console messages and errors
  network [--failed]            requests the page made, failures marked
  eval <javascript>             run JavaScript in the page, print the result
  back | forward | reload
  viewport <phone|desktop|fit>
  upload <ref> <file>           choose a file for a file field
  mcp                           run as an MCP server on stdio`;

function target(value) {
  if (value === undefined) return {};
  return /^\d+$/.test(value) ? { ref: parseInt(value, 10) } : { text: value };
}

async function cli(argv) {
  const [cmd, ...rest] = argv;
  const flag = (f) => { const i = rest.indexOf(f); if (i >= 0) { rest.splice(i, 1); return true; } return false; };
  const option = (f) => { const i = rest.indexOf(f); if (i >= 0) { const v = rest[i + 1]; rest.splice(i, 2); return v; } return undefined; };
  let action = cmd;
  let args = {};
  switch (cmd) {
    case undefined: case 'help': case '-h': case '--help':
      console.log(HELP); return 0;
    case 'mcp':
      mcp(); return null;
    case 'open': args = { url: resolveUrl(rest.join(' ')) }; break;
    case 'back': case 'forward': case 'reload': case 'status': case 'outline': break;
    case 'snapshot': {
      const find = option('--find'); const scope = option('--scope');
      args = { all: flag('--all'), links: flag('--links'), changed: flag('--changed') };
      if (find) args.find = find;
      if (scope) args.scope = scope;
      break;
    }
    case 'text': {
      const selector = option('--selector'); const max = option('--max');
      args = {};
      if (selector) args.selector = selector;
      if (max) args.max = parseInt(max, 10);
      break;
    }
    case 'click': case 'hover': args = target(rest.join(' ') || undefined); break;
    case 'fill': {
      const submit = flag('--submit');
      if (!rest[0] || rest.length < 2) throw new Error('Expected a field and text. Use "" to clear it.');
      const field = /^\d+$/.test(rest[0]) ? target(rest[0]) : { selector: rest[0] };
      args = { ...field, text: rest.slice(1).join(' '), submit };
      break;
    }
    case 'type': args = { text: rest.join(' ') }; break;
    case 'press': args = { key: rest.join('+') }; break;
    case 'select': args = Object.assign(target(rest[0]), { value: rest.slice(1).join(' ') }); break;
    case 'check': { const off = flag('--off'); args = Object.assign(target(rest.join(' ')), { checked: !off }); break; }
    case 'scroll': {
      const first = rest[0] || 'down';
      if (['up', 'down', 'top', 'bottom'].includes(first)) args = { direction: first, amount: rest[1] ? parseFloat(rest[1]) : undefined };
      else args = target(first);
      break;
    }
    case 'wait': { const sel = option('--selector'); args = sel ? { selector: sel } : {}; if (rest[0]) args.text = rest[0]; if (rest[1]) args.timeout = parseFloat(rest[1]); break; }
    case 'screenshot': { const save = flag('--save'); const ifChanged = flag('--if-changed'); args = Object.assign(target(rest.join(' ') || undefined), { save, if_changed: ifChanged }); break; }
    case 'console': args = { errors_only: flag('--errors') }; break;
    case 'network': args = { failed_only: flag('--failed') }; break;
    case 'eval': args = { script: rest.join(' ') }; break;
    case 'viewport': args = { mode: rest[0] }; break;
    case 'upload':
      if (!rest[0] || !rest[1]) throw new Error('Expected a file field and path.');
      args = { ...target(rest[0]), path: path.resolve(process.cwd(), rest[1]) };
      break;
    default:
      console.error('Unknown command: ' + cmd + '\n\n' + HELP); return 2;
  }
  const res = await call(action, args);
  if (res.text) console.log(res.text);
  if (res.error) { console.error(res.error); return 1; }
  return 0;
}

const result = cli(process.argv.slice(2));
Promise.resolve(result).then((code) => { if (code !== null && code !== undefined) process.exitCode = code; }).catch((e) => { console.error(e.message); process.exitCode = 1; });
