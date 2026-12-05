'use strict';
const test = require('node:test');
const assert = require('node:assert');
const http = require('node:http');
const { createServer, readConfig } = require('../server');

const TOKEN = 'test-token-0123456789-abcdefghij';
const silent = { log() {}, error() {} };

// A fake OpenAI-compatible upstream.
function startUpstream() {
  const seen = [];
  const srv = http.createServer((req, res) => {
    let body = '';
    req.on('data', (c) => (body += c));
    req.on('end', () => {
      const json = body ? JSON.parse(body) : {};
      seen.push({ url: req.url, auth: req.headers.authorization, json });
      if (req.url === '/v1/chat/completions' && json.stream) {
        res.writeHead(200, { 'Content-Type': 'text/event-stream' });
        res.write('data: {"choices":[{"delta":{"content":"При"}}]}\n\n');
        res.write('data: {"choices":[{"delta":{"content":"віт"}}]}\n\n');
        res.end('data: [DONE]\n\n');
      } else if (req.url === '/v1/chat/completions') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ choices: [{ message: { role: 'assistant', content: 'Привіт!' } }] }));
      } else if (req.url === '/v1/auth_tokens') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ name: 'auth_tokens/gem123' }));
      } else if (req.url === '/v1/realtime/client_secrets') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ value: 'ek_test123', expires_at: 1900000000, session: { type: 'realtime' } }));
      } else if (req.url === '/v1/audio/speech') {
        res.writeHead(200, { 'Content-Type': 'audio/mpeg' });
        res.end(Buffer.from([0x49, 0x44, 0x33]));
      } else { res.writeHead(404); res.end(); }
    });
  });
  return new Promise((r) => srv.listen(0, () => r({ srv, seen, url: `http://127.0.0.1:${srv.address().port}/v1` })));
}

async function startApp(upstreamUrl, extra = {}) {
  const { cfg } = readConfig({ OPENAI_API_KEY: 'sk-upstream', APP_ACCESS_TOKEN: TOKEN, OPENAI_BASE_URL: upstreamUrl, ...extra });
  const srv = createServer(cfg, { logger: silent });
  await new Promise((r) => srv.listen(0, r));
  return { srv, base: `http://127.0.0.1:${srv.address().port}` };
}

const auth = { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' };
const msgs = [{ role: 'user', content: 'Привіт' }];

test('config validation reports missing secrets', () => {
  assert.strictEqual(readConfig({}).problems.length, 2);
  assert.strictEqual(readConfig({ OPENAI_API_KEY: 'x', APP_ACCESS_TOKEN: TOKEN }).problems.length, 0);
});

test('gemini key switches provider, model and tts', () => {
  const { cfg, problems } = readConfig({ GEMINI_API_KEY: 'g-key', OPENAI_API_KEY: 'sk-x', DEFAULT_MODEL: 'gpt-4o-mini', APP_ACCESS_TOKEN: TOKEN });
  assert.strictEqual(problems.length, 0);
  assert.strictEqual(cfg.provider, 'gemini');
  assert.strictEqual(cfg.apiKey, 'g-key');
  assert.strictEqual(cfg.baseUrl, 'https://generativelanguage.googleapis.com/v1beta/openai');
  assert.strictEqual(cfg.defaultModel, 'gemini-3.5-flash-lite');
  assert.strictEqual(cfg.ttsEnabled, false);
});

test('gemini mode replaces openai model names', async (t) => {
  let seen;
  const upstream = http.createServer((req, res) => {
    let b = ''; req.on('data', (c) => (b += c)); req.on('end', () => {
      seen = { url: req.url, auth: req.headers.authorization, body: JSON.parse(b) };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ choices: [{ message: { role: 'assistant', content: 'Привіт' } }] }));
    });
  });
  await new Promise((r) => upstream.listen(0, '127.0.0.1', r));
  const { cfg } = readConfig({ GEMINI_API_KEY: 'g-key', GEMINI_BASE_URL: `http://127.0.0.1:${upstream.address().port}/openai`, APP_ACCESS_TOKEN: TOKEN });
  const app = createServer(cfg, { logger: { log() {}, error() {} } });
  await new Promise((r) => app.listen(0, '127.0.0.1', r));
  t.after(() => { app.close(); upstream.close(); });
  const r = await fetch(`http://127.0.0.1:${app.address().port}/v1/chat/completions`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
    body: JSON.stringify({ model: 'gemini-2.5-flash', messages: [{ role: 'user', content: 'привіт' }] }),
  });
  assert.strictEqual(r.status, 200);
  assert.strictEqual(seen.url, '/openai/chat/completions');
  assert.strictEqual(seen.auth, 'Bearer g-key');
  assert.strictEqual(seen.body.model, 'gemini-3.5-flash-lite');
});

test('invalid gemini key is reported as 401 and keys are trimmed', async (t) => {
  let auth;
  const upstream = http.createServer((req, res) => {
    auth = req.headers.authorization;
    req.resume(); req.on('end', () => {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify([{ error: { code: 400, message: 'API key not valid. Please pass a valid API key.', status: 'INVALID_ARGUMENT', details: [{ reason: 'API_KEY_INVALID' }] } }]));
    });
  });
  await new Promise((r) => upstream.listen(0, '127.0.0.1', r));
  const logs = [];
  const { cfg } = readConfig({ GEMINI_API_KEY: '  g-key\n', GEMINI_BASE_URL: `http://127.0.0.1:${upstream.address().port}/openai`, APP_ACCESS_TOKEN: TOKEN });
  const app = createServer(cfg, { logger: { log() {}, error(m) { logs.push(m); } } });
  await new Promise((r) => app.listen(0, '127.0.0.1', r));
  t.after(() => { app.close(); upstream.close(); });
  const r = await fetch(`http://127.0.0.1:${app.address().port}/v1/chat/completions`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
    body: JSON.stringify({ stream: true, messages: [{ role: 'user', content: 'привіт' }] }),
  });
  assert.strictEqual(auth, 'Bearer g-key');
  assert.strictEqual(r.status, 401);
  assert.match((await r.json()).error.message, /gemini API key/);
  assert.ok(logs.some((l) => l.includes('reason=API_KEY_INVALID')));
});

test('backend end-to-end', async (t) => {
  const up = await startUpstream();
  const app = await startApp(up.url, { ALLOWED_MODELS: 'gpt-4o-mini,gpt-4o' });
  t.after(() => { up.srv.close(); app.srv.close(); });

  await t.test('health is public', async () => {
    const r = await fetch(`${app.base}/health`);
    assert.strictEqual(r.status, 200);
  });
  await t.test('rejects missing / wrong token', async () => {
    let r = await fetch(`${app.base}/v1/models`);
    assert.strictEqual(r.status, 401);
    r = await fetch(`${app.base}/v1/models`, { headers: { Authorization: 'Bearer nope' } });
    assert.strictEqual(r.status, 401);
  });
  await t.test('lists allowed models', async () => {
    const r = await fetch(`${app.base}/v1/models`, { headers: auth });
    const j = await r.json();
    assert.deepStrictEqual(j.data.map((m) => m.id), ['gpt-4o-mini', 'gpt-4o']);
  });
  await t.test('non-stream chat injects server key, caps tokens, strips unknown fields', async () => {
    const r = await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth,
      body: JSON.stringify({ model: 'gpt-4o', messages: msgs, max_tokens: 999999, evil: 1 }) });
    assert.strictEqual(r.status, 200);
    assert.strictEqual((await r.json()).choices[0].message.content, 'Привіт!');
    const last = up.seen.at(-1);
    assert.strictEqual(last.auth, 'Bearer sk-upstream');
    assert.strictEqual(last.json.max_tokens, 2048);
    assert.strictEqual(last.json.evil, undefined);
  });
  await t.test('default model used when none given', async () => {
    await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth, body: JSON.stringify({ messages: msgs }) });
    assert.strictEqual(up.seen.at(-1).json.model, 'gpt-4o-mini');
  });
  await t.test('streaming is passed through', async () => {
    const r = await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth,
      body: JSON.stringify({ messages: msgs, stream: true }) });
    assert.match(r.headers.get('content-type'), /event-stream/);
    const text = await r.text();
    assert.match(text, /При/);
    assert.match(text, /\[DONE\]/);
  });
  await t.test('rejects disallowed model and bad messages', async () => {
    let r = await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth, body: JSON.stringify({ model: 'gpt-x', messages: msgs }) });
    assert.strictEqual(r.status, 400);
    r = await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth, body: JSON.stringify({ messages: [] }) });
    assert.strictEqual(r.status, 400);
    r = await fetch(`${app.base}/v1/chat/completions`, { method: 'POST', headers: auth, body: 'not json' });
    assert.strictEqual(r.status, 400);
  });
  await t.test('tts proxies audio and sanitises voice', async () => {
    const r = await fetch(`${app.base}/v1/audio/speech`, { method: 'POST', headers: auth, body: JSON.stringify({ input: 'Привіт', voice: 'bad' }) });
    assert.strictEqual(r.status, 200);
    assert.strictEqual(r.headers.get('content-type'), 'audio/mpeg');
    assert.strictEqual(up.seen.at(-1).json.voice, 'nova');
  });
  await t.test('live session (OpenAI) mints an ephemeral secret with the server key', async () => {
    const r = await fetch(`${app.base}/v1/live/session`, { method: 'POST', headers: auth,
      body: JSON.stringify({ provider: 'openai', voice: 'cedar', language: 'uk', instructions: 'Ти Софія', fast: true }) });
    assert.strictEqual(r.status, 200);
    const j = await r.json();
    assert.strictEqual(j.provider, 'openai');
    assert.strictEqual(j.token, 'ek_test123');
    assert.strictEqual(j.model, 'gpt-realtime-2.1-mini');
    assert.ok(j.ws_url.startsWith('wss://'));
    const last = up.seen.at(-1);
    assert.strictEqual(last.auth, 'Bearer sk-upstream');
    assert.strictEqual(last.json.session.audio.output.voice, 'cedar');
    assert.strictEqual(last.json.session.instructions, 'Ти Софія');
  });
  await t.test('live session sanitises voice and needs a token', async () => {
    let r = await fetch(`${app.base}/v1/live/session`, { method: 'POST', headers: auth, body: JSON.stringify({ voice: 'evil' }) });
    assert.strictEqual(r.status, 200);
    assert.strictEqual(up.seen.at(-1).json.session.audio.output.voice, 'marin');
    r = await fetch(`${app.base}/v1/live/session`, { method: 'POST', body: '{}' });
    assert.strictEqual(r.status, 401);
  });
});

test('rate limiting', async (t) => {
  const up = await startUpstream();
  const app = await startApp(up.url, { RATE_LIMIT_PER_MIN: '2' });
  t.after(() => { up.srv.close(); app.srv.close(); });
  const codes = [];
  for (let i = 0; i < 3; i++) codes.push((await fetch(`${app.base}/v1/models`, { headers: auth })).status);
  assert.deepStrictEqual(codes, [200, 200, 429]);
});

test('live session with Gemini key mints a free Gemini Live token', async (t) => {
  const up = await startUpstream();
  const app = await startApp(up.url, { GEMINI_API_KEY: 'gm-key', GEMINI_LIVE_BASE_URL: up.url, GEMINI_BASE_URL: up.url });
  t.after(() => { up.srv.close(); app.srv.close(); });
  const r = await fetch(`${app.base}/v1/live/session`, { method: 'POST', headers: auth, body: JSON.stringify({ voice: 'Sulafat' }) });
  assert.strictEqual(r.status, 200);
  const j = await r.json();
  assert.strictEqual(j.provider, 'gemini');
  assert.strictEqual(j.token, 'auth_tokens/gem123');
  assert.strictEqual(j.model, 'gemini-3.8-live');
  assert.ok(j.ws_url.includes('BidiGenerateContentConstrained'));
  assert.strictEqual(up.seen.at(-1).json.uses, 1);
});
