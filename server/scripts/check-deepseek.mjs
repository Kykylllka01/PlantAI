import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { analyze } from '../src/vision.mjs';
import { catalog } from '../src/catalog.mjs';
import { loadConfig } from '../src/config.mjs';
import { createVisualRecognizer } from '../src/visual-recognition.mjs';

const { vision } = loadConfig();
const recognizer = vision.visualModelPath &&
  createVisualRecognizer(resolve(vision.visualModelPath), vision.visualPythonPath);
const manifest = process.argv[2] ? pathToFileURL(resolve(process.argv[2])) : null;
const parallel = Number(process.argv[3] ?? 1);
if ((!vision.apiKey?.trim() && !recognizer) || !manifest || !Number.isInteger(parallel) || parallel < 1 || parallel > 4) {
    console.error('Укажите модель распознавания, манифест тестовых фото и число параллельных запросов от 1 до 4.');
    process.exit(2);
}

const cases = JSON.parse(await readFile(manifest, 'utf8'));
if (!Array.isArray(cases) || cases.length === 0) {
    throw new Error('Манифест должен содержать тестовые случаи.');
}
async function check(entry) {
    const started = Date.now();
    let remoteCalls = 0;
    let visualChecked = false;
    try {
        const imageBase64 = (await readFile(new URL(entry.image, manifest))).toString('base64');
        const extraImageBase64 = entry.extraImage
            ? (await readFile(new URL(entry.extraImage, manifest))).toString('base64')
            : undefined;
        const result = await analyze({
            kind: entry.kind,
            imageBase64,
            extraImageBase64,
            answers: entry.answers ?? [],
            speciesId: entry.speciesId
        }, { catalog, ...vision, visualRecognizer: recognizer && (async (photos) => {
            const evidence = await recognizer.score(photos);
            visualChecked = Boolean(evidence);
            return evidence;
        }), fetchImpl: (url, init) => {
            remoteCalls++;
            return fetch(url, init);
        } });
        const validStatus = entry.expectedStatuses.includes(result.status);
        const ids = result.candidateIds ?? result.symptomIds ?? [];
        const matchesExpectedId = entry.kind === 'identify'
            ? ids[0] === entry.expectedId
            : ids.includes(entry.expectedId);
        const validId = result.status !== 'result' || entry.expectedId == null || matchesExpectedId;
        const validSet = entry.allowedIds == null || ids.every((id) => entry.allowedIds.includes(id));
        return {
            name: entry.name, status: result.status, ids,
            passed: validStatus && validId && validSet, remoteCalls, visualChecked, durationMs: Date.now() - started
        };
    } catch (error) {
        return { name: entry.name, passed: false, code: error.code ?? 'FAILED',
            remoteCalls, visualChecked, durationMs: Date.now() - started };
    }
}

const results = [];
for (let offset = 0; offset < cases.length; offset += parallel) {
    const batch = await Promise.all(cases.slice(offset, offset + parallel).map(check));
    for (const result of batch) console.log(JSON.stringify(result));
    results.push(...batch);
}
recognizer?.close();

const known = results.filter((_, index) =>
    cases[index].kind === 'identify' && typeof cases[index].expectedId === 'string');
const outside = results.filter((_, index) =>
    cases[index].kind === 'identify' && cases[index].expectedId == null &&
    !cases[index].expectedStatuses.includes('result'));
const accepted = known.filter(({ status }) => status === 'result').length;
const correct = results.filter((result, index) =>
    typeof cases[index].expectedId === 'string' && cases[index].kind === 'identify' &&
    result.ids?.[0] === cases[index].expectedId).length;
const passed = results.filter((result) => result.passed).length;
const durations = results.map(({ durationMs }) => durationMs).toSorted((a, b) => a - b);
console.log(JSON.stringify({
    passed, total: cases.length, firstChoice: { correct, total: known.length },
    extraCandidates: known.filter(({ ids }) => ids?.length > 1).length,
    knownRejected: known.filter(({ status }) => status === 'unknown' || status === 'clarify').length,
    knownWrong: accepted - correct,
    outside: { falseMatches: outside.filter(({ status }) => status === 'result').length, total: outside.length },
    remoteCalls: results.reduce((sum, result) => sum + result.remoteCalls, 0),
    visualChecks: results.filter((result) => result.visualChecked).length,
    errors: results.filter((result) => result.code).length,
    medianMs: durations[Math.floor(durations.length / 2)],
}));
process.exitCode = passed === cases.length ? 0 : 1;
