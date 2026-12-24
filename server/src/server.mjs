import { once } from 'node:events';
import { createServer as createHttpServer } from 'node:http';
import { isIP } from 'node:net';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import sharp from 'sharp';
import { isLoopback, loadConfig } from './config.mjs';
import { ApiError, openDatabase } from './db.mjs';
import { createVisualRecognizer } from './visual-recognition.mjs';
import { localizeRecord } from './articles.mjs';
import { answerPlantQuestion } from './advice.mjs';

const JSON_LIMIT = 16 * 1024;
const PLANT_PHOTO_LIMIT = 2 * 1024 * 1024;
const ANALYSIS_PHOTO_LIMIT = 6 * 1024 * 1024;
const MAX_CONCURRENT_ANALYSES = 3;
const MAX_CONCURRENT_PLANT_UPLOADS = 4;
const IMAGE_PREFIX = /^data:image\/(?:jpeg|png|webp|gif);base64,/i;
const decoder = new TextDecoder('utf-8', { fatal: true });

function json(res, status, value) {
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(JSON.stringify(value));
}

function invalid(message) {
  return new ApiError(400, 'INVALID_INPUT', message);
}

function tooLarge() {
  return new ApiError(413, 'PAYLOAD_TOO_LARGE', 'Данные запроса слишком большие.');
}

async function readJson(req, limit = JSON_LIMIT) {
  if (Number(req.headers['content-length']) > limit) throw tooLarge();
  const contentType = req.headers['content-type'];
  if (contentType?.split(';', 1)[0].trim().toLowerCase() !== 'application/json') {
    throw new ApiError(415, 'UNSUPPORTED_MEDIA_TYPE', 'Отправьте данные в формате application/json.');
  }

  let size = 0;
  const chunks = [];
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > limit) throw tooLarge();
    chunks.push(chunk);
  }
  let body;
  try {
    body = JSON.parse(decoder.decode(Buffer.concat(chunks, size)));
  } catch {
    throw new ApiError(400, 'INVALID_JSON', 'Не удалось прочитать JSON запроса.');
  }
  if (body === null || Array.isArray(body) || typeof body !== 'object') {
    throw invalid('Тело запроса должно быть объектом JSON.');
  }
  return body;
}

function inputText(value, label, maxLength) {
  if (typeof value !== 'string' || !value.isWellFormed() || /[\u0000-\u001f\u007f]/u.test(value)) {
    throw invalid(`Укажите корректное значение поля «${label}».`);
  }
  const text = value.trim();
  if (!text || text.length > maxLength) {
    throw invalid(`Поле «${label}» должно содержать от 1 до ${maxLength} символов.`);
  }
  return text;
}

function emailAddress(value) {
  const email = inputText(value, 'email', 254).toLowerCase();
  const [local, domain, ...rest] = email.split('@');
  const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
  if (rest.length || !domain?.includes('.') || !domain.split('.').every((part) => label.test(part))
    || local.length > 64 || !/^[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*$/.test(local)) {
    throw invalid('Укажите корректный адрес электронной почты.');
  }
  return email;
}

function imageValue(value, limit) {
  if (value === undefined) return undefined;
  if (typeof value !== 'string') throw invalid('Изображение должно быть строкой Base64.');
  const prefix = value.match(IMAGE_PREFIX)?.[0] ?? '';
  if (value.length - prefix.length > Math.ceil(limit / 3) * 4) throw tooLarge();
  const encoded = value.slice(prefix.length);
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) {
    throw invalid('Некорректное изображение в формате Base64.');
  }
  const image = Buffer.from(encoded, 'base64');
  if (image.length > limit) throw tooLarge();
  const canonical = image.toString('base64');
  if (canonical !== encoded && canonical.replace(/=+$/, '') !== encoded) {
    throw invalid('Некорректное изображение в формате Base64.');
  }
  return prefix + canonical;
}

async function thumbnail(value) {
  const encoded = imageValue(value, PLANT_PHOTO_LIMIT);
  if (encoded === undefined) return undefined;
  try {
    const processor = sharp(Buffer.from(encoded.replace(IMAGE_PREFIX, ''), 'base64'), {
      limitInputPixels: 12_000_000, failOn: 'error',
    });
    const metadata = await processor.metadata();
    if (!['jpeg', 'png', 'webp', 'gif', 'heif'].includes(metadata.format)) throw new Error();
    return (await processor.rotate().resize({
      width: 480, height: 480, fit: 'inside', withoutEnlargement: true,
    }).flatten({ background: '#ffffff' }).jpeg({ quality: 78 }).toBuffer()).toString('base64');
  } catch {
    throw invalid('Не удалось обработать фотографию растения.');
  }
}

function profilePatch(body, catalog) {
  const changes = {};
  if (Object.hasOwn(body, 'city')) {
    const cityName = inputText(body.city, 'город', 120);
    const city = catalog.cities.find(({ name }) => name.toLowerCase() === cityName.toLowerCase());
    if (!city) throw invalid('Выберите город из справочника.');
    changes.city = city.name;
    changes.timeZone = city.timeZone;
  }
  if (Object.hasOwn(body, 'timeZone')) {
    const timeZone = inputText(body.timeZone, 'часовой пояс', 100);
    if (/^[+-]/.test(timeZone)) throw invalid('Укажите часовой пояс IANA.');
    let canonicalTimeZone;
    try {
      canonicalTimeZone = new Intl.DateTimeFormat('en', { timeZone }).resolvedOptions().timeZone;
    } catch {
      throw invalid('Укажите часовой пояс IANA.');
    }
    if (changes.timeZone && new Intl.DateTimeFormat('en', {
      timeZone: changes.timeZone,
    }).resolvedOptions().timeZone !== canonicalTimeZone) {
      throw invalid('Указанный часовой пояс не соответствует городу.');
    }
    changes.timeZone ??= canonicalTimeZone;
  }
  if (Object.hasOwn(body, 'reminderTime')) {
    if (typeof body.reminderTime !== 'string' || !/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(body.reminderTime)) {
      throw invalid('Укажите время напоминаний в формате ЧЧ:ММ.');
    }
    changes.reminderTime = body.reminderTime;
  }
  if (Object.hasOwn(body, 'reminderTypes')) {
    const types = body.reminderTypes;
    if (!Array.isArray(types) || !types.length || types.length > 3 || new Set(types).size !== types.length ||
        !types.every(type => ['water', 'feed', 'repot'].includes(type))) {
      throw invalid('Выберите виды напоминаний.');
    }
    changes.reminderTypes = types;
  }
  if (Object.hasOwn(body, 'remindersEnabled')) {
    if (typeof body.remindersEnabled !== 'boolean') throw invalid('Укажите, включены ли напоминания.');
    changes.remindersEnabled = body.remindersEnabled;
  }
  if (Object.hasOwn(body, 'email')) throw invalid('Адрес электронной почты нельзя изменить в профиле.');
  return changes;
}

function analysisInput(body) {
  if (!['identify', 'diagnose'].includes(body.kind)) throw invalid('Выберите вид анализа.');
  if (body.imageBase64 === undefined) throw invalid('Добавьте изображение для анализа.');
  const answers = body.answers === undefined ? [] : body.answers;
  if (!Array.isArray(answers) || answers.length > 8) {
    throw invalid('Можно передать до восьми ответов на уточняющие вопросы.');
  }
  return {
    kind: body.kind,
    imageBase64: imageValue(body.imageBase64, ANALYSIS_PHOTO_LIMIT),
    extraImageBase64: imageValue(body.extraImageBase64, ANALYSIS_PHOTO_LIMIT),
    answers: answers.map((answer) => {
      const normalized = typeof answer === 'string' ? answer.replace(/[\t\r\n]+/g, ' ') : answer;
      return inputText(normalized, 'ответ', 500);
    }),
  };
}

function smtpSender(config) {
  let transport;
  return async (email, code, purpose) => {
    const { host, port, secure, user, pass, from } = config;
    if (!host || !from || Boolean(user) !== Boolean(pass)) {
      throw new ApiError(503, 'MAIL_UNAVAILABLE', 'Отправка кодов временно недоступна.');
    }
    transport ??= import('nodemailer').then(({ default: nodemailer }) => nodemailer.createTransport({
      host, port, secure,
      requireTLS: !secure,
      auth: user ? { user, pass } : undefined,
      disableFileAccess: true,
      disableUrlAccess: true,
      connectionTimeout: 5_000,
      greetingTimeout: 5_000,
      socketTimeout: 10_000,
    }));
    const mail = await transport;
    await mail.sendMail({
      from,
      to: email,
      subject: purpose === 'delete' ? 'Подтверждение удаления аккаунта PlantAI' : 'Код входа в PlantAI',
      text: purpose === 'delete'
        ? `Код удаления аккаунта PlantAI: ${code}. После подтверждения данные будут удалены без возможности восстановления. Если вы не запрашивали удаление, не вводите код и никому его не сообщайте.`
        : `Ваш код входа в PlantAI: ${code}. Если вы не запрашивали код, проигнорируйте письмо.`,
    });
  };
}

export async function createServer({ config = loadConfig(), now = Date.now, catalog, analyze, advice = answerPlantQuestion, sendCode } = {}) {
  catalog ??= (await import('./catalog.mjs')).catalog;
  analyze ??= (await import('./vision.mjs')).analyze;
  sendCode ??= smtpSender(config.smtp);
  const speciesIds = new Set(catalog.species.map((species) => species.id));
  const store = openDatabase(config, catalog);
  const visual = config.vision.visualModelPath &&
    createVisualRecognizer(resolve(config.vision.visualModelPath), config.vision.visualPythonPath);
  let activeAnalyses = 0;
  let activePlantUploads = 0;
  const activeAdvice = new Set();

  async function handle(req, res) {
    const path = req.url?.split('?', 1)[0];
    const route = `${req.method} ${path}`;
    if (route === 'GET /health') return { ok: true };
    const time = Number(now());
    const peer = req.socket.remoteAddress ?? 'unknown';
    const trustedProxy = config.trustedProxy && peer.replace(/^::ffff:/i, '') === config.trustedProxy;
    const clientIp = trustedProxy && isIP(req.headers['x-real-ip']) ? req.headers['x-real-ip'] : peer;
    const proxied = ['forwarded', 'x-real-ip', 'x-forwarded-for', 'x-forwarded-host', 'x-forwarded-proto']
      .some((name) => Object.hasOwn(req.headers, name));
    const localTest = config.devOtp && isLoopback(server.address()?.address) && isLoopback(peer)
      && !trustedProxy && !proxied;

    async function deliver(email, { code, nonce, key }, purpose) {
      if (localTest && email.endsWith('.test')) return { devCode: code };
      try {
        await sendCode(email, code, purpose);
      } catch {
        store.discardCode(key, nonce);
        throw new ApiError(503, 'MAIL_UNAVAILABLE', 'Не удалось отправить код. Попробуйте позже.');
      }
      return {};
    }

    if (route === 'POST /v1/auth/code') {
      const { email: rawEmail } = await readJson(req);
      const email = emailAddress(rawEmail);
      if (localTest && !email.endsWith('.test')) {
        throw invalid('Для локального теста используйте адрес в домене .test.');
      }
      return deliver(email, store.issueCode(email, clientIp, time), 'login');
    }

    if (route === 'POST /v1/auth/verify') {
      const { email: rawEmail, code } = await readJson(req);
      const email = emailAddress(rawEmail);
      if (typeof code !== 'string' || !/^\d{6}$/.test(code)) throw invalid('Введите код из шести цифр.');
      const { accountId, token } = store.verifyCode(email, code, clientIp, time);
      return { token, state: store.state(accountId, time, localTest) };
    }

    const token = /^Bearer ([A-Za-z0-9_-]{43})$/i.exec(req.headers.authorization ?? '')?.[1];
    function signedInAccount() {
      const id = token && store.authenticate(token, Number(now()));
      if (!id) throw new ApiError(401, 'UNAUTHORIZED', 'Войдите в аккаунт.');
      return id;
    }
    const accountId = signedInAccount();
    const state = () => store.state(accountId, time, localTest);

    if (route === 'POST /v1/auth/logout') {
      store.logout(token);
      return {};
    }
    store.limitAccountRequests(accountId, time);
    if (route === 'POST /v1/account/delete-code') {
      const challenge = store.issueDeletionCode(accountId, token, clientIp, time);
      return deliver(challenge.email, challenge, 'delete');
    }
    if (route === 'DELETE /v1/account') {
      if (!req.headers['content-type']) {
        throw new ApiError(400, 'CODE_REQUIRED', 'Обновите приложение и подтвердите удаление кодом из письма.');
      }
      const { code } = await readJson(req);
      if (typeof code !== 'string' || !/^\d{6}$/.test(code)) throw invalid('Введите код удаления из шести цифр.');
      store.deleteAccount(signedInAccount(), token, code, clientIp, Number(now()));
      return {};
    }
    if (route === 'GET /v1/state') {
      res.setHeader('X-PlantAI-Session-TTL', String(store.remainingSessionMs(token, time)));
      return state();
    }
    if (route === 'PATCH /v1/profile') {
      const body = await readJson(req);
      store.updateProfile(signedInAccount(), profilePatch(body, catalog));
      return state();
    }
    if (route === 'POST /v1/plants') {
      if (activePlantUploads >= MAX_CONCURRENT_PLANT_UPLOADS) {
        throw new ApiError(503, 'UPLOAD_BUSY', 'Сервис занят. Попробуйте сохранить растение немного позже.');
      }
      activePlantUploads++;
      try {
        const body = await readJson(req, Math.ceil(PLANT_PHOTO_LIMIT / 3) * 4 + JSON_LIMIT);
        const speciesId = inputText(body.speciesId, 'вид растения', 128);
        if (!speciesIds.has(speciesId)) throw invalid('Выберите вид растения из справочника.');
        const requestId = inputText(body.requestId, 'идентификатор запроса', 128);
        const plant = {
          speciesId,
          name: inputText(body.name, 'название растения', 120),
          room: body.room === undefined ? '' : inputText(body.room, 'комната', 120),
          photoBase64: await thumbnail(body.photoBase64),
        };
        store.addPlant(signedInAccount(), requestId, plant, time, localTest);
        return state();
      } finally {
        activePlantUploads--;
      }
    }
    const plantRoute = /^DELETE \/v1\/plants\/([\w-]+)$/.exec(route);
    if (plantRoute) {
      store.deletePlant(accountId, plantRoute[1]);
      return state();
    }
    const questionRoute = /^(GET|POST) \/v1\/plants\/([\w-]+)\/questions$/.exec(route);
    if (questionRoute) {
      const [, method, plantId] = questionRoute;
      const speciesId = store.speciesForAnalysis(accountId, plantId);
      const species = catalog.species.find(({ id }) => id === speciesId);
      const present = record => localizeRecord(record, species);
      if (method === 'GET') return { questions: store.plantQuestions(accountId, plantId).map(present) };
      const body = await readJson(req);
      const requestId = inputText(body.requestId, 'идентификатор запроса', 128);
      const question = inputText(typeof body.question === 'string' ? body.question.replace(/[\t\r\n]+/g, ' ') : body.question,
        'вопрос', 500);
      const saved = store.savedQuestion(accountId, plantId, requestId, question);
      if (saved) return present(saved);
      if (!species) throw invalid('Сведения о виде этого растения недоступны.');
      if (activeAdvice.has(accountId) || activeAdvice.size >= 3) {
        throw new ApiError(503, 'ADVICE_BUSY', 'Поиск источников уже выполняется. Попробуйте немного позже.');
      }
      activeAdvice.add(accountId);
      try {
        const previousQuestions = store.plantQuestions(accountId, plantId).slice(-3).map((item) => item.question);
        const calendar = store.careCalendar(accountId, plantId, time);
        const answer = await advice({ species, question, previousQuestions, symptoms: catalog.symptoms, calendar }, {
          apiKey: config.advice?.apiKey ?? config.vision.apiKey,
          model: config.advice?.model,
          beforeProviderRequest: () => store.reserveAdvice(signedInAccount(), Number(now())),
        });
        return present(store.saveQuestion(signedInAccount(), plantId, requestId, question, answer));
      } finally {
        activeAdvice.delete(accountId);
      }
    }
    if (route === 'POST /v1/notes') {
      const body = await readJson(req);
      const day = inputText(body.day, 'дата', 10);
      if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !Number.isFinite(Date.parse(day)) ||
          new Date(day).toISOString().slice(0, 10) !== day) throw invalid('Проверьте дату заметки.');
      store.addNote(signedInAccount(), inputText(body.requestId, 'идентификатор запроса', 128),
        inputText(body.plantId, 'растение', 128), day, inputText(body.text, 'заметка', 500));
      return state();
    }
    const noteRoute = /^(PATCH|DELETE) \/v1\/notes\/([\w-]+)$/.exec(route);
    if (noteRoute) {
      const changes = noteRoute[1] === 'DELETE' ? null : await readJson(req);
      if (changes) {
        if (changes.text === undefined && changes.done === undefined) throw invalid('Укажите изменения.');
        if (changes.text !== undefined) changes.text = inputText(changes.text, 'заметка', 500);
        if (changes.done !== undefined && typeof changes.done !== 'boolean') throw invalid('Проверьте отметку.');
      }
      store.changeNote(signedInAccount(), noteRoute[2], changes);
      return state();
    }
    const taskAction = /^POST \/v1\/tasks\/([\w-]+)\/(complete|snooze|wet|dry|dismiss)$/.exec(route);
    if (taskAction) {
      const body = await readJson(req);
      const requestId = inputText(body.requestId, 'идентификатор запроса', 128);
      store.changeTask(signedInAccount(), taskAction[1], taskAction[2], requestId, time);
      return state();
    }
    const taskPatch = /^PATCH \/v1\/tasks\/([\w-]+)$/.exec(route);
    if (taskPatch) {
      const { intervalDays } = await readJson(req);
      if (!Number.isInteger(intervalDays) || intervalDays < 1 || intervalDays > 3650) {
        throw invalid('Частота ухода должна составлять от 1 до 3650 дней.');
      }
      store.updateInterval(signedInAccount(), taskPatch[1], intervalDays, time);
      return state();
    }
    const subscription = /^POST \/v1\/subscription\/(start|cancel)$/.exec(route);
    if (subscription) {
      store.changeSubscription(accountId, subscription[1], time, localTest);
      return state();
    }
    if (route === 'POST /v1/analyze') {
      if (activeAnalyses >= MAX_CONCURRENT_ANALYSES) {
        throw new ApiError(503, 'VISION_BUSY', 'Сервис анализа занят. Попробуйте немного позже.');
      }
      activeAnalyses++;
      try {
        const body = await readJson(req, 2 * Math.ceil(ANALYSIS_PHOTO_LIMIT / 3) * 4 + JSON_LIMIT);
        const input = analysisInput(body);
        const plantId = body.plantId === undefined ? undefined : inputText(body.plantId, 'растение', 128);
        const speciesId = store.speciesForAnalysis(signedInAccount(), plantId);
        return await analyze({ ...input, speciesId }, {
          catalog,
          ...config.vision,
          visualRecognizer: visual?.score,
          beforeProviderRequest: () => store.reserveAnalysis(signedInAccount(), Number(now()), localTest),
        });
      } catch (error) {
        if (Number.isInteger(error?.status) && error.status >= 400 && error.status <= 599
          && /^[A-Z][A-Z0-9_]*$/.test(error.code) && typeof error.message === 'string') {
          throw new ApiError(error.status, error.code, error.message);
        }
        throw error;
      } finally {
        activeAnalyses--;
      }
    }
    throw new ApiError(404, 'NOT_FOUND', 'Маршрут не найден.');
  }

  const server = createHttpServer({ requestTimeout: 30_000, headersTimeout: 10_000 }, async (req, res) => {
    try {
      json(res, 200, await handle(req, res));
    } catch (error) {
      if (res.destroyed) return;
      const failure = error instanceof ApiError
        ? error
        : new ApiError(500, 'INTERNAL_ERROR', 'Не удалось выполнить запрос. Попробуйте позже.');
      if (!req.complete) res.setHeader('Connection', 'close');
      if (failure.status === 401) res.setHeader('WWW-Authenticate', 'Bearer');
      json(res, failure.status, { error: { code: failure.code, message: failure.message } });
    } finally {
      req.resume();
    }
  });

  server.once('close', () => {
    visual?.close();
    store.close();
  });
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const config = loadConfig();
  if (config.devOtp && !isLoopback(config.host)) {
    throw new Error('PLANTAI_DEV_OTP разрешён только при привязке к loopback.');
  }
  const server = await createServer({ config });
  server.listen(config.port, config.host);
  await once(server, 'listening');
  const { address, port } = server.address();
  console.log(`PlantAI слушает ${address}:${port}`);
}
