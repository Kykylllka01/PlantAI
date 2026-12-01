import { createHash, createHmac, randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto';
import { chmodSync, closeSync, mkdirSync, openSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

const TASK_TYPES = ['water', 'feed', 'repot'];
const DAY_MS = 86_400_000;
const OTP_RETRY_MS = 60_000;
const OTP_ATTEMPTS = 5;
const FREE_PLANTS = 3;
const PILOT_MAX_PLANTS = 100;
const PHOTO_BUDGET = 12 * 1024 * 1024;

export class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

function digest(value) {
  return createHash('sha256').update(value).digest('hex');
}

function dateAt(time, timeZone) {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
  }).format(time);
}

function addDays(date, days) {
  return new Date(Date.parse(date) + days * DAY_MS).toISOString().slice(0, 10);
}

function addMonth(date) {
  const day = Number(date.slice(8));
  const next = new Date(date);
  next.setUTCDate(1);
  next.setUTCMonth(next.getUTCMonth() + 1);
  const monthAfter = new Date(next);
  monthAfter.setUTCMonth(monthAfter.getUTCMonth() + 1, 0);
  next.setUTCDate(Math.min(day, monthAfter.getUTCDate()));
  return next.toISOString().slice(0, 10);
}

function planFor(account, today, localTest) {
  const testMode = localTest && account.email.endsWith('.test');
  const active = testMode && account.period_end !== null && today < account.period_end;
  return {
    testMode,
    active,
    autoRenew: active && Boolean(account.auto_renew),
    periodEnd: testMode ? account.period_end : null,
    priceRub: 149,
  };
}

function isCold(date, coldMonths) {
  return coldMonths.includes(Number(date.slice(5, 7)));
}

function taskSchedule(task, species, today, coldMonths) {
  if (!species) return null;
  const { schedule } = species;
  const cold = isCold(today, coldMonths);
  let defaultInterval = schedule.repotDays;
  if (task.type === 'water') {
    defaultInterval = cold ? schedule.winterWaterDays : schedule.waterDays;
  }
  if (task.type === 'feed') {
    defaultInterval = cold ? schedule.winterFeedDays : schedule.feedDays;
  }
  if (!Number.isInteger(defaultInterval) || defaultInterval <= 0) return null;

  const intervalDays = task.interval_override ?? defaultInterval;
  let dueDate = addDays(task.anchor_date, intervalDays);
  if (task.snooze_until > dueDate) dueDate = task.snooze_until;

  if (task.type === 'feed' && schedule.winterFeedDays === 0) {
    while (isCold(dueDate, coldMonths)) {
      const nextMonth = new Date(`${dueDate.slice(0, 7)}-01`);
      nextMonth.setUTCMonth(nextMonth.getUTCMonth() + 1);
      dueDate = nextMonth.toISOString().slice(0, 10);
    }
  }
  return { id: task.id, plantId: task.plant_id, type: task.type, dueDate, intervalDays };
}

const schema = `
  CREATE TABLE IF NOT EXISTS accounts (
    id INTEGER PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    city TEXT NOT NULL,
    time_zone TEXT NOT NULL,
    reminder_time TEXT NOT NULL DEFAULT '09:00',
    reminders_enabled INTEGER NOT NULL DEFAULT 1 CHECK (reminders_enabled IN (0, 1)),
    period_end TEXT,
    auto_renew INTEGER NOT NULL DEFAULT 0 CHECK (auto_renew IN (0, 1))
  ) STRICT;

  CREATE TABLE IF NOT EXISTS auth_codes (
    email TEXT PRIMARY KEY,
    code_hash TEXT NOT NULL,
    nonce TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    resend_at INTEGER NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)
  ) STRICT;
  CREATE INDEX IF NOT EXISTS auth_codes_expiry ON auth_codes(expires_at);

  CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    expires_at INTEGER NOT NULL
  ) STRICT;
  CREATE INDEX IF NOT EXISTS sessions_account ON sessions(account_id);
  CREATE INDEX IF NOT EXISTS sessions_expiry ON sessions(expires_at);

  CREATE TABLE IF NOT EXISTS plants (
    id TEXT PRIMARY KEY,
    account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    species_id TEXT NOT NULL,
    name TEXT NOT NULL,
    room TEXT NOT NULL,
    created_at TEXT NOT NULL,
    photo_base64 TEXT
  ) STRICT;
  CREATE INDEX IF NOT EXISTS plants_account ON plants(account_id, created_at, id);

  CREATE TABLE IF NOT EXISTS plant_questions (
    plant_id TEXT NOT NULL REFERENCES plants(id) ON DELETE CASCADE,
    request_id TEXT NOT NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    PRIMARY KEY (plant_id, request_id)
  ) STRICT;
  CREATE INDEX IF NOT EXISTS plant_questions_plant ON plant_questions(plant_id);

  CREATE TABLE IF NOT EXISTS tasks (
    id TEXT PRIMARY KEY,
    plant_id TEXT NOT NULL REFERENCES plants(id) ON DELETE CASCADE,
    type TEXT NOT NULL CHECK (type IN ('water', 'feed', 'repot')),
    anchor_date TEXT NOT NULL,
    interval_override INTEGER CHECK (interval_override BETWEEN 1 AND 3650),
    snooze_until TEXT,
    UNIQUE (plant_id, type)
  ) STRICT;

  CREATE TABLE IF NOT EXISTS mutations (
    account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    request_id TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    PRIMARY KEY (account_id, request_id)
  ) WITHOUT ROWID, STRICT;

  CREATE TABLE IF NOT EXISTS rate_limits (
    scope TEXT NOT NULL,
    subject TEXT NOT NULL,
    window_start INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    count INTEGER NOT NULL CHECK (count > 0),
    PRIMARY KEY (scope, subject)
  ) WITHOUT ROWID, STRICT;
  CREATE INDEX IF NOT EXISTS rate_limits_expiry ON rate_limits(expires_at);
`;

export function openDatabase(config, catalog) {
  const speciesById = new Map(catalog.species.map((species) => [species.id, species]));
  const citiesByName = new Map(catalog.cities.map((city) => [city.name.toLowerCase(), city]));
  const defaultCity = citiesByName.get('москва') ?? catalog.cities[0]
    ?? { name: 'Москва', timeZone: 'Europe/Moscow' };
  const path = config.dbPath;
  if (path !== ':memory:') {
    mkdirSync(dirname(resolve(path)), { recursive: true, mode: 0o700 });
    if (process.platform !== 'win32') {
      closeSync(openSync(path, 'a', 0o600));
      chmodSync(path, 0o600);
      for (const suffix of ['-wal', '-shm']) {
        try {
          chmodSync(path + suffix, 0o600);
        } catch (error) {
          if (error.code !== 'ENOENT') throw error;
        }
      }
    }
  }

  const db = new DatabaseSync(path, { timeout: 5000, enableForeignKeyConstraints: true });
  function transaction(work, mode = 'IMMEDIATE') {
    db.exec(`BEGIN ${mode}`);
    try {
      const result = work();
      db.exec('COMMIT');
      return result;
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
  }

  try {
    db.exec('PRAGMA journal_mode = WAL');
    db.exec('PRAGMA secure_delete = ON');
    transaction(() => db.exec(schema));
  } catch (error) {
    db.close();
    throw error;
  }

  function otpHash(email, nonce, code) {
    return createHmac('sha256', config.otpSecret)
      .update(JSON.stringify([email, nonce, code]))
      .digest('hex');
  }

  function accountById(accountId) {
    return db.prepare(`
      SELECT email, city, time_zone, reminder_time, reminders_enabled, period_end, auto_renew
      FROM accounts WHERE id = ?
    `).get(accountId);
  }

  function coldMonthsFor(account) {
    if (!account.city && account.time_zone === defaultCity.timeZone) return defaultCity.coldMonths ?? [];
    return citiesByName.get(account.city.toLowerCase())?.coldMonths ?? [];
  }

  function rateAllowed(scope, subject, now, windowMs, limit) {
    const windowStart = Math.floor(now / windowMs) * windowMs;
    const result = db.prepare(`
      INSERT INTO rate_limits (scope, subject, window_start, expires_at, count)
      VALUES (?, ?, ?, ?, 1)
      ON CONFLICT (scope, subject) DO UPDATE SET
        window_start = excluded.window_start,
        expires_at = excluded.expires_at,
        count = CASE WHEN rate_limits.window_start = excluded.window_start THEN count + 1 ELSE 1 END
      WHERE rate_limits.window_start < excluded.window_start
        OR (rate_limits.window_start = excluded.window_start AND count < ?)
    `).run(scope, subject, windowStart, windowStart + windowMs, limit);
    return result.changes === 1;
  }

  function changeOnce(accountId, requestId, payload, change) {
    const fingerprint = digest(JSON.stringify(payload));
    transaction(() => {
      const previous = db.prepare(`
        SELECT fingerprint FROM mutations WHERE account_id = ? AND request_id = ?
      `).get(accountId, requestId);
      if (previous) {
        if (previous.fingerprint !== fingerprint) {
          throw new ApiError(409, 'REQUEST_ID_CONFLICT', 'Этот идентификатор запроса уже использован.');
        }
        return;
      }
      change();
      db.prepare('INSERT INTO mutations (account_id, request_id, fingerprint) VALUES (?, ?, ?)')
        .run(accountId, requestId, fingerprint);
    });
  }

  function ownedTask(accountId, taskId) {
    const task = db.prepare(`
      SELECT t.id, t.plant_id, t.type, t.anchor_date, t.interval_override, t.snooze_until, p.species_id
      FROM tasks t JOIN plants p ON p.id = t.plant_id
      WHERE t.id = ? AND p.account_id = ?
    `).get(taskId, accountId);
    if (!task) throw new ApiError(404, 'TASK_NOT_FOUND', 'Задача не найдена.');
    return task;
  }

  function ownedSpecies(accountId, plantId) {
    const plant = db.prepare('SELECT species_id FROM plants WHERE id = ? AND account_id = ?')
      .get(plantId, accountId);
    if (!plant) throw new ApiError(404, 'PLANT_NOT_FOUND', 'Растение не найдено.');
    return plant.species_id;
  }

  function questionRecord(row) {
    return { id: row.request_id, question: row.question, answer: JSON.parse(row.answer) };
  }

  return {
    close() {
      db.close();
    },

    issueCode(email, peer, now) {
      if (!rateAllowed('code', peer, now, 60 * 60_000, 30)) {
        throw new ApiError(429, 'RATE_LIMITED', 'Слишком много запросов кода. Попробуйте позже.');
      }
      return transaction(() => {
        db.prepare('DELETE FROM auth_codes WHERE expires_at <= ?').run(now);
        db.prepare('DELETE FROM sessions WHERE expires_at <= ?').run(now);
        db.prepare('DELETE FROM rate_limits WHERE expires_at <= ?').run(now);
        const code = String(randomInt(1_000_000)).padStart(6, '0');
        const nonce = randomBytes(16).toString('hex');
        const result = db.prepare(`
          INSERT INTO auth_codes (email, code_hash, nonce, expires_at, resend_at)
          VALUES (?, ?, ?, ?, ?)
          ON CONFLICT (email) DO UPDATE SET code_hash = excluded.code_hash, nonce = excluded.nonce,
            expires_at = excluded.expires_at, resend_at = excluded.resend_at, attempts = 0
          WHERE auth_codes.resend_at <= ?
        `).run(email, otpHash(email, nonce, code), nonce, now + config.otpTtlMs, now + OTP_RETRY_MS, now);
        if (!result.changes) {
          throw new ApiError(429, 'CODE_COOLDOWN', 'Подождите минуту перед запросом нового кода.');
        }
        if (!rateAllowed('mail-address', digest(email), now, 3_600_000, 10)
          || !rateAllowed('mail-total', 'all', now, 3_600_000, 600)) {
          throw new ApiError(429, 'RATE_LIMITED', 'Лимит отправки кодов исчерпан. Попробуйте позже.');
        }
        return { code, nonce };
      });
    },

    discardCode(email, nonce) {
      db.prepare('DELETE FROM auth_codes WHERE email = ? AND nonce = ?').run(email, nonce);
    },

    verifyCode(email, code, peer, now) {
      if (!rateAllowed('verify', peer, now, 60 * 60_000, 90)) {
        throw new ApiError(429, 'RATE_LIMITED', 'Слишком много попыток входа. Попробуйте позже.');
      }
      const session = transaction(() => {
        const record = db.prepare(`
          SELECT code_hash, nonce, expires_at, attempts FROM auth_codes WHERE email = ?
        `).get(email);
        if (!record || record.expires_at <= now || record.attempts >= OTP_ATTEMPTS) return null;
        const candidate = Buffer.from(otpHash(email, record.nonce, code), 'hex');
        if (!timingSafeEqual(candidate, Buffer.from(record.code_hash, 'hex'))) {
          db.prepare('UPDATE auth_codes SET attempts = attempts + 1 WHERE email = ?').run(email);
          return null;
        }

        db.prepare('DELETE FROM auth_codes WHERE email = ?').run(email);
        db.prepare(`
          INSERT INTO accounts (id, email, city, time_zone) VALUES (?, ?, ?, ?)
          ON CONFLICT (email) DO NOTHING
        `).run(randomInt(1, 2 ** 48 - 1), email, '', defaultCity.timeZone);
        const { id: accountId } = db.prepare('SELECT id FROM accounts WHERE email = ?').get(email);
        const token = randomBytes(32).toString('base64url');
        db.prepare('INSERT INTO sessions (token_hash, account_id, expires_at) VALUES (?, ?, ?)')
          .run(digest(token), accountId, now + config.sessionTtlMs);
        return { accountId, token };
      });
      if (!session) throw new ApiError(400, 'INVALID_CODE', 'Код неверный или срок его действия истёк.');
      return session;
    },

    authenticate(token, now) {
      return db.prepare('SELECT account_id FROM sessions WHERE token_hash = ? AND expires_at > ?')
        .get(digest(token), now)?.account_id;
    },

    logout(token) {
      db.prepare('DELETE FROM sessions WHERE token_hash = ?').run(digest(token));
    },

    deleteAccount(accountId) {
      transaction(() => {
        const { email } = accountById(accountId);
        db.prepare('DELETE FROM auth_codes WHERE email = ?').run(email);
        db.prepare("DELETE FROM rate_limits WHERE scope IN ('account', 'analyze') AND subject = ?")
          .run(String(accountId));
        db.prepare('DELETE FROM accounts WHERE id = ?').run(accountId);
      });
    },

    limitAccountRequests(accountId, now) {
      if (!rateAllowed('account', String(accountId), now, 60_000, 120)) {
        throw new ApiError(429, 'RATE_LIMITED', 'Слишком много запросов. Попробуйте через минуту.');
      }
    },

    state(accountId, now, localTest) {
      return transaction(() => {
        const account = accountById(accountId);
        const today = dateAt(now, account.time_zone);
        const coldMonths = coldMonthsFor(account);
        const plants = db.prepare(`
          SELECT id, species_id, name, room, created_at, photo_base64
          FROM plants WHERE account_id = ? ORDER BY created_at, id
        `).all(accountId).map((plant) => ({
          id: plant.id,
          speciesId: plant.species_id,
          name: plant.name,
          room: plant.room,
          createdAt: plant.created_at,
          ...(plant.photo_base64 === null ? {} : { photoBase64: plant.photo_base64 }),
        }));
        const tasks = db.prepare(`
          SELECT t.id, t.plant_id, t.type, t.anchor_date, t.interval_override, t.snooze_until, p.species_id
          FROM plants p JOIN tasks t ON t.plant_id = p.id WHERE p.account_id = ?
        `).all(accountId)
          .map((task) => taskSchedule(task, speciesById.get(task.species_id), today, coldMonths))
          .filter(Boolean)
          .sort((a, b) => a.dueDate.localeCompare(b.dueDate) || a.id.localeCompare(b.id));
        return {
          profile: {
            email: account.email,
            city: account.city,
            timeZone: account.time_zone,
            reminderTime: account.reminder_time,
            remindersEnabled: Boolean(account.reminders_enabled),
          },
          plants,
          tasks,
          plan: planFor(account, today, localTest),
          today,
        };
      }, 'DEFERRED');
    },

    updateProfile(accountId, profile) {
      transaction(() => {
        const account = accountById(accountId);
        db.prepare(`
          UPDATE accounts SET city = ?, time_zone = ?, reminder_time = ?, reminders_enabled = ?
          WHERE id = ?
        `).run(
          profile.city ?? account.city,
          profile.timeZone ?? account.time_zone,
          profile.reminderTime ?? account.reminder_time,
          profile.remindersEnabled === undefined ? account.reminders_enabled : Number(profile.remindersEnabled),
          accountId,
        );
      });
    },

    addPlant(accountId, requestId, plant, now, localTest) {
      changeOnce(accountId, requestId, ['plant.add', plant], () => {
        const account = accountById(accountId);
        const today = dateAt(now, account.time_zone);
        const { count } = db.prepare('SELECT count(*) AS count FROM plants WHERE account_id = ?').get(accountId);
        if (!planFor(account, today, localTest).active && count >= FREE_PLANTS) {
          throw new ApiError(409, 'PLANT_LIMIT', 'Бесплатный план позволяет добавить до трёх растений.');
        }
        if (count >= PILOT_MAX_PLANTS) {
          throw new ApiError(409, 'PILOT_LIMIT', 'В пилотной версии можно сохранить до 100 растений.');
        }
        if (plant.photoBase64) {
          const { total } = db.prepare(`
            SELECT coalesce(sum(length(CAST(photo_base64 AS BLOB))), 0) AS total
            FROM plants WHERE account_id = ?
          `).get(accountId);
          if (total + plant.photoBase64.length > PHOTO_BUDGET) {
            throw new ApiError(413, 'PHOTO_STORAGE_LIMIT', 'Достигнут лимит хранения фотографий растений.');
          }
        }

        const plantId = randomUUID();
        db.prepare(`
          INSERT INTO plants (id, account_id, species_id, name, room, created_at, photo_base64)
          VALUES (?, ?, ?, ?, ?, ?, ?)
        `).run(plantId, accountId, plant.speciesId, plant.name, plant.room,
          new Date(now).toISOString(), plant.photoBase64 ?? null);
        const insertTask = db.prepare('INSERT INTO tasks (id, plant_id, type, anchor_date) VALUES (?, ?, ?, ?)');
        for (const type of TASK_TYPES) insertTask.run(randomUUID(), plantId, type, today);
      });
    },

    deletePlant(accountId, plantId) {
      const result = db.prepare('DELETE FROM plants WHERE id = ? AND account_id = ?').run(plantId, accountId);
      if (!result.changes) throw new ApiError(404, 'PLANT_NOT_FOUND', 'Растение не найдено.');
    },

    changeTask(accountId, taskId, action, requestId, now) {
      changeOnce(accountId, requestId, [`task.${action}`, taskId], () => {
        const task = ownedTask(accountId, taskId);
        const account = accountById(accountId);
        const today = dateAt(now, account.time_zone);
        const schedule = taskSchedule(task, speciesById.get(task.species_id), today, coldMonthsFor(account));
        if (!schedule) throw new ApiError(404, 'TASK_NOT_FOUND', 'Задача недоступна в текущем сезоне.');
        if (action === 'complete') {
          db.prepare('UPDATE tasks SET anchor_date = ?, snooze_until = NULL WHERE id = ?').run(today, taskId);
          return;
        }
        const postponed = addDays(schedule.dueDate > today ? schedule.dueDate : today, 1);
        db.prepare('UPDATE tasks SET snooze_until = ? WHERE id = ?').run(postponed, taskId);
      });
    },

    updateInterval(accountId, taskId, intervalDays) {
      transaction(() => {
        ownedTask(accountId, taskId);
        db.prepare('UPDATE tasks SET interval_override = ? WHERE id = ?').run(intervalDays, taskId);
      });
    },

    changeSubscription(accountId, action, now, localTest) {
      transaction(() => {
        const account = accountById(accountId);
        const today = dateAt(now, account.time_zone);
        const plan = planFor(account, today, localTest);
        if (!plan.testMode) {
          throw new ApiError(403, 'TEST_PLAN_DISABLED', 'Тестовый тариф доступен только на локальном сервере.');
        }
        if (action === 'cancel') {
          db.prepare('UPDATE accounts SET auto_renew = 0 WHERE id = ?').run(accountId);
          return;
        }
        const periodEnd = plan.active ? account.period_end : addMonth(today);
        db.prepare('UPDATE accounts SET period_end = ?, auto_renew = 1 WHERE id = ?').run(periodEnd, accountId);
      });
    },

    speciesForAnalysis(accountId, plantId) {
      if (plantId === undefined) return undefined;
      return ownedSpecies(accountId, plantId);
    },

    plantQuestions(accountId, plantId) {
      ownedSpecies(accountId, plantId);
      return db.prepare(`
        SELECT request_id, question, answer FROM plant_questions WHERE plant_id = ?
        ORDER BY rowid DESC LIMIT 25
      `).all(plantId).reverse().map(questionRecord);
    },

    savedQuestion(accountId, plantId, requestId, question) {
      ownedSpecies(accountId, plantId);
      const saved = db.prepare(`
        SELECT request_id, question, answer FROM plant_questions WHERE plant_id = ? AND request_id = ?
      `).get(plantId, requestId);
      if (saved && saved.question !== question) {
        throw new ApiError(409, 'REQUEST_ID_CONFLICT', 'Этот идентификатор запроса уже использован.');
      }
      return saved && questionRecord(saved);
    },

    saveQuestion(accountId, plantId, requestId, question, answer) {
      return transaction(() => {
        ownedSpecies(accountId, plantId);
        const inserted = db.prepare(`
          INSERT INTO plant_questions (plant_id, request_id, question, answer) VALUES (?, ?, ?, ?)
          ON CONFLICT (plant_id, request_id) DO NOTHING
        `).run(plantId, requestId, question, JSON.stringify(answer));
        if (!inserted.changes) return this.savedQuestion(accountId, plantId, requestId, question);
        db.prepare(`
          DELETE FROM plant_questions WHERE plant_id = ? AND rowid < (
            SELECT rowid FROM plant_questions WHERE plant_id = ? ORDER BY rowid DESC LIMIT 1 OFFSET 24
          )
        `).run(plantId, plantId);
        return { id: requestId, question, answer };
      });
    },

    reserveAdvice(accountId, now) {
      transaction(() => {
        const account = accountById(accountId);
        if (!account) throw new ApiError(401, 'SESSION_EXPIRED', 'Войдите в аккаунт снова.');
        if (!rateAllowed('advice', digest(account.email), now, DAY_MS, config.advicePerDay)) {
          throw new ApiError(429, 'ADVICE_LIMIT', 'Дневной лимит вопросов исчерпан. Попробуйте завтра.');
        }
        if (!rateAllowed('advice-total', 'pilot', now, DAY_MS, config.adviceTotalPerDay)) {
          throw new ApiError(429, 'ADVICE_LIMIT', 'Общий лимит вопросов на сегодня исчерпан.');
        }
      });
    },

    reserveAnalysis(accountId, now, localTest) {
      transaction(() => {
        const account = accountById(accountId);
        const active = planFor(account, dateAt(now, account.time_zone), localTest).active;
        const limit = active ? config.analyzePaidPerDay : config.analyzeFreePerDay;
        // Preserve existing daily counters when upgrading from numeric account keys.
        const quotaKey = digest(account.email);
        db.prepare("UPDATE OR IGNORE rate_limits SET subject = ? WHERE scope = 'analyze' AND subject = ?")
          .run(quotaKey, String(accountId));
        if (!rateAllowed('analyze', quotaKey, now, DAY_MS, limit)) {
          throw new ApiError(429, 'ANALYZE_LIMIT', 'Дневной лимит анализа исчерпан. Попробуйте завтра.');
        }
        if (!rateAllowed('analyze-total', 'pilot', now, DAY_MS, config.analyzeTotalPerDay)) {
          throw new ApiError(429, 'VISION_LIMIT', 'Общий лимит анализа на сегодня исчерпан.');
        }
      });
    },
  };
}
