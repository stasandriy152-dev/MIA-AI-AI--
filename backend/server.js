'use strict';
/**
 * Mia AI backend — a small, dependency-free, OpenAI-compatible proxy.
 *
 * Why it exists: the Android app must never contain the provider API key.
 * The key lives here, in environment variables. The app authenticates with a
 * separate APP_ACCESS_TOKEN that you can rotate at any time.
 *
 * Privacy: message contents are never logged or stored by this server.
 *
 * Endpoints:
 *   GET  /health                 — liveness, no auth
 *   GET  /v1/models              — models the app may use (auth)
 *   POST /v1/chat/completions    — proxied chat completion, streaming supported (auth)
 *   POST /v1/audio/speech        — proxied cloud TTS, returns audio (auth, optional)
 *   POST /v1/live/session        — mints a short-lived token for live voice: Gemini Live or OpenAI Realtime (auth)
 */
const http = require('node:http');
const crypto = require('node:crypto');
const path = require('node:path');
const fs = require('node:fs');
const { Readable } = require('node:stream');

// ---------- configuration ----------
function loadDotEnv() {
  const file = path.join(__dirname, '.env');
  if (fs.existsSync(file) && typeof process.loadEnvFile === 'function') {
    process.loadEnvFile(file);
  }
}

function readConfig(env = process.env) {
  const list = (v) => (v || '').split(',').map((s) => s.trim()).filter(Boolean);
  // Free Google Gemini (AI Studio key) takes priority when GEMINI_API_KEY is set; OpenAI stays as the fallback.
  for (const k of ['GEMINI_API_KEY', 'OPENAI_API_KEY', 'TTS_API_KEY', 'APP_ACCESS_TOKEN']) if (typeof env[k] === 'string') env = { ...env, [k]: env[k].trim() };
  const gemini = !!env.GEMINI_API_KEY;
  const cfg = {
    port: parseInt(env.PORT || '8787', 10),
    provider: gemini ? 'gemini' : 'openai',
    apiKey: gemini ? env.GEMINI_API_KEY : (env.OPENAI_API_KEY || ''),
    baseUrl: gemini
      ? (env.GEMINI_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, '')
      : (env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, ''),
    defaultModel: gemini ? (env.GEMINI_MODEL || 'gemini-3.5-flash-lite') : (env.DEFAULT_MODEL || 'gpt-4o-mini'),
    allowedModels: list(env.ALLOWED_MODELS),
    appToken: env.APP_ACCESS_TOKEN || '',
    // Cloud TTS is OpenAI-only; with Gemini it stays off unless a separate TTS_API_KEY is given,
    // and the app falls back to the phone's own voice.
    ttsEnabled: (env.TTS_ENABLED || 'true').toLowerCase() === 'true' && (!gemini || !!env.TTS_API_KEY),
    ttsModel: env.TTS_MODEL || 'gpt-4o-mini-tts',
    ttsApiKey: env.TTS_API_KEY || env.OPENAI_API_KEY || '',
    ttsBaseUrl: (env.TTS_BASE_URL || env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, ''),
    rateLimitPerMin: parseInt(env.RATE_LIMIT_PER_MIN || '60', 10),
    maxTokensCap: parseInt(env.MAX_TOKENS_CAP || '2048', 10),
    maxBodyBytes: parseInt(env.MAX_BODY_KB || '512', 10) * 1024,
    // Live voice: Gemini Live (free tier) when GEMINI_API_KEY is set, OpenAI Realtime as the paid option.
    liveEnabled: (env.LIVE_ENABLED || env.REALTIME_ENABLED || 'true').toLowerCase() === 'true',
    geminiKey: env.GEMINI_API_KEY || '',
    geminiLiveBase: (env.GEMINI_LIVE_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, ''),
    geminiLiveModel: env.GEMINI_LIVE_MODEL || 'gemini-3.8-live',
    openaiKey: env.OPENAI_API_KEY || '',
    openaiBase: (env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, ''),
    realtimeModel: env.REALTIME_MODEL || 'gpt-realtime-2.1',
    realtimeModelFast: env.REALTIME_MODEL_FAST || 'gpt-realtime-2.1-mini',
    realtimeTranscribeModel: env.REALTIME_TRANSCRIBE_MODEL || 'gpt-4o-mini-transcribe',
  };
  const problems = [];
  if (!cfg.apiKey) problems.push('Set GEMINI_API_KEY (free) or OPENAI_API_KEY');
  if (!cfg.appToken || cfg.appToken.length < 24) problems.push('APP_ACCESS_TOKEN must be at least 24 characters');
  return { cfg, problems };
}

const TTS_VOICES = ['alloy', 'ash', 'ballad', 'coral', 'echo', 'fable', 'nova', 'onyx', 'sage', 'shimmer', 'verse', 'marin', 'cedar'];
// Voices of the OpenAI Realtime API (marin and cedar are the most natural ones).
const REALTIME_VOICES = ['marin', 'cedar', 'coral', 'shimmer', 'sage', 'ballad', 'alloy', 'ash', 'echo', 'verse'];
const REALTIME_MAX_INSTRUCTIONS = 24000;
const CHAT_FIELDS = ['model', 'messages', 'temperature', 'top_p', 'max_tokens', 'stream',
  'presence_penalty', 'frequency_penalty', 'response_format', 'stop', 'seed'];

// ---------- helpers ----------
function sendJson(res, status, obj, extraHeaders = {}) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...extraHeaders });
  res.end(body);
}
function apiError(res, status, message, type = 'invalid_request_error') {
  sendJson(res, status, { error: { message, type } });
}
function safeEqual(a, b) {
  const ha = crypto.createHash('sha256').update(String(a)).digest();
  const hb = crypto.createHash('sha256').update(String(b)).digest();
  return crypto.timingSafeEqual(ha, hb);
}
function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > limit) { reject(Object.assign(new Error('Request body too large'), { status: 413 })); req.destroy(); return; }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function createRateLimiter(perMinute) {
  const hits = new Map();
  setInterval(() => {
    const now = Date.now();
    for (const [k, v] of hits) if (now - v.start > 60_000) hits.delete(k);
  }, 60_000).unref();
  return (key) => {
    if (perMinute <= 0) return true;
    const now = Date.now();
    const e = hits.get(key);
    if (!e || now - e.start > 60_000) { hits.set(key, { start: now, count: 1 }); return true; }
    e.count += 1;
    return e.count <= perMinute;
  };
}

function validateMessages(messages) {
  if (!Array.isArray(messages) || messages.length === 0) return 'messages must be a non-empty array';
  if (messages.length > 200) return 'too many messages';
  for (const m of messages) {
    if (!m || typeof m !== 'object') return 'invalid message';
    if (!['system', 'user', 'assistant'].includes(m.role)) return `unsupported role: ${m.role}`;
    if (typeof m.content !== 'string') return 'message content must be a string';
  }
  return null;
}

// ---------- Gemini native API ----------
// New AI Studio keys ("AQ." prefix) work only with the native API and the x-goog-api-key header, not with the
// OpenAI-compatible endpoint, so chat requests are translated here and answers translated back to OpenAI shape.
function toGeminiRequest(p) {
  const system = p.messages.filter((m) => m.role === 'system').map((m) => m.content).filter(Boolean).join('\n\n');
  const contents = [];
  for (const m of p.messages) {
    if (m.role === 'system' || !m.content) continue;
    const role = m.role === 'assistant' ? 'model' : 'user';
    const last = contents[contents.length - 1];
    if (last && last.role === role) last.parts[0].text += '\n\n' + m.content;
    else contents.push({ role, parts: [{ text: m.content }] });
  }
  if (!contents.length) contents.push({ role: 'user', parts: [{ text: system || '...' }] });
  // Gemini counts its hidden "thinking" toward maxOutputTokens; extra headroom keeps short replies from coming back empty.
  const gc = { maxOutputTokens: p.max_tokens + 1024 };
  if (typeof p.temperature === 'number') gc.temperature = p.temperature;
  if (typeof p.top_p === 'number') gc.topP = p.top_p;
  if (typeof p.presence_penalty === 'number') gc.presencePenalty = p.presence_penalty;
  if (typeof p.frequency_penalty === 'number') gc.frequencyPenalty = p.frequency_penalty;
  if (Number.isInteger(p.seed)) gc.seed = p.seed;
  if (p.stop) gc.stopSequences = Array.isArray(p.stop) ? p.stop.slice(0, 5) : [String(p.stop)];
  if (p.response_format && p.response_format.type === 'json_object') gc.responseMimeType = 'application/json';
  const out = { contents, generationConfig: gc };
  if (system) out.systemInstruction = { parts: [{ text: system }] };
  return out;
}
function geminiText(chunk) {
  const parts = chunk?.candidates?.[0]?.content?.parts || [];
  return parts.filter((x) => typeof x.text === 'string' && !x.thought).map((x) => x.text).join('');
}
function geminiFinish(chunk) {
  const r = chunk?.candidates?.[0]?.finishReason;
  if (!r) return null;
  return r === 'MAX_TOKENS' ? 'length' : (r === 'SAFETY' || r === 'PROHIBITED_CONTENT' || r === 'BLOCKLIST') ? 'content_filter' : 'stop';
}

// ---------- server ----------
function createServer(cfg, { fetchImpl = globalThis.fetch, logger = console } = {}) {
  const allow = createRateLimiter(cfg.rateLimitPerMin);

  function authorize(req, res) {
    const h = req.headers['authorization'] || '';
    const token = h.startsWith('Bearer ') ? h.slice(7).trim() : '';
    if (!token || !safeEqual(token, cfg.appToken)) { apiError(res, 401, 'Invalid or missing access token', 'authentication_error'); return false; }
    const ip = req.socket.remoteAddress || 'unknown';
    if (!allow(ip)) { apiError(res, 429, 'Too many requests, slow down', 'rate_limit_error'); return false; }
    return true;
  }

  function resolveModel(requested) {
    let model = (typeof requested === 'string' && requested.trim()) ? requested.trim() : cfg.defaultModel;
    // The app may still ask for an OpenAI model name; Gemini only knows gemini-* models.
    if (cfg.provider === 'gemini' && !model.startsWith('gemini')) model = cfg.defaultModel;
    if (cfg.allowedModels.length && !cfg.allowedModels.includes(model)) return { error: `Model "${model}" is not allowed on this server` };
    return { model };
  }

  async function pipeUpstream(upstream, res, fallbackType) {
    const headers = { 'Content-Type': upstream.headers.get('content-type') || fallbackType, 'Cache-Control': 'no-cache' };
    res.writeHead(upstream.status, headers);
    if (!upstream.body) { res.end(); return; }
    const stream = Readable.fromWeb(upstream.body);
    res.on('close', () => stream.destroy());
    stream.on('error', () => res.destroy());
    stream.pipe(res);
  }

  // Provider errors are small JSON bodies (OpenAI: {error}, Gemini: [{error}]). Log the reason so it shows in
  // the host's logs, and answer the app in one OpenAI-style shape. A bad provider key becomes 401 so the app
  // says "wrong key" instead of a vague "request rejected".
  async function relayProviderError(upstream, res) {
    let e = {};
    try {
      const j = JSON.parse(await upstream.text());
      e = (Array.isArray(j) ? j[0] : j)?.error || {};
    } catch { /* not JSON */ }
    const reason = (Array.isArray(e.details) && e.details.map((d) => d && d.reason).find(Boolean)) || e.code || e.type || e.status || 'unknown';
    const message = String(e.message || `Provider returned HTTP ${upstream.status}`).slice(0, 300);
    logger.error(`[chat] provider error status=${upstream.status} reason=${reason} message=${message}`);
    const badKey = reason === 'API_KEY_INVALID' || /api key not valid|incorrect api key|invalid api key/i.test(message);
    if (badKey) return apiError(res, 401, `The ${cfg.provider} API key on the server is invalid: ${message}`, 'authentication_error');
    const status = upstream.status >= 400 && upstream.status < 600 ? upstream.status : 502;
    return sendJson(res, status, { error: { message, type: e.type || 'upstream_error', code: typeof reason === 'string' ? reason.toLowerCase() : reason } });
  }

  async function handleChat(req, res) {
    let body;
    try { body = JSON.parse(await readBody(req, cfg.maxBodyBytes)); } catch (e) {
      return apiError(res, e.status || 400, e.status ? e.message : 'Body must be valid JSON');
    }
    const err = validateMessages(body.messages);
    if (err) return apiError(res, 400, err);
    const { model, error } = resolveModel(body.model);
    if (error) return apiError(res, 400, error);

    const payload = {};
    for (const k of CHAT_FIELDS) if (body[k] !== undefined) payload[k] = body[k];
    payload.model = model;
    payload.max_tokens = Math.min(Number(payload.max_tokens) || cfg.maxTokensCap, cfg.maxTokensCap);

    if (cfg.provider === 'gemini') return chatViaGemini(payload, res);

    const started = Date.now();
    let upstream;
    try {
      upstream = await fetchImpl(`${cfg.baseUrl}/chat/completions`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${cfg.apiKey}` },
        body: JSON.stringify(payload),
      });
    } catch (e) {
      logger.error(`[chat] upstream unreachable: ${e.message}`);
      return apiError(res, 502, 'AI provider is unreachable', 'upstream_error');
    }
    logger.log(`[chat] model=${model} stream=${!!payload.stream} status=${upstream.status} ${Date.now() - started}ms`);
    if (!upstream.ok) return relayProviderError(upstream, res);
    await pipeUpstream(upstream, res, payload.stream ? 'text/event-stream' : 'application/json');
  }

  async function chatViaGemini(payload, res) {
    const started = Date.now();
    const action = payload.stream ? 'streamGenerateContent?alt=sse' : 'generateContent';
    let upstream;
    try {
      upstream = await fetchImpl(`${cfg.baseUrl}/models/${encodeURIComponent(payload.model)}:${action}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': cfg.apiKey },
        body: JSON.stringify(toGeminiRequest(payload)),
      });
    } catch (e) {
      logger.error(`[chat] upstream unreachable: ${e.message}`);
      return apiError(res, 502, 'AI provider is unreachable', 'upstream_error');
    }
    logger.log(`[chat] gemini model=${payload.model} stream=${!!payload.stream} status=${upstream.status} ${Date.now() - started}ms`);
    if (!upstream.ok) return relayProviderError(upstream, res);
    const id = 'chatcmpl-' + crypto.randomBytes(8).toString('hex');
    const created = Math.floor(Date.now() / 1000);

    if (!payload.stream) {
      let j = {};
      try { j = await upstream.json(); } catch { /* empty */ }
      return sendJson(res, 200, {
        id, object: 'chat.completion', created, model: payload.model,
        choices: [{ index: 0, message: { role: 'assistant', content: geminiText(j) }, finish_reason: geminiFinish(j) || 'stop' }],
      });
    }

    res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache' });
    const send = (delta, finish = null) => res.write(`data: ${JSON.stringify({
      id, object: 'chat.completion.chunk', created, model: payload.model,
      choices: [{ index: 0, delta, finish_reason: finish }],
    })}\n\n`);
    send({ role: 'assistant', content: '' });
    let buf = '';
    let finish = null;
    const handleLine = (line) => {
      if (!line.startsWith('data:')) return;
      let j;
      try { j = JSON.parse(line.slice(5).trim()); } catch { return; }
      const text = geminiText(j);
      if (text) send({ content: text });
      finish = geminiFinish(j) || finish;
    };
    try {
      const decoder = new TextDecoder();
      for await (const chunk of upstream.body) {
        buf += decoder.decode(chunk, { stream: true });
        let i;
        while ((i = buf.indexOf('\n')) >= 0) { handleLine(buf.slice(0, i).replace(/\r$/, '')); buf = buf.slice(i + 1); }
        if (res.destroyed) return;
      }
      if (buf.trim()) handleLine(buf.trim());
      send({}, finish || 'stop');
      res.end('data: [DONE]\n\n');
    } catch (e) {
      logger.error(`[chat] gemini stream broke: ${e.message}`);
      res.destroy();
    }
  }

  async function handleSpeech(req, res) {
    if (!cfg.ttsEnabled) return apiError(res, 404, 'Cloud TTS is disabled on this server');
    let body;
    try { body = JSON.parse(await readBody(req, 64 * 1024)); } catch (e) {
      return apiError(res, e.status || 400, e.status ? e.message : 'Body must be valid JSON');
    }
    const input = typeof body.input === 'string' ? body.input.trim() : '';
    if (!input) return apiError(res, 400, 'input is required');
    if (input.length > 4096) return apiError(res, 400, 'input is too long (max 4096 chars)');
    const voice = TTS_VOICES.includes(body.voice) ? body.voice : 'nova';
    const speed = Math.min(Math.max(Number(body.speed) || 1, 0.25), 4);
    const payload = { model: cfg.ttsModel, input, voice, speed, response_format: 'mp3' };
    if (typeof body.instructions === 'string' && body.instructions.length <= 1000) payload.instructions = body.instructions;
    let upstream;
    try {
      upstream = await fetchImpl(`${cfg.ttsBaseUrl}/audio/speech`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${cfg.ttsApiKey}` },
        body: JSON.stringify(payload),
      });
    } catch (e) {
      logger.error(`[tts] upstream unreachable: ${e.message}`);
      return apiError(res, 502, 'TTS provider is unreachable', 'upstream_error');
    }
    logger.log(`[tts] voice=${voice} chars=${input.length} status=${upstream.status}`);
    await pipeUpstream(upstream, res, 'audio/mpeg');
  }

  /**
   * Live voice. The app asks for a short-lived, single-use token and then talks to the voice model directly
   * over a WebSocket. The real API keys never leave this server.
   *  - Gemini Live (free tier): token from /v1beta/auth_tokens; the app sends its own session setup.
   *  - OpenAI Realtime (paid): client secret from /realtime/client_secrets with the session config baked in.
   */
  async function handleLiveSession(req, res) {
    if (!cfg.liveEnabled) return apiError(res, 404, 'Live voice is disabled on this server');
    let body;
    try { body = JSON.parse((await readBody(req, cfg.maxBodyBytes)) || '{}'); } catch (e) {
      return apiError(res, e.status || 400, e.status ? e.message : 'Body must be valid JSON');
    }
    const wanted = body.provider === 'openai' || body.provider === 'gemini' ? body.provider : null;
    const provider = wanted === 'openai' && cfg.openaiKey ? 'openai'
      : wanted === 'gemini' && cfg.geminiKey ? 'gemini'
      : cfg.geminiKey ? 'gemini' : cfg.openaiKey ? 'openai' : null;
    if (!provider) return apiError(res, 503, 'No API key for live voice on this server', 'server_error');
    if (provider === 'gemini') return geminiLiveToken(res);
    return openaiRealtimeSecret(res, body);
  }

  async function geminiLiveToken(res) {
    const now = Date.now();
    const payload = {
      uses: 1,
      expireTime: new Date(now + 30 * 60_000).toISOString(),
      newSessionExpireTime: new Date(now + 2 * 60_000).toISOString(),
    };
    let upstream;
    try {
      upstream = await fetchImpl(`${cfg.geminiLiveBase}/auth_tokens`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': cfg.geminiKey },
        body: JSON.stringify(payload),
      });
    } catch (e) {
      logger.error(`[live] gemini unreachable: ${e.message}`);
      return apiError(res, 502, 'AI provider is unreachable', 'upstream_error');
    }
    const data = await upstreamJson(upstream, res, 'gemini');
    if (!data) return;
    const token = data.name || (data.token && data.token.name);
    if (!token) return apiError(res, 502, 'Gemini did not return a token', 'upstream_error');
    const host = new URL(cfg.geminiLiveBase).host;
    sendJson(res, 200, {
      provider: 'gemini',
      token,
      model: cfg.geminiLiveModel,
      ws_url: `wss://${host}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained`,
      expires_at: payload.expireTime,
    }, { 'Cache-Control': 'no-store' });
  }

  async function openaiRealtimeSecret(res, body) {
    const voice = REALTIME_VOICES.includes(body.voice) ? body.voice : 'marin';
    const model = body.fast === true ? cfg.realtimeModelFast : cfg.realtimeModel;
    const language = typeof body.language === 'string' && /^[a-z]{2}$/.test(body.language) ? body.language : 'uk';
    let instructions = typeof body.instructions === 'string' ? body.instructions.trim() : '';
    if (instructions.length > REALTIME_MAX_INSTRUCTIONS) instructions = instructions.slice(0, REALTIME_MAX_INSTRUCTIONS);
    if (!instructions) instructions = 'You are Sofia, a warm, gentle and witty AI companion. Speak Ukrainian naturally unless asked otherwise.';
    const speed = Math.min(Math.max(Number(body.speed) || 1, 0.5), 1.5);
    const payload = {
      expires_after: { anchor: 'created_at', seconds: 120 },
      session: {
        type: 'realtime',
        model,
        instructions,
        audio: {
          input: {
            format: { type: 'audio/pcm', rate: 24000 },
            noise_reduction: { type: 'near_field' },
            transcription: { model: cfg.realtimeTranscribeModel, language },
            turn_detection: { type: 'semantic_vad', eagerness: 'auto', create_response: true, interrupt_response: true },
          },
          output: { format: { type: 'audio/pcm', rate: 24000 }, voice, speed },
        },
      },
    };
    let upstream;
    try {
      upstream = await fetchImpl(`${cfg.openaiBase}/realtime/client_secrets`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${cfg.openaiKey}`,
          'OpenAI-Safety-Identifier': crypto.createHash('sha256').update(cfg.appToken).digest('hex').slice(0, 32),
        },
        body: JSON.stringify(payload),
      });
    } catch (e) {
      logger.error(`[live] openai unreachable: ${e.message}`);
      return apiError(res, 502, 'AI provider is unreachable', 'upstream_error');
    }
    const data = await upstreamJson(upstream, res, 'openai');
    if (!data) return;
    const token = data.value || (data.client_secret && data.client_secret.value);
    if (!token) return apiError(res, 502, 'OpenAI did not return a client secret', 'upstream_error');
    const host = new URL(cfg.openaiBase).host;
    sendJson(res, 200, {
      provider: 'openai',
      token,
      model,
      voice,
      ws_url: `wss://${host}/v1/realtime?model=${encodeURIComponent(model)}`,
      expires_at: data.expires_at || null,
    }, { 'Cache-Control': 'no-store' });
  }

  /** Reads an upstream JSON answer; on error responds to the app and returns null. */
  async function upstreamJson(upstream, res, name) {
    const text = await upstream.text();
    logger.log(`[live] ${name} token status=${upstream.status}`);
    if (!upstream.ok) {
      let message = `${name} returned HTTP ${upstream.status}`;
      try { message = JSON.parse(text).error.message || message; } catch (_) { /* keep default */ }
      // A bad server-side key is a server problem, not the app's token: never answer 401 for it.
      const status = upstream.status === 401 || upstream.status === 403 ? 502 : upstream.status;
      apiError(res, status, message, 'upstream_error');
      return null;
    }
    try { return JSON.parse(text); } catch (_) {
      apiError(res, 502, `Unexpected response from ${name}`, 'upstream_error');
      return null;
    }
  }

  function handleModels(res) {
    const ids = cfg.allowedModels.length ? cfg.allowedModels : [cfg.defaultModel];
    sendJson(res, 200, {
      object: 'list',
      data: ids.map((id) => ({ id, object: 'model', owned_by: 'mia-backend' })),
      default_model: cfg.defaultModel,
      tts: { enabled: cfg.ttsEnabled, voices: cfg.ttsEnabled ? TTS_VOICES : [] },
      live: {
        enabled: cfg.liveEnabled && !!(cfg.geminiKey || cfg.openaiKey),
        providers: [cfg.geminiKey && 'gemini', cfg.openaiKey && 'openai'].filter(Boolean),
      },
    });
  }

  return http.createServer(async (req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Referrer-Policy', 'no-referrer');
    try {
      const url = new URL(req.url, 'http://localhost');
      const route = `${req.method} ${url.pathname.replace(/\/+$/, '') || '/'}`;
      switch (route) {
        case 'GET /health':
        case 'GET /':
          return sendJson(res, 200, { status: 'ok', service: 'mia-ai-backend' });
        case 'GET /v1/models':
          if (!authorize(req, res)) return;
          return handleModels(res);
        case 'POST /v1/chat/completions':
          if (!authorize(req, res)) return;
          return await handleChat(req, res);
        case 'POST /v1/audio/speech':
          if (!authorize(req, res)) return;
          return await handleSpeech(req, res);
        case 'POST /v1/live/session':
          if (!authorize(req, res)) return;
          return await handleLiveSession(req, res);
        default:
          return apiError(res, 404, 'Not found');
      }
    } catch (e) {
      logger.error(`[server] ${e.stack || e.message}`);
      if (!res.headersSent) apiError(res, 500, 'Internal server error', 'server_error');
      else res.destroy();
    }
  });
}

if (require.main === module) {
  loadDotEnv();
  const { cfg, problems } = readConfig();
  if (problems.length) {
    console.error('Configuration error:\n  - ' + problems.join('\n  - ') + '\nCopy .env.example to .env and fill it in.');
    process.exit(1);
  }
  createServer(cfg).listen(cfg.port, '0.0.0.0', () => {
    console.log(`Mia AI backend listening on :${cfg.port} → ${cfg.provider} ${cfg.baseUrl} (default model ${cfg.defaultModel})`);
  });
}

module.exports = { createServer, readConfig, validateMessages };
