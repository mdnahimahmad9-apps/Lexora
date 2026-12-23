#!/usr/bin/env node
// Offline check and opt-in live check for the Logmoth trace helper.
// Default mode: fake transport and synthetic data only. No live settings, no network.
// Live mode (developer only): node tests/logmoth_trace_check.mjs --live

import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import {
  BATCH_PATH,
  LogmothTraceClient,
  QUERY_PATH,
  httpsTransport,
  runSyntheticServerCall,
  traceServerCall,
  validateInstanceOrigin,
} from '../server/logmoth_trace.mjs';

const FAKE_ORIGIN = 'https://lexora-sample.logmoth.sh';
const FAKE_INGEST_KEY = 'offline-fake-ingest-key-not-a-secret';
const FAKE_READ_KEY = 'offline-fake-read-key-not-a-secret';
const FAKE_ENV = {
  LOGMOTH_INSTANCE_URL: FAKE_ORIGIN,
  LOGMOTH_INGEST_KEY: FAKE_INGEST_KEY,
};

const SENSITIVE = {
  secret: 'sk-live-DO-NOT-FORWARD-123456',
  email: 'person@example.com',
  header: 'Bearer header-secret-value',
  rawError: 'raw failure password=hunter2 cookie=abc',
};

function fakeTransport(responder) {
  const calls = [];
  const fn = async (request) => {
    const copy = {
      url: request.url,
      method: request.method,
      headers: { ...request.headers },
      body: request.body,
      timeoutMs: request.timeoutMs,
      bytes: Buffer.from(String(request.body ?? ''), 'utf8'),
    };
    calls.push(copy);
    return responder(copy, calls.length);
  };
  fn.calls = calls;
  return fn;
}

function batchAccepted(count, prefix) {
  return {
    status: 200,
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({
      accepted: count,
      events: Array.from({ length: count }, (_, i) => ({
        event_id: `${prefix}-${i + 1}`,
        committed_at: '2026-12-18T00:00:00Z',
        duplicate: false,
      })),
    }),
  };
}

// Read-side query used only by this check and --live. Never imported by app code.
async function queryTraceByRequestId({ instanceUrl, readKey, requestId, transport = httpsTransport }) {
  const origin = validateInstanceOrigin(instanceUrl);
  if (!origin) throw new Error('invalid_instance_origin');
  if (typeof readKey !== 'string' || readKey.trim() === '') throw new Error('missing_read_key');
  const response = await transport({
    url: `${origin}${QUERY_PATH}`,
    method: 'POST',
    headers: {
      Authorization: `Bearer ${readKey.trim()}`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({
      where: [{ attr: 'request_id', eq: requestId }],
      include: { attrs: '*', payloads: ['trace'] },
      page_size: 5,
    }),
    timeoutMs: 10_000,
  });
  if (!response || response.status !== 200) {
    throw new Error(`query_failed_${response ? response.status : 'transport'}`);
  }
  let parsed;
  try {
    parsed = JSON.parse(response.body);
  } catch {
    throw new Error('query_bad_json');
  }
  return Array.isArray(parsed.events) ? parsed.events : [];
}

function eventMatches(events, { requestId, eventId, expectedSample }) {
  if (!Array.isArray(events)) return false;
  return events.some((event) => {
    if (!event || typeof event !== 'object') return false;
    if (typeof event.event_id !== 'string' || event.event_id !== eventId) return false;
    if (!event.attrs || event.attrs.request_id !== requestId) return false;
    const trace = event.payloads && event.payloads.trace;
    if (!trace || typeof trace !== 'object') return false;
    if (trace.step !== 'synthetic_model_call') return false;
    if (expectedSample) {
      const content = trace.content;
      if (!content || content.prompt !== expectedSample.prompt || content.response !== expectedSample.response) {
        return false;
      }
    }
    return true;
  });
}

function assertRfc3339(value) {
  assert.equal(typeof value, 'string');
  assert.match(value, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/);
  assert.ok(Number.isFinite(Date.parse(value)), 'timestamp must parse');
}

async function runOfflineChecks() {
  // 1. Origin validation
  assert.equal(validateInstanceOrigin('https://lexora-sample.logmoth.sh'), FAKE_ORIGIN);
  assert.equal(validateInstanceOrigin('https://lexora-sample.logmoth.sh/'), FAKE_ORIGIN);
  for (const bad of [
    'http://lexora-sample.logmoth.sh',
    'https://lexora-sample.logmoth.sh:443',
    'https://user:pass@lexora-sample.logmoth.sh',
    'https://lexora-sample.logmoth.sh/path',
    'https://lexora-sample.logmoth.sh/?q=1',
    'https://lexora-sample.logmoth.sh/#frag',
    'https://a.b.logmoth.sh',
    'https://logmoth.sh',
    'https://lexora-sample.example.com',
    'not-a-url',
  ]) {
    assert.equal(validateInstanceOrigin(bad), null, `must reject ${bad}`);
  }

  // 2. No config means no send at all
  const disabledTransport = fakeTransport(() => {
    throw new Error('transport must not be called without config');
  });
  const disabled = new LogmothTraceClient({
    env: {},
    transport: disabledTransport,
    flushIntervalMs: 5,
  });
  assert.equal(disabled.enabled, false);
  const disabledMeta = disabled.traceStep({ requestId: 'offline-off', operation: 'synthetic_demo', status: 'ok', durationMs: 1 });
  assert.equal(disabledMeta, null);
  await disabled.flush();
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.equal(disabledTransport.calls.length, 0);
  assert.equal(disabled.stats.dropped.noConfig, 1);

  const badOriginClient = new LogmothTraceClient({
    env: { LOGMOTH_INSTANCE_URL: 'http://bad.example.com', LOGMOTH_INGEST_KEY: FAKE_INGEST_KEY },
    transport: disabledTransport,
  });
  assert.equal(badOriginClient.enabled, false);
  badOriginClient.traceStep({ requestId: 'offline-bad', operation: 'synthetic_demo', status: 'ok', durationMs: 1 });
  await badOriginClient.flush();
  assert.equal(disabledTransport.calls.length, 0);

  // 3. Two events, 429 rate limit with identical retry bytes, default private content
  const requestId = 'offline-request-0001';
  const transport = fakeTransport((call, index) => {
    if (index === 1) {
      return { status: 429, headers: { 'Retry-After': '0' }, body: '{"error":"rate limited"}' };
    }
    return batchAccepted(2, 'evt-offline');
  });
  const client = new LogmothTraceClient({
    env: FAKE_ENV,
    transport,
    flushIntervalMs: 60_000,
    maxAttempts: 3,
    maxRetryAfterMs: 1000,
  });

  const okResult = await traceServerCall(client, {
    requestId,
    operation: 'synthetic_model_call',
    model: 'synthetic',
    step: 'synthetic_model_call',
    run: async () => ({ answer: SENSITIVE.secret, email: SENSITIVE.email }),
  });
  assert.equal(okResult.answer, SENSITIVE.secret, 'call result must be preserved');

  const thrownError = new Error(SENSITIVE.rawError);
  await assert.rejects(
    traceServerCall(client, {
      requestId,
      operation: 'synthetic_model_call',
      model: 'synthetic',
      step: 'synthetic_model_call',
      run: async () => {
        throw thrownError;
      },
    }),
    (error) => error === thrownError,
    'call error must be preserved',
  );

  const summary = await client.flush();
  assert.equal(transport.calls.length, 2, 'one 429 plus one accepted retry');
  assert.equal(summary.delivered, 2);
  assert.deepEqual(
    summary.events.map((item) => item.event_id),
    ['evt-offline-1', 'evt-offline-2'],
    'opaque event IDs must match exactly',
  );
  assert.equal(client.stats.rateLimited, 1);
  assert.equal(client.stats.retries, 1);

  for (const call of transport.calls) {
    assert.equal(call.url, `${FAKE_ORIGIN}${BATCH_PATH}`);
    assert.equal(call.url, `${FAKE_ORIGIN}/v1/ns/agent_traces/events:batch`);
    assert.equal(call.method, 'POST');
    assert.equal(call.headers.Authorization, `Bearer ${FAKE_INGEST_KEY}`);
    assert.equal(call.headers['Content-Type'], 'application/x-ndjson');
    assert.ok(call.timeoutMs > 0, 'request must set a timeout');
  }
  // Identical NDJSON bytes and idempotency keys on retry
  assert.equal(transport.calls[0].body, transport.calls[1].body);
  assert.ok(transport.calls[0].bytes.equals(transport.calls[1].bytes));

  const body = transport.calls[0].body;
  const lines = body.split('\n').filter((line) => line.length > 0);
  assert.equal(lines.length, 2);
  const events = lines.map((line) => JSON.parse(line));
  const keys = events.map((event) => event.idempotency_key);
  assert.equal(typeof keys[0], 'string');
  assert.ok(keys[0].length > 0);
  assert.notEqual(keys[0], keys[1], 'each event needs a distinct idempotency_key');

  for (const event of events) {
    assertRfc3339(event.ts);
    assert.equal(event.attrs.request_id, requestId);
    assert.equal(typeof event.attrs.operation, 'string');
    assert.equal(typeof event.attrs.model, 'string');
    assert.equal(typeof event.attrs.status, 'string');
    assert.equal(typeof event.attrs.duration_ms, 'number');
    assert.ok(Number.isFinite(event.attrs.duration_ms) && event.attrs.duration_ms >= 0);
    assert.equal(typeof event.payloads.trace, 'object');
    assert.equal(event.payloads.trace.step, 'synthetic_model_call');
    assert.equal('content' in event.payloads.trace, false, 'raw content excluded by default');
  }
  assert.deepEqual(events.map((event) => event.attrs.status), ['ok', 'error']);
  assert.equal(events[1].payloads.trace.error_kind, 'Error');

  // No sensitive input, key, header, email or raw error in the NDJSON body
  for (const forbidden of [SENSITIVE.secret, SENSITIVE.email, SENSITIVE.header, SENSITIVE.rawError, FAKE_INGEST_KEY, 'hunter2']) {
    assert.equal(body.includes(forbidden), false, 'body must not contain sensitive input');
  }

  // 4. Explicit opt-in content requires a separate reviewed value
  const optInTransport = fakeTransport(() => batchAccepted(1, 'evt-optin'));
  const optInClient = new LogmothTraceClient({ env: FAKE_ENV, transport: optInTransport, flushIntervalMs: 60_000 });
  const sample = { prompt: 'Sample check: what is today?', response: 'Sample check answer.' };
  await runSyntheticServerCall(optInClient, { includeContent: true, reviewedContent: sample });
  await optInClient.flush();
  const optInEvent = JSON.parse(optInTransport.calls[0].body.trim());
  assert.deepEqual(optInEvent.payloads.trace.content, sample);

  // Without reviewedContent, content stays omitted even with includeContent=true
  const omittedTransport = fakeTransport(() => batchAccepted(1, 'evt-omit'));
  const omittedClient = new LogmothTraceClient({ env: FAKE_ENV, transport: omittedTransport, flushIntervalMs: 60_000 });
  await runSyntheticServerCall(omittedClient, { includeContent: true, reviewedContent: null });
  await omittedClient.flush();
  const omittedEvent = JSON.parse(omittedTransport.calls[0].body.trim());
  assert.equal('content' in omittedEvent.payloads.trace, false);

  // 5. Non-retryable rejection is not retried
  const rejectTransport = fakeTransport(() => ({ status: 403, headers: {}, body: 'forbidden' }));
  const rejectClient = new LogmothTraceClient({ env: FAKE_ENV, transport: rejectTransport, flushIntervalMs: 60_000 });
  rejectClient.traceStep({ requestId: 'offline-reject', operation: 'synthetic_demo', model: 'synthetic', status: 'ok', durationMs: 1 });
  const rejectSummary = await rejectClient.flush();
  assert.equal(rejectTransport.calls.length, 1);
  assert.equal(rejectClient.stats.rejected, 1);
  assert.equal(rejectSummary.delivered, 0);

  // 6. Query simulation: matching and mismatched results
  const sentEventId = 'evt-query-1';
  const matchingEvents = [
    {
      event_id: sentEventId,
      attrs: { request_id: requestId },
      payloads: { trace: { step: 'synthetic_model_call', outcome: 'ok', content: sample } },
    },
  ];
  const queryTransport = fakeTransport(() => ({
    status: 200,
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ events: matchingEvents }),
  }));
  const found = await queryTraceByRequestId({
    instanceUrl: FAKE_ORIGIN,
    readKey: FAKE_READ_KEY,
    requestId,
    transport: queryTransport,
  });
  assert.equal(eventMatches(found, { requestId, eventId: sentEventId, expectedSample: sample }), true);
  const queryCall = queryTransport.calls[0];
  assert.equal(queryCall.url, `${FAKE_ORIGIN}${QUERY_PATH}`);
  assert.equal(queryCall.url, `${FAKE_ORIGIN}/v1/ns/agent_traces/query`);
  assert.equal(queryCall.method, 'POST');
  assert.equal(queryCall.headers['Content-Type'], 'application/json');
  assert.equal(queryCall.headers.Authorization, `Bearer ${FAKE_READ_KEY}`);
  assert.notEqual(queryCall.headers.Authorization, `Bearer ${FAKE_INGEST_KEY}`);
  const queryBody = JSON.parse(queryCall.body);
  assert.deepEqual(queryBody.where, [{ attr: 'request_id', eq: requestId }]);
  assert.deepEqual(queryBody.include, { attrs: '*', payloads: ['trace'] });
  assert.equal(queryBody.page_size, 5);

  // Mismatched event_id (exact opaque comparison)
  assert.equal(
    eventMatches(matchingEvents, { requestId, eventId: `${sentEventId}-other`, expectedSample: sample }),
    false,
  );
  // Mismatched request_id
  assert.equal(
    eventMatches([{ ...matchingEvents[0], attrs: { request_id: 'other-request' } }], {
      requestId,
      eventId: sentEventId,
      expectedSample: sample,
    }),
    false,
  );
  // Mismatched payload content
  assert.equal(
    eventMatches(
      [{ ...matchingEvents[0], payloads: { trace: { step: 'synthetic_model_call', outcome: 'ok' } } }],
      { requestId, eventId: sentEventId, expectedSample: sample },
    ),
    false,
  );
  // Empty query result
  assert.equal(eventMatches([], { requestId, eventId: sentEventId, expectedSample: sample }), false);

  console.log('offline checks passed:');
  console.log('  - origin validation (https, one label under logmoth.sh, no port/path/credentials)');
  console.log('  - no config means no send');
  console.log('  - batch path /v1/ns/agent_traces/events:batch with Bearer ingest key and NDJSON');
  console.log('  - two events with request_id, trace payload, numeric duration_ms');
  console.log('  - distinct idempotency_key per event, identical retry bytes on 429');
  console.log('  - no sensitive inputs or secrets in event bodies');
  console.log('  - opt-in reviewed content, non-retryable 403');
  console.log('  - query endpoint with separate read key, matching and mismatched results');
}

async function runLiveCheck() {
  const origin = validateInstanceOrigin(process.env.LOGMOTH_INSTANCE_URL);
  const ingestKey = process.env.LOGMOTH_INGEST_KEY;
  if (!origin || typeof ingestKey !== 'string' || ingestKey.trim() === '') {
    console.error('Set LOGMOTH_INSTANCE_URL (https://<label>.logmoth.sh) and LOGMOTH_INGEST_KEY first.');
    process.exitCode = 2;
    return;
  }
  const requestId = randomUUID();
  const sample = {
    prompt: 'Logmoth sample check: what is today?',
    response: 'Logmoth sample answer: this is a harmless fixed test response.',
  };
  const client = new LogmothTraceClient({
    env: process.env,
    transport: httpsTransport,
    flushIntervalMs: 60_000,
    closeTimeoutMs: 15_000,
  });
  if (!client.enabled) {
    console.error('Logmoth configuration is invalid. Nothing was sent.');
    process.exitCode = 2;
    return;
  }

  await runSyntheticServerCall(client, {
    requestId,
    includeContent: true,
    reviewedContent: sample,
  });
  const summary = await client.close({ timeoutMs: 15_000 });
  const receipt = summary && Array.isArray(summary.events) ? summary.events[0] : null;
  if (!receipt || typeof receipt.event_id !== 'string' || receipt.event_id === '' || summary.delivered !== 1) {
    console.error(`ingest=failed delivered=${summary ? summary.delivered : 0} timed_out=${summary ? summary.timedOut === true : false}`);
    process.exitCode = 1;
    return;
  }

  console.log(`request_id=${requestId}`);
  console.log(`event_id=${receipt.event_id}`);
  console.log('ingest=accepted');

  const readKey = process.env.LOGMOTH_READ_KEY;
  if (typeof readKey === 'string' && readKey.trim() !== '') {
    try {
      const events = await queryTraceByRequestId({
        instanceUrl: origin,
        readKey,
        requestId,
        transport: httpsTransport,
      });
      if (eventMatches(events, { requestId, eventId: receipt.event_id, expectedSample: sample })) {
        console.log('lookup=verified');
      } else {
        console.log('lookup=mismatch');
        process.exitCode = 1;
      }
    } catch {
      console.log('lookup=failed');
      process.exitCode = 1;
    }
  } else {
    console.log('lookup=write-only');
    console.log('Set LOGMOTH_READ_KEY locally to verify automatically, or run this in the instance UI:');
    console.log(`SELECT *, payloads.trace FROM agent_traces WHERE request_id = '${requestId}' LIMIT 5`);
  }
}

const isLive = process.argv.includes('--live');
if (isLive) {
  await runLiveCheck();
} else {
  await runOfflineChecks();
}
