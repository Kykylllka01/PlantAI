import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import sharp from 'sharp';

export const visualModel = {
  bytes: 306_927_209,
  sha256: 'c95ddf2d2b5cf6ab18ac34fc341aea1f841235a19100a08323546f83eab26a04',
  url: 'https://huggingface.co/fushanbobfan/bioclip2-vitl14-image-onnx/resolve/main/bioclip2_vitl14_image_int8.onnx',
  fileName: 'bioclip2-image-int8.onnx',
};
const defaultPython = process.platform === 'win32'
  ? fileURLToPath(new URL('../../.plantai-local/recognition-python/Scripts/python.exe', import.meta.url))
  : 'python3';
export const embeddingSize = 768;
const size = 224;
const views = ['cover', 'contain'];
const mean = [0.48145466, 0.4578275, 0.40821073];
const std = [0.26862954, 0.26130258, 0.27577711];

export async function verifyWeights(file) {
  if ((await stat(file)).size !== visualModel.bytes) throw new Error('Incorrect model size');
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  if (hash.digest('hex') !== visualModel.sha256) {
    throw new Error('Incorrect model checksum');
  }
}

export async function createImageEncoder(file, pythonPath = defaultPython) {
  await verifyWeights(file);
  const program = fileURLToPath(new URL('../scripts/visual-native.py', import.meta.url));
  const env = Object.fromEntries(Object.entries(process.env).filter(([name]) =>
    /^(path|systemroot|windir|temp|tmp|home|lang|localappdata)$/i.test(name)));
  const processHandle = spawn(pythonPath, ['-I', program, file], {
    stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true, env,
  });
  processHandle.stdin.on('error', () => {});
  const replies = createInterface({ input: processHandle.stdout })[Symbol.asyncIterator]();
  const close = () => processHandle.stdin.end();
  try {
    await once(processHandle, 'spawn');
    if ((await replies.next()).value !== 'READY') throw new Error('Visual encoder did not start');
  } catch (error) {
    close();
    throw error;
  }
  processHandle.on('error', () => {});

  return {
    async encode(image) {
      const pixelsPerView = size * size;
      const input = new Float32Array(views.length * 3 * pixelsPerView);
      for (const [view, fit] of views.entries()) {
        const rgb = await sharp(image)
          .autoOrient().resize(size, size, {
            fit, position: 'centre', kernel: 'cubic', background: { r: 123, g: 117, b: 104 },
          }).removeAlpha().toColourspace('srgb').raw().toBuffer();
        for (let channel = 0; channel < 3; channel++) {
          const plane = (3 * view + channel) * pixelsPerView;
          for (let pixel = 0; pixel < pixelsPerView; pixel++) {
            input[plane + pixel] = (rgb[pixel * 3 + channel] / 255 - mean[channel]) / std[channel];
          }
        }
      }

      const request = Buffer.from(input.buffer).toString('base64') + '\n';
      await new Promise((resolve, reject) => {
        processHandle.stdin.write(request, (error) => error ? reject(error) : resolve());
      });
      const reply = (await replies.next()).value;
      if (typeof reply !== 'string') throw new Error('Visual encoder stopped');
      const embedding = Buffer.from(reply, 'base64');
      if (embedding.length !== views.length * embeddingSize * Float32Array.BYTES_PER_ELEMENT) {
        throw new Error('Invalid image embedding');
      }
      return views.map((_, view) => {
        const vector = Float32Array.from({ length: embeddingSize }, (_, index) =>
          embedding.readFloatLE((view * embeddingSize + index) * Float32Array.BYTES_PER_ELEMENT));
        const norm = Math.hypot(...vector);
        if (!Number.isFinite(norm) || norm <= 0) {
          throw new Error('Invalid image embedding');
        }
        return Float32Array.from(vector, (value) => value / norm);
      });
    },
    close,
  };
}
