import { createHash, randomUUID } from 'node:crypto';
import { createWriteStream } from 'node:fs';
import { mkdir, rename, rm } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';
import { Readable, Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { fileURLToPath } from 'node:url';
import { verifyWeights, visualModel } from '../src/visual-encoder.mjs';

const file = process.argv[2] ? resolve(process.argv[2])
  : fileURLToPath(new URL('../../.plantai-local/' + visualModel.fileName, import.meta.url));

try {
  await verifyWeights(file);
  console.log(`Модель уже проверена и готова к работе. ${file}`);
} catch (error) {
  if (error.code !== 'ENOENT') throw error;
  await mkdir(dirname(file), { recursive: true });
  const partial = `${file}.${randomUUID()}.partial`;
  const signal = AbortSignal.timeout(240_000);
  const response = await fetch(visualModel.url, { signal });
  if (!response.ok || !response.body) throw new Error(`Модель недоступна (HTTP ${response.status})`);
  const digest = createHash('sha256');
  let bytes = 0;
  try {
    await pipeline(Readable.fromWeb(response.body), new Transform({
      transform(chunk, _encoding, callback) {
        bytes += chunk.length;
        if (bytes > visualModel.bytes) return callback(new Error('Получен файл неожиданного размера'));
        digest.update(chunk);
        callback(null, chunk);
      },
    }), createWriteStream(partial, { flags: 'wx' }), { signal });
    if (bytes !== visualModel.bytes || digest.digest('hex') !== visualModel.sha256) {
      throw new Error('Контрольная сумма модели не совпала');
    }
    await rename(partial, file);
    console.log(`Модель проверена и готова к работе. ${file}`);
  } finally {
    await rm(partial, { force: true });
  }
}
