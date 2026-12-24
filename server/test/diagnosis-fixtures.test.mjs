import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import sharp from 'sharp';
import { catalog } from '../src/catalog.mjs';
import { analyze } from '../src/vision.mjs';
import { diagnosisSummary, scoreVisionCase } from '../scripts/vision-metrics.mjs';

const manifest = new URL('../fixtures/vision-cases.json', import.meta.url);
const cases = JSON.parse(await readFile(manifest, 'utf8')).filter(entry => entry.kind === 'diagnose');
const readImage = path => readFile(new URL(path, manifest), 'base64');
const response = result => Response.json({
  choices: [{finish_reason:'stop', message:{content:JSON.stringify(result)}}],
});

// Real JPEG input, simulated provider. These tests measure the photo pipeline, not clinical accuracy.
test('diagnostic fixtures send only resized photos and care context, without private profile data', async () => {
  for (const entry of cases) {
    let request;
    const result = await analyze({
      kind: entry.kind, speciesId: entry.speciesId, answers: entry.answers,
      imageBase64: await readImage(entry.image),
      email: 'PRIVATE_MARKER@example.test', note: 'PRIVATE_MARKER', plantId: 'PRIVATE_MARKER',
    }, {
      catalog, apiKey: 'fixture', fetchImpl: async (_url, init) => {
        request = JSON.parse(init.body);
        return response({ status: 'unknown' });
      },
    });
    assert.equal(result.status, 'unknown');
    assert.doesNotMatch(JSON.stringify(request), /PRIVATE_MARKER/u);
    const [context, photo] = request.messages.find(m => m.role === 'user').content;
    for (const answer of entry.answers ?? []) assert.ok(context.text.includes(answer));
    if (entry.speciesId) assert.ok(context.text.includes(entry.speciesId));
    const meta = await sharp(Buffer.from(photo.image_url.url.split(',')[1], 'base64')).metadata();
    assert.equal(meta.format, 'jpeg');
    assert.ok(Math.max(meta.width, meta.height) <= 1536);
    assert.ok(!meta.exif && !meta.xmp && !meta.iptc);
  }
});

test('unclear symptom on blurred fixture requests detail, a second photo can resolve it', async () => {
  const input = {kind: 'diagnose', imageBase64: await readImage('blurred-plant.jpg')};
  const options = {
    catalog, apiKey: 'fixture', fetchImpl: async (_url, init) => {
      const { content } = JSON.parse(init.body).messages.find(m => m.role === 'user');
      return content.filter(c => c.type === 'image_url').length === 2
        ? response({ status: 'unknown' })
        : response({ status: 'result', symptomIds: ['yellow-leaves'] });
    },
  };
  const clarification = await analyze(input, options);
  assert.equal(clarification.status, 'clarify');
  assert.match(clarification.question, /крупное фото/u);
  const extraImageBase64 = await readImage('../../shared/photos/monstera-deliciosa.jpg');
  assert.deepEqual(await analyze({...input, extraImageBase64}, options), {status:'unknown'});
});

test('diagnosis report separates accepted clarifications, positive photos, follow-ups and controls', () => {
  const single = cases.find(c => c.expectedId === 'webbing' && !c.answers);
  const detail = cases.find(c => c.expectedId === 'webbing' && c.answers);
  const control = cases.find(c => c.image === 'variegated-ficus.jpg');
  const identify = {kind:'identify', expectedId:'ficus-elastica', expectedStatuses:['result']};
  const rows = [single, detail, control, identify];
  const results = [
    scoreVisionCase(single, {status:'clarify'}),
    scoreVisionCase(detail, {status:'result', symptomIds:['webbing']}),
    scoreVisionCase(control, {status:'result', symptomIds:['yellow-leaves']}),
    scoreVisionCase(identify, {status:'result', candidateIds:['ficus-elastica']}),
  ];
  assert.deepEqual(diagnosisSummary(rows, results), {
    total: 3, passed: 2, clarifications: 1, errors: 0, distinctPositiveImages: 1,
    photoOnly: {correct:0, total:1}, withContext: {correct:1, total:1},
    controls: {falseMatches:1, total:1},
  });
  const wrong = scoreVisionCase(single, {status:'result', symptomIds:['webbing', 'fungus-gnats']});
  assert.equal(wrong.passed, false);
  const failed = diagnosisSummary([single, detail], [wrong, {code:'TIMEOUT', passed:false}]);
  assert.equal(failed.errors, 1);
  assert.equal(failed.photoOnly.correct, 0);
  assert.equal(failed.withContext.correct, 0);
});
