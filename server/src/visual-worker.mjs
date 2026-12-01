import { readFile } from 'node:fs/promises';
import { parentPort, workerData } from 'node:worker_threads';
import { createImageEncoder } from './visual-encoder.mjs';

const index = JSON.parse(await readFile(new URL('../models/visual-index.json', import.meta.url), 'utf8'));
if (index.version !== 1 || !Array.isArray(index.references) || index.references.length === 0) {
  throw new Error('Invalid visual reference index');
}
const encoder = await createImageEncoder(workerData.modelPath, workerData.pythonPath);
const references = index.references.map(({ label, knownId, vectors }) => ({
  label, knownId, vectors: vectors.map((vector) => Float32Array.from(vector, (value) => value / 100_000)),
}));

function rank(vectors) {
  const bySpecies = new Map();
  for (const { label, knownId, vectors: reference } of references) {
    let similarity = 0;
    for (let view = 0; view < vectors.length; view++) {
      for (let index = 0; index < vectors[view].length; index++) {
        similarity += vectors[view][index] * reference[view][index];
      }
    }
    const scores = bySpecies.get(label) ?? { label, knownId, similarities: [] };
    scores.similarities.push(similarity / vectors.length);
    bySpecies.set(label, scores);
  }
  return [...bySpecies.values()].map(({ label, knownId, similarities }) => {
    const nearest = similarities.sort((a, b) => b - a).slice(0, 2);
    return { label, knownId, score: nearest.reduce((sum, value) => sum + value, 0) / nearest.length };
  }).sort((a, b) => b.score - a.score);
}

let queue = Promise.resolve();
parentPort.on('message', ({ id, photos }) => {
  queue = queue.then(async () => {
    try {
      const rankings = [];
      for (const photo of photos) {
        rankings.push(rank(await encoder.encode(Buffer.from(photo, 'base64'))));
      }
      parentPort.postMessage({ id, rankings });
    } catch {
      parentPort.postMessage({ id, rankings: null });
    }
  });
});
