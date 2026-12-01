import { Worker } from 'node:worker_threads';

const minimumSimilarity = 0.75;
const minimumGap = 0.018;
const remoteAgreementBand = 0.018;
const outsideGap = 0.025;
const workerBudgetMs = 35_000;

export function createVisualRecognizer(modelPath, pythonPath) {
  const pending = new Map();
  let nextId = 0;
  let worker;
  let stopped = false;
  let retryAfter = 0;

  function finish(id, rankings) {
    const request = pending.get(id);
    if (!request) return;
    clearTimeout(request.timer);
    pending.delete(id);
    request.resolve(rankings);
  }

  function release(instance) {
    if (worker !== instance) return;
    worker = undefined;
    for (const id of pending.keys()) finish(id, null);
    if (instance) void instance.terminate().catch(() => {});
  }

  function close() {
    if (stopped) return;
    stopped = true;
    release(worker);
  }

  function recognizer() {
    if (!worker) {
      worker = new Worker(new URL('./visual-worker.mjs', import.meta.url), {
        workerData: { modelPath, pythonPath },
        execArgv: [],
      });
      const instance = worker;
      instance.on('message', ({ id, rankings }) => finish(id, rankings));
      const failed = () => {
        if (worker === instance) close();
      };
      instance.on('error', failed);
      instance.on('exit', failed);
      instance.unref();
    }
    return worker;
  }

  return {
    score(photos) {
      if (stopped || Date.now() < retryAfter) return Promise.resolve(null);
      return new Promise((resolve) => {
        const id = nextId++;
        const timer = setTimeout(() => {
          retryAfter = Date.now() + 2000;
          release(worker);
        }, workerBudgetMs);
        pending.set(id, { resolve, timer });
        try {
          recognizer().postMessage({ id, photos });
        } catch {
          close();
        }
      });
    },
    close,
  };
}

function isStrong(ranking) {
  const [first, second] = ranking;
  if (!first || !second || first.score < minimumSimilarity || first.score - second.score < minimumGap) return false;
  const bestOutside = first.knownId && ranking.find(({ knownId }) => !knownId);
  return !bestOutside || first.score - bestOutside.score >= outsideGap;
}

export function assessVisualRankings(rankings) {
  if (!rankings?.length || rankings.some((ranking) => ranking.length < 2)) return null;
  const [first, second] = rankings;
  if (!second) return { ranked: first, confident: isStrong(first) };
  if (isStrong(first) && isStrong(second) && first[0].label !== second[0].label) return { conflict: true };

  const secondScores = new Map(second.map(({ label, score }) => [label, score]));
  const ranked = first.map((match) => ({
    ...match, score: (match.score + (secondScores.get(match.label) ?? 0)) / 2,
  })).sort((a, b) => b.score - a.score);
  return { ranked, confident: isStrong(ranked) };
}

export function supportsRemoteCandidate(ranked, candidateId) {
  const candidate = ranked.find((entry) => entry.knownId === candidateId);
  const bestOutside = ranked.find((entry) => !entry.knownId);
  return Boolean(candidate && candidate.score >= minimumSimilarity
    && ranked[0].score - candidate.score <= remoteAgreementBand
    && (!bestOutside || candidate.score - bestOutside.score >= outsideGap));
}
