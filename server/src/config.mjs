import { randomBytes } from 'node:crypto';
import { isIP } from 'node:net';
import { fileURLToPath } from 'node:url';

const defaultDbPath = fileURLToPath(new URL('../data/plantai.sqlite', import.meta.url));
const defaultDevDbPath = fileURLToPath(new URL('../data/plantai-dev.sqlite', import.meta.url));

export function isLoopback(address) {
  if (typeof address !== 'string') return false;
  const ip = address.replace(/^::ffff:/i, '');
  return ip === '::1' || (isIP(ip) === 4 && ip.startsWith('127.'));
}

function integer(value, fallback, name, min, max) {
  if (value === undefined || value === '') return fallback;
  const number = Number(value);
  if (!/^\d+$/.test(value) || !Number.isSafeInteger(number) || number < min || number > max) {
    throw new Error(`${name} должен быть целым числом от ${min} до ${max}.`);
  }
  return number;
}

export function loadConfig(env = process.env) {
  const trustedProxy = env.PLANTAI_TRUSTED_PROXY_IP;
  if (trustedProxy && !isIP(trustedProxy)) throw new Error('PLANTAI_TRUSTED_PROXY_IP должен быть IP-адресом.');
  const smtpUser = env.PLANTAI_SMTP_USER ?? env.SMTP_USER;
  const smtpPass = env.PLANTAI_SMTP_PASS ?? env.SMTP_PASS;
  const smtpPort = integer(env.PLANTAI_SMTP_PORT ?? env.SMTP_PORT, 587, 'SMTP_PORT', 1, 65535);
  const smtpSecure = env.PLANTAI_SMTP_SECURE ?? env.SMTP_SECURE;

  const config = {
    host: env.PLANTAI_HOST || env.HOST || '127.0.0.1',
    port: integer(env.PLANTAI_PORT ?? env.PORT, 8787, 'PLANTAI_PORT', 0, 65535),
    dbPath: env.PLANTAI_DB_PATH || env.PLANTAI_DB || (env.PLANTAI_DEV_OTP === '1' ? defaultDevDbPath : defaultDbPath),
    devOtp: env.PLANTAI_DEV_OTP === '1',
    trustedProxy,
    otpSecret: env.PLANTAI_OTP_SECRET || randomBytes(32),
    otpTtlMs: 10 * 60_000,
    sessionTtlMs: 30 * 24 * 60 * 60_000,
    smtp: {
      host: env.PLANTAI_SMTP_HOST ?? env.SMTP_HOST,
      port: smtpPort,
      secure: smtpSecure === undefined ? smtpPort === 465 : /^(1|true)$/i.test(smtpSecure),
      user: smtpUser,
      pass: smtpPass,
      from: env.PLANTAI_SMTP_FROM ?? env.SMTP_FROM ?? smtpUser,
    },
    advice: {
      apiKey: env.DEEPSEEK_API_KEY || env.PLANTAI_VISION_API_KEY,
      model: env.PLANTAI_ADVICE_MODEL || env.DEEPSEEK_MODEL || 'deepseek-flash',
    },
    vision: {
      apiKey: env.PLANTAI_VISION_API_KEY || env.DEEPSEEK_API_KEY,
      model: env.PLANTAI_VISION_MODEL || env.DEEPSEEK_MODEL || 'deepseek-flash',
      visualModelPath: env.PLANTAI_VISUAL_MODEL_PATH?.trim() || undefined,
      visualPythonPath: env.PLANTAI_VISUAL_PYTHON?.trim() || undefined,
      timeoutMs: integer(env.PLANTAI_VISION_TIMEOUT_MS, 20_000, 'PLANTAI_VISION_TIMEOUT_MS', 100, 120_000),
    },
    analyzeFreePerDay: integer(env.PLANTAI_ANALYZE_FREE_PER_DAY, 5, 'PLANTAI_ANALYZE_FREE_PER_DAY', 1, 1000),
    analyzePaidPerDay: integer(env.PLANTAI_ANALYZE_PAID_PER_DAY, 30, 'PLANTAI_ANALYZE_PAID_PER_DAY', 1, 1000),
    analyzeTotalPerDay: integer(env.PLANTAI_ANALYZE_TOTAL_PER_DAY, 400, 'PLANTAI_ANALYZE_TOTAL_PER_DAY', 1, 10000),
    advicePerDay: integer(env.PLANTAI_ADVICE_PER_DAY, 12, 'PLANTAI_ADVICE_PER_DAY', 1, 1000),
    adviceTotalPerDay: integer(env.PLANTAI_ADVICE_TOTAL_PER_DAY, 180, 'PLANTAI_ADVICE_TOTAL_PER_DAY', 1, 10000),
  };
  if (env.NODE_ENV === 'production') {
    if (config.devOtp) throw new Error('Отключите PLANTAI_DEV_OTP на сервере выпуска.');
    if (!env.PLANTAI_OTP_SECRET || Buffer.byteLength(env.PLANTAI_OTP_SECRET) < 32) {
      throw new Error('Задайте постоянный PLANTAI_OTP_SECRET длиной от 32 байт.');
    }
    if (!config.smtp.host || !config.smtp.from || Boolean(config.smtp.user) !== Boolean(config.smtp.pass)) {
      throw new Error('Настройте SMTP для доставки кодов входа.');
    }
    if (!config.vision.apiKey?.trim()) throw new Error('Задайте ключ сервиса анализа фото.');
  }
  return config;
}
