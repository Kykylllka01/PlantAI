import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtemp, rmdir, unlink } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import sharp from 'sharp';
import { loadConfig } from '../src/config.mjs';
import { createServer } from '../src/server.mjs';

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
    catalog,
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
    email: owner, city: '', timeZone: 'Europe/Moscow', reminderTime: '09:00', remindersEnabled: true,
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
      await rmdir(root);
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
    id: water.id, plantId: created.id, type: 'water', intervalDays: 12, dueDate: '2026-04-12',
  });
  expectError(await addPlant(api, token, 'plant-1', { ...plant, name: 'Другая' }), 409, 'REQUEST_ID_CONFLICT');

  const profile = await api.request('/v1/profile', {
    method: 'PATCH', token, body: { city: 'Тюмень', reminderTime: '07:05', remindersEnabled: false },
  });
  assert.equal(profile.status, 200);
  assert.equal(profile.body.today, '2026-04-01');
  assert.deepEqual(profile.body.profile, {
    email: owner, city: 'Тюмень', timeZone: 'Asia/Yekaterinburg',
    reminderTime: '07:05', remindersEnabled: false,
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
    await rmdir(root);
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
  assert.deepEqual(await api.request('/v1/account', { method: 'DELETE', token }), { status: 200, body: {} });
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
