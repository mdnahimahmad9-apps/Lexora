// Server-only Logmoth agent trace helper for Lexora.
// Uses only the Node.js standard library. Never import this from Android client code.
//
// Opt-in: set LOGMOTH_INSTANCE_URL (https://<label>.logmoth.sh) and
// LOGMOTH_INGEST_KEY at server runtime. When either is missing or invalid,
// every call is a no-op and nothing is sent.

import { randomUUID } from 'node:crypto';
import { request as httpsRequest } from 'node:https';
import { performance } from 'node:perf_hooks';

export const NAMESPACE = 'agent_traces';
export const BATCH_PATH = `/v1/ns/${NAMESPACE}/events:batch`;
export const QUERY_PATH = `/v1/ns/${NAMESPACE}/query`;

const SERVICE_NAME = 'lexora';
const MAX_ATTR_STRING = 120;
const MAX_CONTENT_STRING = 2000;
const MAX_RESPONSE_BYTES = 1_000_000;

export const DEFAULTS = Object.freeze({
  maxQueueEvents: 100,
  maxQueueBytes: 1024 * 1024,
  flushIntervalMs: 250,
  requestTimeoutMs: 10_000,
  maxAttempts: 3,
  maxRetryAfterMs: 15_000,
  closeTimeoutMs: 5_000,
});

// Validates a Logmoth dashboard instance origin:
// https, no credentials, no port, no path/query/fragment, one hostname label
// directly under logmoth.sh. Returns the normalized origin or null.
export function validateInstanceOrigin(value) {
  if (typeof value !== 'string') return null;
  const raw = value.trim();
  if (raw === '' || raw !== value) return null;
  let url;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:') return null;
  if (url.username !== '' || url.password !== '') return null;
  if (url.port !== '') return null;
  if (url.pathname !== '/') return null;
  if (url.search !== '' || url.hash !== '') return null;
  const host = url.hostname.toLowerCase();
  const match = /^([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)\.logmoth\.sh$/.exec(host);
  if (!match) return null;
  const normalized = `https://${host}`;
  if (raw.replace(/\/$/, '').toLowerCase() !== normalized) return null;
  return normalized;
}

// Reads server-side Logmoth configuration at runtime. Missing means no work.
export function readConfig(env) {
  if (!env || typeof env !== 'object') return null;
  const origin = validateInstanceOrigin(env.LOGMOTH_INSTANCE_URL);
  if (!origin) return null;
  const key = env.LOGMOTH_INGEST_KEY;
  if (typeof key !== 'string') return null;
  const ingestKey = key.trim();
  if (ingestKey === '' || /[\r\n]/.test(ingestKey)) return null;
  return { origin, ingestKey };
}

function clipString(value, max, maxBytes = 240) {
  let text = String(value ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ');
  if (text.length > max) text = text.slice(0, max);
  while (Buffer.byteLength(text, 'utf8') > maxBytes) {
    text = Array.from(text).slice(0, -1).join('');
  }
  return text;
}

function sanitizeName(value, fallback) {
  const text = clipString(value, MAX_ATTR_STRING).trim();
  return text === '' ? fallback : text;
}

function safeErrorKind(error) {
  const name = error && typeof error.name === 'string' ? error.name : '';
  return /^[A-Za-z][A-Za-z0-9]{0,39}$/.test(name) ? name : 'error';
}

function roundMs(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n < 0) return 0;
  return Math.round(n * 1000) / 1000;
}

// Builds one trace event. Raw content is excluded unless the caller explicitly
// opts in and supplies reviewed, sanitized prompt/response values separately.
export function buildTraceEvent(input = {}, options = {}) {
  const requestId = sanitizeName(input.requestId ?? randomUUID(), 'unknown');
  const operation = sanitizeName(input.operation, 'operation');
  const model = sanitizeName(input.model ?? 'none', 'none');
  const status = sanitizeName(input.status ?? 'ok', 'ok');
  const durationMs = roundMs(input.durationMs);
  const step = sanitizeName(input.summary ?? input.step ?? operation, operation);

  const trace = {
    step,
    outcome: sanitizeName(input.outcome ?? status, status),
  };
  if (input.errorKind) {
    trace.error_kind = sanitizeName(input.errorKind, 'error');
  }
  if (input.instructions && Array.isArray(input.instructions)) {
    trace.steps = input.instructions.slice(0, 20).map((item) => clipString(item, MAX_ATTR_STRING));
  }

  // Explicit, separate opt-in for full prompt and response.
  if (input.includeContent === true && input.reviewedContent && typeof input.reviewedContent === 'object') {
    const prompt = input.reviewedContent.prompt;
    const response = input.reviewedContent.response;
    if (typeof prompt === 'string' && typeof response === 'string') {
      trace.content = {
        prompt: prompt.slice(0, MAX_CONTENT_STRING),
        response: response.slice(0, MAX_CONTENT_STRING),
      };
    } else {
      trace.content_omitted = true;
    }
  }

  const event = {
    ts: (options.now instanceof Date ? options.now : new Date()).toISOString(),
    idempotency_key: typeof options.idempotencyKey === 'string' && options.idempotencyKey !== ''
      ? options.idempotencyKey
      : randomUUID(),
    attrs: {
      service: SERVICE_NAME,
      request_id: requestId,
      operation,
      model,
      status,
      duration_ms: durationMs,
    },
    payloads: {
      trace,
    },
  };
  return event;
}

function headerValue(headers, name) {
  if (!headers || typeof headers !== 'object') return undefined;
  const wanted = name.toLowerCase();
  for (const key of Object.keys(headers)) {
    if (key.toLowerCase() === wanted) return headers[key];
  }
  return undefined;
}

function parseRetryAfterMs(value) {
  if (value === undefined || value === null) return null;
  const text = Array.isArray(value) ? value[0] : String(value);
  const trimmed = text.trim();
  if (trimmed === '') return null;
  if (/^\d+(?:\.\d+)?$/.test(trimmed)) {
    return Math.max(0, Math.round(Number(trimmed) * 1000));
  }
  const when = Date.parse(trimmed);
  if (Number.isFinite(when)) return Math.max(0, when - Date.now());
  return null;
}

function parseReceipt(body, expectedCount) {
  let parsed;
  try {
    parsed = JSON.parse(body);
  } catch {
    return null;
  }
  if (!parsed || typeof parsed !== 'object') return null;
  if (parsed.accepted !== expectedCount) return null;
  if (!Array.isArray(parsed.events) || parsed.events.length !== expectedCount) return null;
  const events = [];
  for (const item of parsed.events) {
    if (!item || typeof item !== 'object') return null;
    if (typeof item.event_id !== 'string' || item.event_id === '') return null;
    events.push({ event_id: item.event_id, duplicate: item.duplicate === true });
  }
  return { events };
}

function sleep(ms) {
  if (!(ms > 0)) return Promise.resolve();
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function backoffMs(attempt) {
  return Math.min(1000, 100 * 2 ** Math.max(0, attempt - 1));
}

// Default HTTPS transport. Does not follow redirects, sets a timeout and
// resolves with {status, headers, body}. Never logs headers or keys.
export function httpsTransport({ url, method = 'POST', headers = {}, body = '', timeoutMs = DEFAULTS.requestTimeoutMs }) {
  return new Promise((resolve, reject) => {
    let target;
    try {
      target = new URL(url);
    } catch {
      reject(new Error('invalid_url'));
      return;
    }
    if (target.protocol !== 'https:') {
      reject(new Error('invalid_url'));
      return;
    }
    const payload = typeof body === 'string' ? body : '';
    const req = httpsRequest(
      {
        protocol: 'https:',
        hostname: target.hostname,
        port: 443,
        path: `${target.pathname}${target.search}`,
        method,
        headers: {
          ...headers,
          'Content-Length': Buffer.byteLength(payload),
        },
      },
      (res) => {
        const chunks = [];
        let size = 0;
        res.on('data', (chunk) => {
          size += chunk.length;
          if (size <= MAX_RESPONSE_BYTES) chunks.push(chunk);
        });
        res.on('end', () => {
          resolve({
            status: res.statusCode ?? 0,
            headers: res.headers ?? {},
            body: Buffer.concat(chunks).toString('utf8'),
          });
        });
        res.on('error', () => reject(new Error('response_error')));
      },
    );
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', (error) => {
      reject(new Error(error && error.message === 'timeout' ? 'timeout' : 'transport_error'));
    });
    if (payload !== '') req.write(payload);
    req.end();
  });
}

// Bounded asynchronous batch queue. enqueue/traceStep never await logging and
// never throw into the request path. All failures are isolated.
export class LogmothTraceClient {
  constructor(options = {}) {
    const env = options.env === undefined ? process.env : options.env;
    this._config = readConfig(env);
    this._transport = typeof options.transport === 'function' ? options.transport : httpsTransport;
    this._maxQueueEvents = options.maxQueueEvents ?? DEFAULTS.maxQueueEvents;
    this._maxQueueBytes = options.maxQueueBytes ?? DEFAULTS.maxQueueBytes;
    this._flushIntervalMs = options.flushIntervalMs ?? DEFAULTS.flushIntervalMs;
    this._requestTimeoutMs = options.requestTimeoutMs ?? DEFAULTS.requestTimeoutMs;
    this._maxAttempts = options.maxAttempts ?? DEFAULTS.maxAttempts;
    this._maxRetryAfterMs = options.maxRetryAfterMs ?? DEFAULTS.maxRetryAfterMs;
    this._closeTimeoutMs = options.closeTimeoutMs ?? DEFAULTS.closeTimeoutMs;

    this._queue = [];
    this._queuedBytes = 0;
    this._timer = null;
    this._flushPromise = null;
    this._closed = false;

    this.stats = {
      enqueued: 0,
      attempts: 0,
      delivered: 0,
      duplicates: 0,
      retries: 0,
      rateLimited: 0,
      rejected: 0,
      failed: 0,
      dropped: {
        noConfig: 0,
        invalid: 0,
        queueFull: 0,
        closed: 0,
        pending: 0,
      },
      lastStatus: null,
    };
  }

  get enabled() {
    return this._config !== null;
  }

  _drop(reason) {
    if (Object.prototype.hasOwnProperty.call(this.stats.dropped, reason)) {
      this.stats.dropped[reason] += 1;
    }
  }

  // Synchronous, never throws. Returns safe metadata or null when disabled.
  traceStep(input = {}) {
    try {
      if (!this._config) {
        this._drop('noConfig');
        return null;
      }
      if (this._closed) {
        this._drop('closed');
        return null;
      }
      const event = buildTraceEvent(input);
      const line = JSON.stringify(event);
      const bytes = Buffer.byteLength(line, 'utf8');
      if (this._queue.length > 0 && this._queuedBytes + bytes > this._maxQueueBytes) {
        this._drop('queueFull');
        return null;
      }
      if (this._queue.length >= this._maxQueueEvents) {
        this._drop('queueFull');
        return null;
      }
      if (bytes > this._maxQueueBytes) {
        this._drop('queueFull');
        return null;
      }
      const requestId = event.attrs.request_id;
      const idempotencyKey = event.idempotency_key;
      const ts = event.ts;
      this._queue.push({ line, bytes, idempotencyKey, requestId });
      this._queuedBytes += bytes;
      this.stats.enqueued += 1;
      this._scheduleFlush();
      if (this._queue.length >= this._maxQueueEvents) {
        // Do not await logging in the request path.
        void this.flush().catch(() => {});
      }
      return { requestId, idempotencyKey, ts };
    } catch {
      this._drop('invalid');
      return null;
    }
  }

  _scheduleFlush() {
    if (this._timer || this._closed || !this._config || this._queue.length === 0) return;
    this._timer = setTimeout(() => {
      this._timer = null;
      void this.flush().catch(() => {});
    }, this._flushIntervalMs);
    if (typeof this._timer.unref === 'function') this._timer.unref();
  }

  _clearTimer() {
    if (this._timer) {
      clearTimeout(this._timer);
      this._timer = null;
    }
  }

  _takeBatch() {
    const items = [];
    let bytes = 0;
    while (this._queue.length > 0) {
      const next = this._queue[0];
      const add = next.bytes + (items.length > 0 ? 1 : 0);
      if (items.length > 0 && (items.length >= this._maxQueueEvents || bytes + add > this._maxQueueBytes)) break;
      this._queue.shift();
      this._queuedBytes -= next.bytes;
      items.push(next);
      bytes += add;
    }
    const body = `${items.map((item) => item.line).join('\n')}\n`;
    return {
      items,
      keys: items.map((item) => item.idempotencyKey),
      body,
      count: items.length,
    };
  }

  async _sendBatch(batch) {
    // body bytes and idempotency keys stay identical across retries
    for (let attempt = 1; attempt <= this._maxAttempts; attempt += 1) {
      this.stats.attempts += 1;
      let response = null;
      try {
        response = await this._transport({
          url: `${this._config.origin}${BATCH_PATH}`,
          method: 'POST',
          headers: {
            Authorization: `Bearer ${this._config.ingestKey}`,
            'Content-Type': 'application/x-ndjson',
            Accept: 'application/json',
          },
          body: batch.body,
          timeoutMs: this._requestTimeoutMs,
        });
      } catch {
        response = null;
      }

      if (response && response.status === 200) {
        const receipt = parseReceipt(response.body, batch.count);
        if (receipt) {
          const events = receipt.events.map((item, index) => ({
            idempotency_key: batch.keys[index],
            event_id: item.event_id,
            duplicate: item.duplicate,
          }));
          this.stats.delivered += events.length;
          this.stats.duplicates += events.filter((item) => item.duplicate).length;
          this.stats.lastStatus = 200;
          return { outcome: 'accepted', events };
        }
        // Malformed 200 counts as retryable, with identical bytes.
        this.stats.lastStatus = 200;
      } else if (response && response.status === 429) {
        this.stats.rateLimited += 1;
        this.stats.lastStatus = 429;
        if (attempt >= this._maxAttempts) break;
        const retryAfter = parseRetryAfterMs(headerValue(response.headers, 'retry-after'));
        if (retryAfter !== null && retryAfter > this._maxRetryAfterMs) {
          break; // respect a long Retry-After instead of retrying too early
        }
        this.stats.retries += 1;
        await sleep(retryAfter !== null ? retryAfter : backoffMs(attempt));
        continue;
      } else if (response && [408, 500, 502, 503, 504].includes(response.status)) {
        this.stats.lastStatus = response.status;
        if (attempt >= this._maxAttempts) break;
        this.stats.retries += 1;
        await sleep(backoffMs(attempt));
        continue;
      } else if (response) {
        // 400, 401, 403, 404, 409, 413, 415, 422 and redirects: never retry.
        this.stats.rejected += 1;
        this.stats.lastStatus = response.status;
        return { outcome: 'rejected', status: response.status, events: [] };
      }

      if (attempt >= this._maxAttempts) break;
      this.stats.retries += 1;
      await sleep(backoffMs(attempt));
    }
    this.stats.failed += 1;
    return { outcome: 'failed', status: this.stats.lastStatus, events: [] };
  }

  async _drain() {
    const summary = { batches: 0, delivered: 0, duplicates: 0, events: [], failedBatches: 0, rejectedBatches: 0 };
    if (!this._config) return summary;
    while (this._queue.length > 0) {
      const batch = this._takeBatch();
      summary.batches += 1;
      let result;
      try {
        result = await this._sendBatch(batch);
      } catch {
        result = { outcome: 'failed', events: [] };
        this.stats.failed += 1;
      }
      if (result.outcome === 'accepted') {
        summary.events.push(...result.events);
        summary.delivered += result.events.length;
        summary.duplicates += result.events.filter((item) => item.duplicate).length;
      } else if (result.outcome === 'rejected') {
        summary.rejectedBatches += 1;
      } else {
        summary.failedBatches += 1;
      }
    }
    return summary;
  }

  // Flush queued events. Never throws.
  async flush() {
    if (!this._config) {
      return { batches: 0, delivered: 0, duplicates: 0, events: [], failedBatches: 0, rejectedBatches: 0 };
    }
    if (this._flushPromise) {
      try {
        await this._flushPromise;
      } catch {
        // ignore
      }
    }
    if (this._queue.length === 0) {
      return { batches: 0, delivered: 0, duplicates: 0, events: [], failedBatches: 0, rejectedBatches: 0 };
    }
    this._clearTimer();
    this._flushPromise = this._drain();
    try {
      return await this._flushPromise;
    } catch {
      return { batches: 0, delivered: 0, duplicates: 0, events: [], failedBatches: 1, rejectedBatches: 0 };
    } finally {
      this._flushPromise = null;
      if (!this._closed) this._scheduleFlush();
    }
  }

  // Flushes remaining events with a bounded wait, then stops the timer.
  async close(options = {}) {
    const timeoutMs = options.timeoutMs ?? this._closeTimeoutMs;
    this._closed = true;
    this._clearTimer();
    let timer = null;
    const timeout = new Promise((resolve) => {
      timer = setTimeout(() => resolve({ timedOut: true }), timeoutMs);
      if (typeof timer.unref === 'function') timer.unref();
    });
    const result = await Promise.race([this.flush(), timeout]);
    if (timer) clearTimeout(timer);
    if (result && result.timedOut) {
      const pending = this._queue.length;
      this.stats.dropped.pending += pending;
      this._queue = [];
      this._queuedBytes = 0;
      return { batches: 0, delivered: 0, duplicates: 0, events: [], failedBatches: 0, rejectedBatches: 0, timedOut: true, pending };
    }
    return result;
  }
}

// Wraps one server-side model or tool call. Preserves the result and error.
// Logging is enqueued synchronously and never awaited on the request path.
export async function traceServerCall(client, options = {}) {
  const {
    operation,
    model = 'none',
    requestId = randomUUID(),
    step,
    run,
    includeContent = false,
    reviewedContent = null,
    outcome = 'ok',
    instructions,
  } = options;
  if (typeof run !== 'function') {
    throw new TypeError('traceServerCall requires a run function');
  }
  const startedAt = performance.now();
  try {
    const result = await run();
    const durationMs = performance.now() - startedAt;
    if (client) {
      client.traceStep({
        requestId,
        operation,
        model,
        status: 'ok',
        durationMs,
        summary: step ?? operation,
        outcome,
        instructions,
        includeContent,
        reviewedContent,
      });
    }
    return result;
  } catch (error) {
    const durationMs = performance.now() - startedAt;
    if (client) {
      client.traceStep({
        requestId,
        operation,
        model,
        status: 'error',
        durationMs,
        summary: step ?? operation,
        outcome: 'error',
        errorKind: safeErrorKind(error),
        instructions,
      });
    }
    throw error;
  }
}

// Isolated synthetic server call for smoke checks. Never touches app traffic.
export async function runSyntheticServerCall(client, options = {}) {
  const { requestId = randomUUID(), includeContent = false, reviewedContent = null } = options;
  return traceServerCall(client, {
    requestId,
    operation: 'synthetic_demo',
    model: 'synthetic',
    step: 'synthetic_model_call',
    run: async () => ({ ok: true }),
    includeContent,
    reviewedContent,
  });
}
