import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtemp, rmdir, unlink } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import sharp from 'sharp';
import { loadConfig } from '../src/config.mjs';
import { openDatabase } from '../src/db.mjs';
import { createServer } from '../src/server.mjs';

// Windows can briefly retain SQLite files after the connection closes.
async function removeEmptyTestDir(root) {
  for (let attempt = 0; ; attempt++) {
    try { await rmdir(root); return; }
    catch (error) {
      if (error.code !== 'ENOTEMPTY' || attempt >= 5) throw error;
      await new Promise(resolve => setTimeout(resolve, 50 * (attempt + 1)));
    }
  }
}

const catalog = {
  species: [{
    id: 'monstera',
    name: 'Монстера',
    latinName: 'Monstera deliciosa',
    aliases: [],
    care: { water: '', light: '', feed: '', repot: '', winter: '' },
    schedule: { waterDays: 7, winterWaterDays: 12, feedDays: 28, winterFeedDays: 0, repotDays: 365 },
    source: '',
    photo: '',
  }],
  symptoms: [],
  cities: [
    { name: 'Москва', timeZone: 'Europe/Moscow', coldMonths: [1, 2, 3, 11, 12] },
    { name: 'Тюмень', timeZone: 'Asia/Yekaterinburg', coldMonths: [1, 2, 3, 10, 11, 12] },
  ],
};
const owner = 'grower@example.test';
const photoBase64 = '/9j/4AAQ';
const plant = {
  speciesId: 'monstera',
  name: 'Монстера',
  room: 'Кухня',
  photoBase64: (await sharp({
    create: { width: 500, height: 500, channels: 3, background: '#eef3ec' },
  }).jpeg().toBuffer()).toString('base64'),
};
const identify = { kind: 'identify', imageBase64: photoBase64 };

async function fixture(t, options = {}) {
  let time = Date.parse(options.time ?? '2026-01-31T20:00:00.000Z');
  const config = loadConfig({
    PLANTAI_DB_PATH: ':memory:',
    PLANTAI_DEV_OTP: '1',
    ...options.env,
  });
  const server = await createServer({
    config: { ...config, ...options.config },
    now: () => time,
    catalog: options.catalog ?? catalog,
    analyze: options.analyze ?? (() => assert.fail('Анализ не должен вызываться')),
    advice: options.advice,
    sendCode: options.sendCode ?? (() => assert.fail('SMTP не должен вызываться')),
  });
  server.listen(0, options.bind ?? '127.0.0.1');
  await once(server, 'listening');
  let closing;
  function close() {
    closing ??= new Promise((resolve, reject) => {
      server.close((error) => error ? reject(error) : resolve());
    });
    return closing;
  }
  t.after(async () => {
    try {
      await close();
    } finally {
      await options.cleanup?.();
    }
  });
  const origin = `http://127.0.0.1:${server.address().port}`;

  async function request(path, { method = 'GET', body, raw, token, headers: extraHeaders } = {}) {
    const headers = { ...extraHeaders };
    if (body !== undefined || raw !== undefined) headers['Content-Type'] = 'application/json; charset=utf-8';
    if (token) headers.Authorization = `Bearer ${token}`;
    const response = await fetch(origin + path, {
      method, headers, body: raw ?? (body === undefined ? undefined : JSON.stringify(body)),
      signal: AbortSignal.timeout(5_000),
    });
    assert.equal(response.headers.get('content-type'), 'application/json; charset=utf-8');
    assert.equal(response.headers.get('cache-control'), 'no-store');
    if (path === '/v1/state' && response.ok) {
      const ttl = Number(response.headers.get('x-plantai-session-ttl'));
      assert.ok(ttl > 0 && ttl <= (options.config?.sessionTtlMs ?? config.sessionTtlMs));
    }
    return { status: response.status, body: await response.json() };
  }

  function code(email = owner) {
    return request('/v1/auth/code', { method: 'POST', body: { email } });
  }

  function verify(email, codeValue) {
    return request('/v1/auth/verify', { method: 'POST', body: { email, code: codeValue } });
  }

  async function signIn(email = owner) {
    const challenge = await code(email);
    assert.equal(challenge.status, 200);
    assert.match(challenge.body.devCode, /^\d{6}$/);
    const session = await verify(email, challenge.body.devCode);
    assert.equal(session.status, 200);
    return session.body;
  }

  return {
    request, code, verify, signIn, close,
    setTime(date) { time = Date.parse(date); },
    advance(ms) { time += ms; },
  };
}

function expectError(response, status, code) {
  assert.equal(response.status, status);
  assert.deepEqual(Object.keys(response.body), ['error']);
  assert.deepEqual(Object.keys(response.body.error).sort(), ['code', 'message']);
  assert.equal(response.body.error.code, code);
  assert.match(response.body.error.message, /[а-яё]/i);
}

function addPlant(api, token, requestId, fields = plant) {
  return api.request('/v1/plants', { method: 'POST', token, body: { ...fields, requestId } });
}

test('plant question history stays private and per plant, with idempotent submission and a daily limit', async (t) => {
  const historyContexts = [];
  const answer = { status: 'insufficient', sections: [], sources: [], message: 'Уточните состояние растения.' };
  const api = await fixture(t, {
    env: { PLANTAI_ADVICE_PER_DAY: '2' },
    advice: async ({ species, question, previousQuestions }, { beforeProviderRequest }) => {
      beforeProviderRequest();
      assert.equal(species.latinName, 'Monstera deliciosa');
      historyContexts.push({ question, previousQuestions });
      return answer;
    },
  });
  const { token } = await api.signIn();
  const other = await api.signIn('other@example.test');
  const creation = await addPlant(api, token, 'new-plant');
  assert.equal(creation.status, 200);
  const id = creation.body.plants[0].id;
  const path = '/v1/plants/' + id + '/questions';
  const ask = (requestId, question, who = token) => api.request(path, {
    method: 'POST', token: who, body: { requestId, question },
  });
  assert.deepEqual((await api.request(path, { token })).body, { questions: [] });
  expectError(await api.request(path, { token: other.token }), 404, 'PLANT_NOT_FOUND');
  expectError(await ask('forbidden', 'Как часто поливать?', other.token), 404, 'PLANT_NOT_FOUND');
  expectError(await ask('too-long', 'я'.repeat(501)), 400, 'INVALID_INPUT');
  const first = await ask('first', 'Как часто поливать?');
  assert.deepEqual(first, { status: 200, body: { id: 'first', question: 'Как часто поливать?', answer } });
  assert.deepEqual(await ask('first', 'Как часто поливать?'), first);
  const followup = await ask('followup', 'А зимой?');
  assert.equal(followup.status, 200);
  expectError(await ask('third', 'Какая нужна вода?'), 429, 'ADVICE_LIMIT');
  assert.deepEqual(historyContexts, [
    { question: 'Как часто поливать?', previousQuestions: [] },
    { question: 'А зимой?', previousQuestions: ['Как часто поливать?'] },
  ]);
  assert.deepEqual((await api.request(path, { token })).body.questions, [first.body, followup.body]);
  assert.equal((await api.request('/v1/plants/' + id, { method: 'DELETE', token })).status, 200);
  expectError(await api.request(path, { token }), 404, 'PLANT_NOT_FOUND');
});

test('production configuration requires delivery credentials, a persistent secret and disabled dev login', () => {
  const env = {
    NODE_ENV: 'production',
    PLANTAI_OTP_SECRET: 'x'.repeat(32),
    PLANTAI_SMTP_HOST: 'mail.example.test',
    PLANTAI_SMTP_FROM: 'sender@example.test',
    DEEPSEEK_API_KEY: 'fixture',
  };
  assert.equal(loadConfig(env).devOtp, false);
  for (const override of [
    { PLANTAI_DEV_OTP: '1' }, { PLANTAI_OTP_SECRET: '' }, { PLANTAI_SMTP_HOST: '' },
    { PLANTAI_SMTP_USER: 'mailer' }, { DEEPSEEK_API_KEY: '' },
  ]) assert.throws(() => loadConfig({ ...env, ...override }));
});

test('public health, syntax validation, expiry, replay and revocable Bearer sessions', async (t) => {
  const api = await fixture(t, { config: { otpTtlMs: 2_000, sessionTtlMs: 10_000 } });
  assert.deepEqual(await api.request('/health'), { status: 200, body: { ok: true } });
  expectError(await api.request('/v1/state'), 401, 'UNAUTHORIZED');
  expectError(await api.request('/v1/auth/code', { method: 'POST', raw: '{' }), 400, 'INVALID_JSON');
  expectError(await api.request('/v1/auth/code', { method: 'POST', raw: ' '.repeat(16 * 1024 + 1) }),
    413, 'PAYLOAD_TOO_LARGE');
  expectError(await api.code('wrong@example'), 400, 'INVALID_INPUT');

  const { body: { devCode: expired } } = await api.code(' Grower@EXAMPLE.test ');
  expectError(await api.code(), 429, 'CODE_COOLDOWN');
  api.advance(2_000);
  expectError(await api.verify(owner, expired), 400, 'INVALID_CODE');
  api.advance(60_000);
  const { body: { devCode } } = await api.code();
  const verified = await Promise.all([api.verify(owner, devCode), api.verify(owner, devCode)]);
  const successful = verified.find(({ status }) => status === 200);
  expectError(verified.find(({ status }) => status === 400), 400, 'INVALID_CODE');
  assert.deepEqual(successful.body.state.profile, {
    email: owner, city: '', timeZone: 'Europe/Moscow', reminderTime: '09:00', remindersEnabled: true, reminderTypes: ['water', 'feed', 'repot'],
  });
  const { token } = successful.body;
  assert.match(token, /^[A-Za-z0-9_-]{43}$/);
  assert.deepEqual(await api.request('/v1/state', { token }), { status: 200, body: successful.body.state });
  api.advance(10_000);
  expectError(await api.request('/v1/state', { token }), 401, 'UNAUTHORIZED');

  const next = await api.signIn();
  const otherSession = await api.signIn();
  assert.deepEqual(await api.request('/v1/auth/logout', { method: 'POST', token: next.token }), {
    status: 200, body: {},
  });
  expectError(await api.request('/v1/state', { token: next.token }), 401, 'UNAUTHORIZED');
  assert.equal((await api.request('/v1/state', { token: otherSession.token })).status, 200);
});

test('SQLite persists hashes and enforces the OTP attempt limit', async (t) => {
  const root = await mkdtemp(join(tmpdir(), 'plantai-core-'));
  const dbPath = join(root, 'fixture.sqlite');
  const api = await fixture(t, {
    env: { PLANTAI_DB_PATH: dbPath },
    async cleanup() {
      for (const path of [dbPath, `${dbPath}-wal`, `${dbPath}-shm`]) {
        try {
          await unlink(path);
        } catch (error) {
          if (error.code !== 'ENOENT') throw error;
        }
      }
      await removeEmptyTestDir(root);
    },
  });
  const { body: { devCode } } = await api.code();
  const db = new DatabaseSync(dbPath, { readOnly: true });
  try {
    const savedCode = db.prepare('SELECT code_hash FROM auth_codes WHERE email = ?').get(owner);
    assert.match(savedCode.code_hash, /^[0-9a-f]{64}$/);
    const wrong = devCode === '000000' ? '000001' : '000000';
    for (let index = 0; index < 5; index++) {
      expectError(await api.verify(owner, wrong), 400, 'INVALID_CODE');
    }
    expectError(await api.verify(owner, devCode), 400, 'INVALID_CODE');
    api.advance(60_000);
    const { token } = await api.signIn();
    assert.equal(db.prepare('SELECT count(*) AS count FROM auth_codes').get().count, 0);
    const savedSession = db.prepare('SELECT token_hash FROM sessions').get();
    assert.match(savedSession.token_hash, /^[0-9a-f]{64}$/);
    assert.equal(db.prepare('SELECT count(*) AS count FROM sessions WHERE token_hash = ?').get(token).count, 0);
  } finally {
    db.close();
  }
});

test('dev OTP requires the explicit flag and an actual loopback listener', async (t) => {
  for (const options of [{ bind: '0.0.0.0' }, { env: { PLANTAI_DEV_OTP: 'true' } }]) {
    const sent = [];
    const api = await fixture(t, { ...options, sendCode: (email, code) => sent.push({ email, code }) });
    assert.deepEqual(await api.code(), { status: 200, body: {} });
    assert.equal(sent.length, 1);
    assert.equal(sent[0].email, owner);
    assert.match(sent[0].code, /^\d{6}$/);
    assert.equal((await api.verify(owner, sent[0].code)).status, 200);
  }
});

test('forwarded requests to loopback never receive the development OTP in the response', async (t) => {
  const sent = [];
  const api = await fixture(t, { sendCode: (email, code) => sent.push({ email, code }) });
  const response = await api.request('/v1/auth/code', {
    method: 'POST', body: { email: owner }, headers: { Forwarded: 'for=192.0.2.2;proto=https' },
  });
  assert.deepEqual(response, { status: 200, body: {} });
  assert.equal(sent.length, 1);
  assert.equal(sent[0].email, owner);
  assert.match(sent[0].code, /^\d{6}$/);
});

test('mail failure invalidates the undelivered challenge and allows a retry', async (t) => {
  const sent = [];
  const api = await fixture(t, {
    env: { PLANTAI_DEV_OTP: '0' },
    sendCode(_email, code) {
      sent.push(code);
      if (sent.length === 1) throw new Error('Transport failure');
    },
  });
  expectError(await api.code(), 503, 'MAIL_UNAVAILABLE');
  expectError(await api.verify(owner, sent[0]), 400, 'INVALID_CODE');
  assert.deepEqual(await api.code(), { status: 200, body: {} });
  assert.equal((await api.verify(owner, sent[1])).status, 200);
});

test('city calendar, seasonal tasks, repeated mutations and account ownership', async (t) => {
  const api = await fixture(t, { time: '2026-03-31T20:00:00.000Z' });
  const { token, state } = await api.signIn();
  assert.equal(state.today, '2026-03-31');
  const [first, repeat] = await Promise.all([addPlant(api, token, 'plant-1'), addPlant(api, token, 'plant-1')]);
  assert.equal(first.status, 200);
  assert.deepEqual(repeat, first);
  const [created] = first.body.plants;
  assert.equal(created.name, plant.name);
  assert.equal(created.room, plant.room);
  assert.equal(created.speciesId, plant.speciesId);
  assert.equal(created.createdAt, '2026-03-31T20:00:00.000Z');
  const storedPhoto = await sharp(Buffer.from(created.photoBase64, 'base64')).metadata();
  assert.equal(storedPhoto.format, 'jpeg');
  assert.equal(storedPhoto.width, 480);
  assert.equal(storedPhoto.exif, undefined);
  assert.equal(first.body.plants.length, 1);
  assert.deepEqual(first.body.tasks.map(({ type }) => type), ['water', 'repot']);
  const water = first.body.tasks.find(({ type }) => type === 'water');
  assert.deepEqual(water, {
    id: water.id, plantId: created.id, type: 'water', intervalDays: 12, recommendedDays: 12, dueDate: '2026-04-12',
  });
  expectError(await addPlant(api, token, 'plant-1', { ...plant, name: 'Другая' }), 409, 'REQUEST_ID_CONFLICT');

  const profile = await api.request('/v1/profile', {
    method: 'PATCH', token, body: { city: 'Тюмень', reminderTime: '07:05', remindersEnabled: false },
  });
  assert.equal(profile.status, 200);
  assert.equal(profile.body.today, '2026-04-01');
  assert.deepEqual(profile.body.profile, {
    email: owner, city: 'Тюмень', timeZone: 'Asia/Yekaterinburg',
    reminderTime: '07:05', remindersEnabled: false, reminderTypes: ['water', 'feed', 'repot'],
  });
  assert.deepEqual(profile.body.tasks.map(({ type, dueDate, intervalDays }) => [type, dueDate, intervalDays]), [
    ['water', '2026-04-07', 7], ['feed', '2026-04-28', 28], ['repot', '2027-03-31', 365],
  ]);
  expectError(await api.request('/v1/profile', {
    method: 'PATCH', token, body: { city: 'Тюмень', timeZone: 'Europe/Moscow' },
  }), 400, 'INVALID_INPUT');
  expectError(await api.request('/v1/profile', {
    method: 'PATCH', token, body: { reminderTime: '25:00' },
  }), 400, 'INVALID_INPUT');

  const taskPath = `/v1/tasks/${water.id}`;
  const snooze = await api.request(taskPath + '/snooze', { method: 'POST', token, body: { requestId: 'snooze' } });
  assert.equal(snooze.body.tasks[0].dueDate, '2026-04-08');
  assert.deepEqual(await api.request(taskPath + '/snooze', {
    method: 'POST', token, body: { requestId: 'snooze' },
  }), snooze);
  const completed = await api.request(taskPath + '/complete', {
    method: 'POST', token, body: { requestId: 'complete' },
  });
  assert.equal(completed.body.tasks[0].dueDate, '2026-04-08');
  api.advance(86_400_000);
  const retried = await api.request(taskPath + '/complete', {
    method: 'POST', token, body: { requestId: 'complete' },
  });
  assert.equal(retried.body.tasks[0].dueDate, '2026-04-08');
  const changed = await api.request(taskPath, { method: 'PATCH', token, body: { intervalDays: 4 } });
  assert.equal(changed.body.tasks[0].intervalDays, 4);
  assert.equal(changed.body.tasks[0].dueDate, '2026-04-05');

  const { token: stranger } = await api.signIn('another@example.test');
  assert.deepEqual((await api.request('/v1/state', { token: stranger })).body.plants, []);
  expectError(await api.request(taskPath, { method: 'PATCH', token: stranger, body: { intervalDays: 10 } }),
    404, 'TASK_NOT_FOUND');
  expectError(await api.request(taskPath + '/complete', {
    method: 'POST', token: stranger, body: { requestId: 'complete' },
  }), 404, 'TASK_NOT_FOUND');
  const plantPath = `/v1/plants/${created.id}`;
  expectError(await api.request(plantPath, { method: 'DELETE', token: stranger }), 404, 'PLANT_NOT_FOUND');
  const deleted = await api.request(plantPath, { method: 'DELETE', token });
  assert.equal(deleted.status, 200);
  assert.deepEqual(deleted.body.plants, []);
  assert.deepEqual(deleted.body.tasks, []);
  assert.deepEqual((await addPlant(api, token, 'plant-1')).body.plants, []);
});

test('completed care mutation stays idempotent after restarting with the same SQLite database', async (t) => {
  const root = await mkdtemp(join(tmpdir(), 'plantai-restart-'));
  const dbPath = join(root, 'fixture.sqlite');
  const env = { PLANTAI_DB_PATH: dbPath };
  let first;
  let second;
  t.after(async () => {
    await second?.close();
    await first?.close();
    for (const path of [dbPath, `${dbPath}-wal`, `${dbPath}-shm`]) {
      try {
        await unlink(path);
      } catch (error) {
        if (error.code !== 'ENOENT') throw error;
      }
    }
    await removeEmptyTestDir(root);
  });

  first = await fixture(t, { env, time: '2026-06-01T12:00:00.000Z' });
  const { token } = await first.signIn();
  const created = await addPlant(first, token, 'restart-plant');
  assert.equal(created.status, 200);
  const waterId = created.body.tasks.find(({ type }) => type === 'water').id;
  const route = `/v1/tasks/${waterId}/complete`;
  const mutation = { method: 'POST', token, body: { requestId: 'complete-before-restart' } };
  const completed = await first.request(route, mutation);
  assert.equal(completed.status, 200);
  const originalDueDate = completed.body.tasks.find(({ id }) => id === waterId).dueDate;
  await first.close();

  second = await fixture(t, { env, time: '2026-06-02T12:00:00.000Z' });
  const repeated = await second.request(route, mutation);
  assert.equal(repeated.status, 200);
  assert.equal(repeated.body.tasks.find(({ id }) => id === waterId).dueDate, originalDueDate);
});

test('subscription period clamps month-end and cancellation keeps paid access until expiry', async (t) => {
  const api = await fixture(t, { config: { sessionTtlMs: 90 * 86_400_000 } });
  const { token, state } = await api.signIn();
  assert.deepEqual(state.plan, { testMode: true, active: false, autoRenew: false, periodEnd: null, priceRub: 149 });
  for (const id of ['one', 'two', 'three']) {
    assert.equal((await addPlant(api, token, id)).status, 200);
  }
  expectError(await addPlant(api, token, 'four'), 409, 'PLANT_LIMIT');
  const start = () => api.request('/v1/subscription/start', { method: 'POST', token });
  const started = await start();
  assert.deepEqual(started.body.plan, { testMode: true, active: true, autoRenew: true, periodEnd: '2026-02-28', priceRub: 149 });
  api.advance(86_400_000);
  assert.deepEqual((await start()).body.plan, started.body.plan);
  const cancelled = await api.request('/v1/subscription/cancel', { method: 'POST', token });
  assert.deepEqual(cancelled.body.plan, { ...started.body.plan, autoRenew: false });
  assert.equal((await addPlant(api, token, 'four')).body.plants.length, 4);
  api.setTime('2026-02-27T21:00:00.000Z');
  const expired = await api.request('/v1/state', { token });
  assert.deepEqual(expired.body.plan, { ...cancelled.body.plan, active: false });
  assert.equal(expired.body.plants.length, 4);
  expectError(await addPlant(api, token, 'five'), 409, 'PLANT_LIMIT');
});

test('public access uses free entitlements even if an old local test plan exists', async (t) => {
  const api = await fixture(t);
  const { token } = await api.signIn();
  const publicHeaders = { 'X-Real-IP': '192.0.2.1' };
  const start = await api.request('/v1/subscription/start', { method: 'POST', token });
  assert.equal(start.body.plan.active, true);
  const remote = await api.request('/v1/state', { token, headers: publicHeaders });
  assert.deepEqual(remote.body.plan, {
    testMode: false, active: false, autoRenew: false, periodEnd: null, priceRub: 149,
  });
  expectError(await api.request('/v1/subscription/start', {
    method: 'POST', token, headers: publicHeaders,
  }), 403, 'TEST_PLAN_DISABLED');
  for (const id of ['first', 'second', 'third']) assert.equal((await addPlant(api, token, id)).status, 200);
  expectError(await api.request('/v1/plants', {
    method: 'POST', token, headers: publicHeaders, body: { ...plant, requestId: 'fourth' },
  }), 409, 'PLANT_LIMIT');
});

test('deletion requires a separate fresh challenge for the current session', async t => {
  const api = await fixture(t);
  const { token } = await api.signIn();
  const other = await api.signIn();
  const request = () => api.request('/v1/account/delete-code', { method: 'POST', token });
  const remove = (code, bearer = token) => api.request('/v1/account', {
    method: 'DELETE', token: bearer, body: { code },
  });
  expectError(await api.request('/v1/account', { method: 'DELETE', token }), 400, 'CODE_REQUIRED');
  const login = await api.code();
  expectError(await remove(login.body.devCode), 400, 'INVALID_CODE');
  assert.equal((await api.verify(owner,login.body.devCode)).status, 200);
  const { body: { devCode } } = await request();
  assert.match(devCode, /^\d{6}$/);
  expectError(await request(), 429, 'CODE_COOLDOWN');
  expectError(await remove(devCode, other.token), 400, 'INVALID_CODE');
  expectError(await api.verify(owner, devCode), 400, 'INVALID_CODE');
  for (let attempt = 0; attempt < 5; attempt++) {
    expectError(await remove(devCode === '000000' ? '111111' : '000000'), 400, 'INVALID_CODE');
  }
  expectError(await remove(devCode), 400, 'INVALID_CODE');
  api.advance(60_000);
  const second = await request();
  api.advance(600_001);
  expectError(await remove(second.body.devCode), 400, 'INVALID_CODE');
  assert.equal((await api.request('/v1/state', {token})).status, 200);
});

test('deletion mail goes to the signed-in address, never exposes codes and invalidates failed deliveries', async t => {
  const deliveries = [];
  const api = await fixture(t, { env:{PLANTAI_DEV_OTP:'0'}, sendCode(email, code, purpose) {
    deliveries.push({ email, code, purpose });
    if (deliveries.length === 2) throw new Error('Delivery failed');
  } });
  await api.code();
  const {body:{token}} = await api.verify(owner, deliveries[0].code);
  const request = () => api.request('/v1/account/delete-code',{token,method:'POST'});
  expectError(await request(),503,'MAIL_UNAVAILABLE');
  expectError(await api.request('/v1/account',{token,method:'DELETE',body:{code:deliveries[1].code}}),400,'INVALID_CODE');
  assert.deepEqual(await request(), {status:200,body:{}});
  assert.equal(deliveries[2].email,owner);
  assert.equal(deliveries[2].purpose,'delete');
});

test('deleting an account removes its plants, challenges and sessions, preserving other accounts and daily budget', async (t) => {
  const api = await fixture(t, {
    env: { PLANTAI_ANALYZE_FREE_PER_DAY: '1' },
    analyze: (_input, { beforeProviderRequest }) => {
      beforeProviderRequest();
      return { status: 'result' };
    },
  });
  const { token } = await api.signIn();
  const otherDevice = await api.signIn();
  const otherUser = await api.signIn('neighbour@example.test');
  await addPlant(api, token, 'owner-plant');
  await addPlant(api, otherUser.token, 'neighbour-plant');
  const analyze = (bearer) => api.request('/v1/analyze', { method: 'POST', token: bearer, body: identify });
  assert.equal((await analyze(token)).status, 200);
  const challenge = await api.code();
  const deletion = await api.request('/v1/account/delete-code', { method: 'POST', token });
  assert.deepEqual(await api.request('/v1/account', {
    method: 'DELETE', token, body: {code:deletion.body.devCode},
  }), { status: 200, body: {} });
  expectError(await api.request('/v1/state', { token }), 401, 'UNAUTHORIZED');
  expectError(await api.request('/v1/state', { token: otherDevice.token }), 401, 'UNAUTHORIZED');
  expectError(await api.verify(owner, challenge.body.devCode), 400, 'INVALID_CODE');
  const newAccount = await api.signIn();
  assert.deepEqual(newAccount.state.plants, []);
  assert.deepEqual(newAccount.state.tasks, []);
  expectError(await analyze(newAccount.token), 429, 'ANALYZE_LIMIT');
  assert.equal((await api.request('/v1/state', { token: otherUser.token })).body.plants.length, 1);
});

test('analysis validates input, enforces per-account quotas and forwards owned species', async (t) => {
  const calls = [];
  const api = await fixture(t, {
    env: { PLANTAI_ANALYZE_FREE_PER_DAY: '2', PLANTAI_ANALYZE_PAID_PER_DAY: '3' },
    analyze(input, options) {
      options.beforeProviderRequest();
      calls.push(input);
      assert.equal(options.catalog, catalog);
      assert.equal(options.model, 'deepseek-flash');
      if (input.extraImageBase64) {
        throw Object.assign(new Error('Анализ фото занял слишком много времени.'), {
          status: 504, code: 'VISION_TIMEOUT',
        });
      }
      return { status: 'result', candidateIds: ['monstera'] };
    },
  });
  const { token } = await api.signIn();
  const created = (await addPlant(api, token, 'plant')).body.plants[0];
  const { token: stranger } = await api.signIn('another@example.test');
  const run = (body, bearer = token) => api.request('/v1/analyze', { method: 'POST', token: bearer, body });
  expectError(await run({ ...identify, imageBase64: '??' }), 400, 'INVALID_INPUT');
  expectError(await run({ ...identify, answers: [123] }), 400, 'INVALID_INPUT');
  expectError(await run({ ...identify, answers: ['Пятна\u0000на листьях'] }), 400, 'INVALID_INPUT');
  expectError(await run({ ...identify, imageBase64: 'A'.repeat(9 * 1024 * 1024) }), 413, 'PAYLOAD_TOO_LARGE');
  expectError(await run({ ...identify, plantId: created.id }, stranger), 404, 'PLANT_NOT_FOUND');
  assert.equal(calls.length, 0);
  assert.deepEqual(await run({ ...identify, plantId: created.id, answers: ['Пятна\r\nна\tлистьях'] }), {
    status: 200, body: { status: 'result', candidateIds: ['monstera'] },
  });
  assert.deepEqual(calls[0].answers, ['Пятна на листьях']);
  assert.equal(calls[0].speciesId, 'monstera');
  assert.equal(calls[0].imageBase64, photoBase64);
  expectError(await run({ ...identify, kind: 'diagnose', extraImageBase64: photoBase64 }), 504, 'VISION_TIMEOUT');
  assert.equal(calls[1].kind, 'diagnose');
  expectError(await run(identify), 429, 'ANALYZE_LIMIT');
  assert.equal(calls.length, 2);
  assert.equal((await run(identify, stranger)).status, 200);
  assert.equal((await api.request('/v1/subscription/start', { method: 'POST', token })).status, 200);
  assert.equal((await run(identify)).status, 200);
  expectError(await run(identify), 429, 'ANALYZE_LIMIT');
  api.advance(86_400_000);
  assert.equal((await run(identify)).status, 200);
});

test('calendar notes and completion log are private, persistent and removed with a plant', async (t) => {
  const api = await fixture(t);
  const { token } = await api.signIn();
  const other = (await api.signIn('other@example.test')).token;
  const call = (path, method, body, session = token) => api.request(path, { method, token: session, body });
  const garden = await call('/v1/plants', 'POST', { speciesId: plant.speciesId, name: plant.name, requestId: 'p' });
  const plantId = garden.body.plants[0].id;
  const note = { plantId, day: '2026-02-01', text: 'Полить', requestId: 'n' };
  const create = (body, session) => call('/v1/notes', 'POST', body, session);
  assert.equal((await create({ ...note, day: '2026-02-30' })).status, 400);
  assert.equal((await create(note, other)).status, 404);
  const saved = await create(note);
  assert.deepEqual((await create(note)).body.notes, saved.body.notes);
  const path = '/v1/notes/' + saved.body.notes[0].id;
  assert.equal((await call(path, 'PATCH', { done: true }, other)).status, 404);
  assert.equal((await call(path, 'DELETE', undefined, other)).status, 404);
  assert.equal((await call(path, 'PATCH', { done: 'true' })).status, 400);
  assert.equal((await call(path, 'PATCH', { text: 'Проверить грунт' })).body.notes[0].text, 'Проверить грунт');
  assert.equal((await call(path, 'PATCH', { done: true })).body.notes[0].done, true);
  assert.equal((await call(path, 'DELETE')).body.notes.length, 0);
  await create({ ...note, requestId: 'n2' });
  const complete = () => call('/v1/tasks/' + garden.body.tasks[0].id + '/complete', 'POST', { requestId: 'c' });
  await complete();
  assert.deepEqual((await complete()).body.completed, [{ plantId, day: garden.body.today, type: 'water' }]);
  const foreign = (await api.request('/v1/state', { token: other })).body;
  assert.deepEqual(foreign.notes, []);
  assert.deepEqual(foreign.completed, []);
  const deleted = (await call('/v1/plants/' + plantId, 'DELETE')).body;
  assert.deepEqual(deleted.notes, []);
  assert.deepEqual(deleted.completed, []);
});

test('reminder filters survive profile edits and do not remove tasks', async t => {
  const api = await fixture(t);
  const { token } = await api.signIn();
  const created = await addPlant(api, token, 'reminders');
  const save = body => api.request('/v1/profile', { method: 'PATCH', token, body });
  assert.equal((await save({ reminderTypes: ['feed', 'repot'] })).status, 200);
  const edited = await save({ reminderTime: '13:10' });
  assert.deepEqual(edited.body.profile.reminderTypes, ['feed', 'repot']);
  assert.deepEqual(edited.body.tasks, created.body.tasks);
  for (const reminderTypes of [[], ['water','water'], 'feed', ['light'], [null]]) {
    expectError(await save({ reminderTypes }), 400, 'INVALID_INPUT');
  }
  const reloaded = await api.request('/v1/state', {token});
  assert.deepEqual(reloaded.body.profile.reminderTypes, ['feed','repot']);
});

test('an existing garden keeps its schedule and selected categories after migration and restart', async t => {
  const root = await mkdtemp(join(tmpdir(), 'plantai-reminder-test-'));
  const dbPath = join(root, 'test.sqlite');
  t.after(async () => {
    for (const suffix of ['', '-wal', '-shm']) {
      try { await unlink(dbPath + suffix); } catch (e) { if (e.code !== 'ENOENT') throw e; }
    }
    await removeEmptyTestDir(root);
  });
  const previous = new DatabaseSync(dbPath);
  try {
    previous.exec("CREATE TABLE accounts (id INTEGER PRIMARY KEY, email TEXT UNIQUE, city TEXT, time_zone TEXT, reminder_time TEXT, reminders_enabled INTEGER, period_end TEXT, auto_renew INTEGER) STRICT");
    previous.prepare("INSERT INTO accounts VALUES (1, ?, '', 'Europe/Moscow', '13:25', 1, NULL, 0)").run(owner);
  } finally { previous.close(); }
  for (const expected of [['water','feed','repot'], ['repot']]) {
    const store = openDatabase({ dbPath }, catalog);
    try {
      const {profile} = store.state(1, Date.now(), true);
      assert.equal(profile.reminderTime, '13:25');
      assert.deepEqual(profile.reminderTypes, expected);
      store.updateProfile(1, { reminderTypes: ['repot'] });
    } finally { store.close(); }
  }
});

test('actual catalog answers, article links and follow-ups persist over the local HTTP API', async t => {
  const { catalog: actual } = await import('../src/catalog.mjs');
  const api = await fixture(t, {catalog:actual});
  const { token } = await api.signIn();
  const garden = await addPlant(api, token, 'new-monstera', { ...plant, speciesId:'monstera-deliciosa' });
  assert.equal(garden.status, 200);
  const url = '/v1/plants/' + garden.body.plants[0].id + '/questions';
  const ask = async (requestId, question) => {
    const reply = await api.request(url, { method:'POST', token, body:{requestId, question} });
    assert.equal(reply.status, 200);
    return reply.body.answer;
  };
  const leaf = await ask('leaf', 'Почему желтеют листья?');
  assert.equal(leaf.origin, 'catalog');
  assert.equal(leaf.sources[0].url, 'https://extension.umd.edu/resource/yellowing-leaves-indoor-plants');
  const greeting = await ask('hello', 'как дела?');
  assert.equal(greeting.status, 'greeting');
  const care = await ask('water', 'Как понять, что пора поливать?');
  const species = actual.species.find(s => s.id === 'monstera-deliciosa');
  assert.equal(care.sources[0].url, species.source);
  const winter = await ask('winter','А зимой?');
  assert.match(winter.sections[0].text, /раз в 12 дней/);
  assert.equal(winter.sections[1].text, species.care.water);
  assert.doesNotMatch(winter.sections.map(s=>s.text).join(' '), /подкорм/);
  const history = await api.request(url, { token });
  assert.deepEqual(history.body.questions.map(q => q.answer), [leaf,greeting,care,winter]);
});

test('winter pause preserves custom feeding intervals in calendar answers and summer follow-ups', async t => {
  const { catalog: actual } = await import('../src/catalog.mjs');
  const api = await fixture(t, { catalog: actual, time: '2026-10-24T09:00:00Z' });
  const { token } = await api.signIn();
  const garden = await addPlant(api, token, 'pot', { ...plant, speciesId: 'monstera-deliciosa' });
  const feed = garden.body.tasks.find(task => task.type === 'feed');
  const edit = await api.request('/v1/tasks/' + feed.id, { method: 'PATCH', token, body: { intervalDays: 21 } });
  assert.equal(edit.status, 200);
  const ask = async (requestId, question) => {
    const res = await api.request('/v1/plants/' + feed.plantId + '/questions', {
      method: 'POST', token, body: { requestId, question },
    });
    assert.equal(res.status, 200);
    return res.body.answer.sections.map(s => s.text).join(' ');
  };
  assert.match(await ask('before', 'Как часто подкармливать зимой?'), /на паузе.*21 день/);
  api.setTime('2026-11-04T12:00:00Z');
  const winter = await api.request('/v1/state', { token });
  assert.ok(!winter.body.tasks.some(task => task.type === 'feed'));
  assert.match(await ask('winter', 'Как часто подкармливать?'), /на паузе.*21 день/);
  const summer = await ask('summer', 'А летом?');
  assert.match(summer, /раз в 21 день/);
  assert.doesNotMatch(summer, /28 дней|на паузе|Ближайшая проверка/);
});

test('only distinct wet days for a due watering task suggest a longer interval, never change it', async t => {
  const api = await fixture(t, { time: '2026-06-01T09:00:00Z' });
  const { token } = await api.signIn();
  const { token: other } = await api.signIn('other@example.test');
  const water = state => state.tasks.find(task => task.type === 'water');
  const garden = await addPlant(api, token, 'garden');
  const path = '/v1/tasks/' + water(garden.body).id;
  const post = (action, requestId, auth = token) =>
    api.request(path + '/' + action, { method: 'POST', token: auth, body: { requestId } });
  const act = async (action, requestId) => {
    const response = await post(action, requestId);
    assert.equal(response.status, 200);
    return water(response.body);
  };
  expectError(await post('wet', 'early'), 409, 'NOT_DUE');
  expectError(await post('wet', 'other', other), 404, 'TASK_NOT_FOUND');
  const feed = garden.body.tasks.find(task => task.type === 'feed');
  expectError(await api.request('/v1/tasks/' + feed.id + '/wet', {
    method: 'POST', token, body: { requestId: 'wrong' },
  }), 400, 'INVALID_INPUT');
  await act('snooze', 'normal');
  api.setTime('2026-06-09T20:59:00Z');
  const first = await act('wet', 'wet-1');
  assert.equal(first.dueDate, '2026-06-10');
  assert.equal(first.suggestedIntervalDays, undefined);
  assert.deepEqual(await act('wet', 'repeat-same-day'), first);
  api.advance(120_000); // Midnight in Moscow.
  assert.deepEqual(await act('wet', 'wet-1'), first);
  const suggestion = await act('wet', 'wet-2');
  assert.equal(suggestion.intervalDays, 7);
  assert.equal(suggestion.suggestedIntervalDays, 8);
  assert.equal(suggestion.dueDate, '2026-06-11');
  assert.deepEqual((await api.request('/v1/state', { token })).body.completed, []);
  expectError(await post('dismiss', 'dismiss-other', other), 404, 'TASK_NOT_FOUND');
  const dismissed = await act('dismiss', 'dismiss');
  assert.equal(dismissed.suggestedIntervalDays, undefined);
  assert.equal(dismissed.intervalDays, 7);
  assert.equal(dismissed.dueDate, '2026-06-11');
  assert.deepEqual(await act('dismiss', 'dismiss'), dismissed);
  api.advance(86_400_000);
  assert.equal((await act('wet', 'wet-3')).suggestedIntervalDays, undefined);
  await act('complete', 'done');
  api.advance(7 * 86_400_000);
  const next = await act('wet', 'wet-4');
  assert.equal(next.suggestedIntervalDays, 8);
  const applied = await api.request(path, { method: 'PATCH', token, body: { intervalDays: next.suggestedIntervalDays } });
  assert.equal(water(applied.body).intervalDays, 8);
  assert.equal(water(applied.body).suggestedIntervalDays, undefined);
  assert.equal(water(applied.body).dueDate, '2026-06-19');
});

test('0.8.6 moisture records survive upgrade and a second database open', async t => {
  const root = await mkdtemp(join(tmpdir(), 'plantai-water-migration-'));
  const dbPath = join(root, 'test.sqlite');
  t.after(async () => {
    for (const suffix of ['', '-wal', '-shm']) {
      try { await unlink(dbPath + suffix); } catch (e) { if (e.code !== 'ENOENT') throw e; }
    }
    await removeEmptyTestDir(root);
  });
  const legacy = new DatabaseSync(dbPath);
  try {
    legacy.exec(`CREATE TABLE water_feedback (
      task_id TEXT PRIMARY KEY REFERENCES tasks(id) ON DELETE CASCADE,
      wet_interval INTEGER NOT NULL CHECK (wet_interval BETWEEN 1 AND 3650),
      wet_day TEXT NOT NULL, previous_wet_day TEXT CHECK (previous_wet_day < wet_day)
    ) STRICT;`);
    legacy.exec("PRAGMA foreign_keys = OFF");
    legacy.exec("INSERT INTO water_feedback VALUES ('test-task',7,'2026-06-11','2026-06-10')");
  } finally { legacy.close(); }
  for (let i=0;i<2;i++) {
    const store = openDatabase({ dbPath }, catalog);
    store.close();
    const db = new DatabaseSync(dbPath);
    try {
      const row = db.prepare("SELECT * FROM water_feedback WHERE task_id = 'test-task'").get();
      assert.equal(row.moisture,'wet');
      assert.equal(row.observed_interval,7);
      assert.equal(row.observed_day,'2026-06-11');
      assert.equal(row.previous_day,'2026-06-10');
    } finally { db.close(); }
  }
});

test('confirmed early watering suggests a shorter interval only after two different cycles', async t => {
  const api = await fixture(t, {time:'2026-06-01T12:00:00Z'});
  const {token} = await api.signIn();
  const garden = await addPlant(api,token,'early-garden');
  const water = state => state.tasks.find(x => x.type === 'water');
  const path = '/v1/tasks/' + water(garden.body).id;
  const post = (action, requestId) => api.request(path + '/' + action, {method:'POST',token,body:{requestId}});
  expectError(await post('dry','same-day'),409,'NOT_EARLY');
  api.advance(5 * 86_400_000);
  const first = await post('dry','early-1');
  assert.equal(first.status,200);
  assert.equal(water(first.body).lastMoisture,'dry');
  assert.equal(water(first.body).dueDate,'2026-06-13');
  assert.equal(water(first.body).suggestedIntervalDays,undefined);
  assert.equal(first.body.completed.length,1);
  assert.deepEqual((await post('dry','second-tap')).body,first.body);
  api.advance(5 * 86_400_000);
  assert.equal(water((await api.request('/v1/state',{token})).body).canReportDry,true);
  const second = await post('dry','early-2');
  assert.equal(second.status,200);
  assert.equal(second.body.completed.length,2);
  assert.equal(water(second.body).intervalDays,7);
  assert.equal(water(second.body).suggestedIntervalDays,6);
  assert.equal(water(second.body).dueDate,'2026-06-18');
  const accepted = await api.request(path,{token,method:'PATCH',body:{intervalDays:6}});
  assert.equal(water(accepted.body).dueDate,'2026-06-17');
  assert.equal(water(accepted.body).suggestedIntervalDays,undefined);
  assert.equal(water(accepted.body).lastMoisture,undefined);
});

test('early watering excludes snoozes, different signals, other plants and ordinary completion', async t => {
  const api = await fixture(t,{time:'2026-06-01T12:00:00Z'});
  const {token} = await api.signIn();
  const other = (await api.signIn('other@example.test')).token;
  const garden = await addPlant(api,token,'separate');
  const id = garden.body.tasks.find(x => x.type === 'water').id;
  const feed = garden.body.tasks.find(x => x.type === 'feed').id;
  await addPlant(api,token,'other-pot');
  const post = (action,requestId,task=id,auth=token) =>
    api.request('/v1/tasks/'+task+'/'+action,{method:'POST',token:auth,body:{requestId}});
  api.advance(3 * 86_400_000);
  expectError(await post('dry','foreign',id,other),404,'TASK_NOT_FOUND');
  expectError(await post('dry','wrong-kind',feed),400,'INVALID_INPUT');
  await post('complete','ordinary');
  api.advance(5 * 86_400_000);
  const first = await post('dry','early');
  assert.equal(first.status,200);
  assert.ok(first.body.tasks.every(x => !x.suggestedIntervalDays));
  assert.ok(first.body.tasks.filter(x => x.id !== id).every(x=>!x.lastMoisture));
  api.advance(7 * 86_400_000);
  await post('snooze','postpone');
  expectError(await post('dry','late'),409,'NOT_EARLY');
  api.advance(86_400_000);
  const wet = await post('wet','wet');
  assert.equal(wet.status,200);
  assert.ok(wet.body.tasks.every(x => !x.suggestedIntervalDays));
  api.advance(86_400_000);
  await post('complete','done');
  api.advance(4 * 86_400_000);
  const dry = await post('dry','dry');
  assert.equal(dry.status,200);
  assert.ok(dry.body.tasks.every(x => !x.suggestedIntervalDays));
});

test('wet feedback expires and does not transfer to another pot or a new seasonal interval', async t => {
  const api = await fixture(t, { time: '2026-07-01T12:00:00Z' });
  let { token } = await api.signIn();
  const garden = await addPlant(api, token, 'first');
  await addPlant(api, token, 'second');
  const id = garden.body.tasks.find(task => task.type === 'water').id;
  const wet = async requestId => {
    const response = await api.request('/v1/tasks/' + id + '/wet', { method: 'POST', token, body: { requestId } });
    assert.equal(response.status, 200);
    assert.ok(response.body.tasks.every(t => t.id === id || t.suggestedIntervalDays === undefined));
    return response.body.tasks.find(t => t.id === id);
  };
  api.setTime('2026-07-08T12:00:00Z');
  assert.equal((await wet('first-day')).suggestedIntervalDays, undefined);
  api.setTime('2026-10-30T12:00:00Z');
  ({ token } = await api.signIn());
  assert.equal((await wet('months-later')).suggestedIntervalDays, undefined);
  api.advance(86_400_000);
  assert.equal((await wet('october')).suggestedIntervalDays, 8);
  api.advance(86_400_000);
  const winter = await wet('november');
  assert.equal(winter.intervalDays, 12);
  assert.equal(winter.suggestedIntervalDays, undefined);
  api.advance(86_400_000);
  assert.equal((await wet('again')).suggestedIntervalDays, 13);
});

test('calendar answers match season, personal interval, snooze and completion for each pot', async t => {
  const { catalog: actual } = await import('../src/catalog.mjs');
  const api = await fixture(t, {catalog:actual, time:'2026-10-11T12:00:00Z'});
  const { token } = await api.signIn();
  const sample = {...plant, speciesId:'monstera-deliciosa'};
  const first = await addPlant(api,token,'new-one',sample);
  const id = first.body.plants[0].id;
  const second = await addPlant(api,token,'new-two',{...sample,name:'Малышка'});
  const other = second.body.plants.find(p => p.id !== id).id;
  const task = first.body.tasks.find(t => t.type === 'water');
  assert.equal(task.intervalDays,7);
  const profile = await api.request('/v1/profile',{method:'PATCH',token,body:{timeZone:'Asia/Yekaterinburg'}});
  assert.equal(profile.body.profile.city,'');
  assert.equal(profile.body.tasks.find(t => t.id === task.id).intervalDays,12);
  assert.ok(!profile.body.tasks.some(t => t.type === 'feed'));
  const ask = async (pot,requestId,question='Как часто поливать?') => {
    const r = await api.request('/v1/plants/'+pot+'/questions',{method:'POST',token,body:{requestId,question}});
    assert.equal(r.status,200);
    return r.body.answer.sections.map(s=>s.text).join(' ');
  };
  const initial = await ask(id,'initial');
  assert.match(initial,/раз в 12 дней/);
  assert.match(initial,/23 октября/);
  assert.doesNotMatch(initial,/\.\./);
  assert.match(await ask(id,'winter-feed','Как часто удобрять?'),/на паузе/);
  const path = '/v1/tasks/'+task.id;
  await api.request(path,{method:'PATCH',token,body:{intervalDays:4}});
  const custom = await ask(id,'custom');
  assert.match(custom,/раз в 4 дня/);
  assert.match(custom,/15 октября/);
  assert.doesNotMatch(custom,/12 дней/);
  assert.equal(await ask(id,'initial'),initial);
  assert.equal(await ask(other,'different'),initial);
  await api.request(path+'/snooze',{method:'POST',token,body:{requestId:'snooze-monstera'}});
  assert.match(await ask(id,'later','Когда следующий полив?'),/16 октября/);
  await api.request(path+'/complete',{method:'POST',token,body:{requestId:'done-monstera'}});
  assert.match(await ask(id,'done'),/15 октября/);
  const reset = await api.request(path,{method:'PATCH',token,body:{intervalDays:12}});
  assert.equal(reset.status,200);
  assert.match(await ask(id,'auto'),/раз в 12 дней/);
  const warm = await api.request('/v1/profile',{method:'PATCH',token,body:{timeZone:'Europe/Moscow'}});
  assert.equal(warm.body.tasks.find(t => t.id === task.id).intervalDays,7);
  assert.match(await ask(id,'season'),/18 октября/);
});
