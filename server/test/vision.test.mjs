import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import sharp from 'sharp';
import { catalog as shippedCatalog } from '../src/catalog.mjs';
import { analyze } from '../src/vision.mjs';

const catalog = {
  species: [
    {
      id: 'monstera',
      name: 'Монстера',
      latinName: 'Monstera deliciosa',
      identificationHint: 'У взрослых листьев заметны прорези.',
    },
    { id: 'ficus', name: 'Фикус', latinName: 'Ficus elastica', aliases: ['Rubber fig'] },
  ],
  symptoms: [{
    id: 'leaf-spots',
    title: 'Пятна на листьях',
    steps: ['Совет из каталога'],
    source: 'https://example.test/plants',
  }],
};

async function makeJpeg(width, height, orientation) {
  const photo = sharp({ create: { width, height, channels: 3, background: '#2b653a' } });
  if (orientation) photo.withMetadata({ orientation });
  return photo.jpeg().toBuffer();
}

const photo = await makeJpeg(100, 80);
const identify = { kind: 'identify', imageBase64: photo.toString('base64') };
const diagnose = { ...identify, kind: 'diagnose' };

function completion(result, { finishReason = 'stop' } = {}) {
  return Response.json({
    choices: [{ finish_reason: finishReason, message: { content: JSON.stringify(result) } }],
  });
}

function options(fetchImpl, overrides = {}) {
  return { catalog, apiKey: 'fake-test-key', fetchImpl, ...overrides };
}

function hasError(status, code) {
  return (error) => {
    assert.equal(error.status, status);
    assert.equal(error.code, code);
    assert.match(error.message, /[а-яё]/iu);
    assert.equal(error.cause, undefined);
    return true;
  };
}

test('the shipped knowledge base has distinct, sourced entries for recognition and care', async () => {
  for (const entries of [shippedCatalog.species, shippedCatalog.symptoms]) {
    assert.ok(entries.length > 0);
    assert.equal(new Set(entries.map(({ id }) => id)).size, entries.length);
    for (const { id, source } of entries) {
      assert.match(id, /^[a-z0-9-]+$/);
      assert.equal(new URL(source).protocol, 'https:');
    }
  }
  for (const species of shippedCatalog.species) {
    assert.ok(species.identificationHint?.trim(), species.id);
    assert.match(species.latinName, /^[A-Z][a-z]+(?: (?:× )?(?:[a-zA-Z-]+|var\.|subsp\.))*$/);
    assert.ok(['flowering', 'foliage', 'trailing', 'large', 'succulent', 'fern', 'citrus'].includes(species.category));
    assert.ok(species.recognition === undefined || species.recognition === 'manual');
    assert.match(species.photo, /^photos\/[a-z0-9-]+\.jpg$/);
    const photo = await readFile(new URL(`../../shared/${species.photo}`, import.meta.url));
    assert.equal(photo.subarray(0, 3).toString('hex'), 'ffd8ff', species.id);
    for (const topic of ['water', 'light', 'feed', 'repot', 'winter']) {
      assert.ok(species.care?.[topic]?.trim(), `${species.id} is missing ${topic}`);
    }
    for (const interval of ['waterDays', 'winterWaterDays', 'feedDays', 'repotDays']) {
      assert.ok(Number.isInteger(species.schedule?.[interval]) && species.schedule[interval] > 0,
        `${species.id} has an invalid ${interval}`);
    }
    assert.ok(Number.isInteger(species.schedule?.winterFeedDays) && species.schedule.winterFeedDays >= 0);
  }
  for (const symptom of shippedCatalog.symptoms) {
    assert.ok(symptom.steps?.length && symptom.steps.every((step) => step.trim()), symptom.id);
  }
});

test('the visual reference index covers the catalog and keeps lookalikes outside it', async () => {
  const { references } = JSON.parse(await readFile(new URL('../models/visual-index.json', import.meta.url), 'utf8'));
  const supported = shippedCatalog.species.filter(({ recognition }) => recognition !== 'manual');
  const catalogIds = new Set(supported.map(({ id }) => id));
  const catalogTaxa = new Set(supported.map(({ latinName }) => latinName.toLowerCase()));
  assert.deepEqual(new Set(references.map(({ knownId }) => knownId).filter(Boolean)), catalogIds);
  assert.equal(new Set(references.map(({ source }) => source)).size, references.length);
  assert.ok(references.some(({ knownId }) => knownId === null));
  for (const { label, knownId, vectors } of references) {
    assert.ok(knownId ? label === knownId : label.startsWith('outside:'));
    if (!knownId) assert.ok(!catalogTaxa.has(label.slice('outside:'.length).toLowerCase()), label);
    assert.equal(vectors.length, 2);
    for (const vector of vectors) {
      assert.equal(vector.length, 768);
      assert.ok(vector.every((value) => Number.isInteger(value) && Math.abs(value) <= 100_000));
    }
  }
});

test('identifies from a photo and sends a rotated, resized, metadata-free sRGB JPEG', async () => {
  const original = await makeJpeg(1800, 900, 6);
  let request;
  const result = await analyze({ ...identify, imageBase64: original.toString('base64') },
    options(async (url, init) => {
      request = { url, init };
      return completion({ status: 'result', candidateIds: ['monstera', 'ficus'] });
    }));

  assert.deepEqual(result, { status: 'result', candidateIds: ['monstera', 'ficus'] });
  assert.equal(request.url, 'https://api.deepseek.com/chat/completions');
  assert.equal(request.init.method, 'POST');
  assert.equal(request.init.redirect, 'error');
  const headers = new Headers(request.init.headers);
  assert.equal(headers.get('authorization'), 'Bearer fake-test-key');
  assert.match(headers.get('content-type'), /^application\/json\b/);
  assert.ok(request.init.signal instanceof AbortSignal);

  const body = JSON.parse(request.init.body);
  assert.equal(body.model, 'deepseek-flash');
  assert.deepEqual(body.response_format, { type: 'json_object' });
  const [text, image] = body.messages.find(({ role }) => role === 'user').content;
  assert.match(text.text, /Monstera deliciosa/);
  assert.match(text.text, /"identificationHint":"У взрослых листьев заметны прорези\."/);
  assert.match(text.text, /"id":"ficus","name":"Фикус","latinName":"Ficus elastica","aliases":\["Rubber fig"\]/);
  assert.equal(image.type, 'image_url');
  const match = /^data:image\/jpeg;base64,(.+)$/.exec(image.image_url.url);
  assert.ok(match);
  const metadata = await sharp(Buffer.from(match[1], 'base64')).metadata();
  assert.equal(metadata.format, 'jpeg');
  assert.equal(metadata.space, 'srgb');
  assert.equal(metadata.width, 768);
  assert.equal(metadata.height, 1536);
  assert.equal(metadata.orientation, undefined);
  assert.equal(metadata.exif, undefined);
  assert.equal(metadata.icc, undefined);
});

test('returns a symptom result from a single photo without questionnaire answers or species', async () => {
  const result = await analyze(diagnose, options(async () =>
    completion({ status: 'result', symptomIds: ['leaf-spots'] })));
  assert.deepEqual(result, { status: 'result', symptomIds: ['leaf-spots'] });
});

test('asks for a closer photo when the only symptoms are nonspecific and there is no context', async () => {
  const observed = { status: 'result', symptomIds: ['yellow-leaves', 'wilting'] };
  const opts = options(async () => completion(observed), {
    catalog: { ...catalog, symptoms: [
      { id: 'yellow-leaves', title: 'Листья желтеют' },
      { id: 'wilting', title: 'Растение вянет' }
    ] },
  });
  assert.deepEqual(await analyze(diagnose, opts), {
    status: 'clarify',
    question: 'Можете прислать крупное фото повреждённого участка листа?',
  });
  assert.deepEqual(await analyze({ ...diagnose, answers: ['Симптомы появились после перестановки.'] }, opts), observed);
  assert.deepEqual(await analyze({ ...diagnose, extraImageBase64: diagnose.imageBase64 }, opts), observed);
});

test('sends the optional second photo and context without treatment steps or sources', async () => {
  const answers = { watering: 'Раз в неделю', newPlant: false };
  const result = await analyze({
    ...diagnose,
    speciesId: 'monstera',
    extraImageBase64: `data:image/jpeg;base64,${photo.toString('base64')}`,
    answers,
  }, options(async (_url, init) => {
    const request = JSON.parse(init.body);
    const content = request.messages.find(({ role }) => role === 'user').content;
    assert.equal(request.model, 'deepseek-v4-flash-vision-exp');
    assert.deepEqual(content.slice(1).map(({ type }) => type), ['image_url', 'image_url']);
    assert.match(content[0].text, /Монстера/);
    assert.match(content[0].text, /"identificationHint":"У взрослых листьев заметны прорези\."/);
    assert.match(content[0].text, /Раз в неделю/);
    assert.match(content[0].text, /Пятна на листьях/);
    assert.doesNotMatch(init.body, /Совет из каталога|example\.test|fake-test-key/);
    return completion({ status: 'clarify', questionId: 'leaf-closeup' });
  }, { model: 'deepseek-v4-flash-vision-exp' }));
  assert.deepEqual(result, { status: 'clarify', question: 'Можете прислать крупное фото повреждённого участка листа?' });
});

test('returns unknown for an inconclusive photo', async () => {
  assert.deepEqual(await analyze(identify, options(async () => completion({ status: 'unknown' }))),
    { status: 'unknown' });
});

test('returns unknown without contacting the provider when the relevant catalog is empty', async () => {
  let calls = 0;
  const result = await analyze(diagnose, options(async () => {
    calls++;
    return completion({ status: 'unknown' });
  }, { catalog: { ...catalog, symptoms: [] } }));
  assert.deepEqual(result, { status: 'unknown' });
  assert.equal(calls, 0);
});

test('reserves quota only after local validation and before contacting the provider', async () => {
  const events = [];
  const opts = options(async () => {
    events.push('fetch');
    return completion({ status: 'unknown' });
  }, { beforeProviderRequest() { events.push('reserve'); } });
  await assert.rejects(analyze({ ...identify, imageBase64: '' }, opts), hasError(400, 'INVALID_IMAGE'));
  await analyze(identify, { ...opts, catalog: { ...catalog, species: [] } });
  assert.deepEqual(events, []);
  await analyze(identify, opts);
  assert.deepEqual(events, ['reserve', 'fetch']);
  await assert.rejects(analyze(identify, { ...opts, beforeProviderRequest() { throw new Error('limit'); } }), /limit/);
  assert.deepEqual(events, ['reserve', 'fetch']);
});

const rank = (knownId, score, label = knownId) => ({ knownId, label, score });

test('a clear reference match works without the cloud and uses one request from the quota', async () => {
  const events = [];
  const result = await analyze(identify, options(async () => assert.fail('cloud should be skipped'), {
    apiKey: undefined,
    beforeProviderRequest() { events.push('reserve'); },
    visualRecognizer(photos) {
      events.push('compare');
      assert.equal(photos.length, 1);
      return [[rank('monstera', .85), rank('ficus', .74)]];
    },
  }));
  assert.deepEqual(result, { status: 'result', candidateIds: ['monstera'] });
  assert.deepEqual(events, ['reserve', 'compare']);
});

test('a clear similar species outside the catalog is not displayed as a supported species', async () => {
  const result = await analyze(identify, options(async () => assert.fail('cloud should be skipped'), {
    visualRecognizer: () => [[rank(null, .88, 'outside'), rank('monstera', .76)]],
  }));
  assert.deepEqual(result, { status: 'unknown', reason: 'outside-catalog' });
});

test('a close outside lookalike blocks a direct catalog match and a remote guess', async () => {
  const result = await analyze(identify, options(async () => assert.fail('cloud has no supported candidate'), {
    visualRecognizer: () => [[rank('monstera', .842), rank(null, .82, 'outside'), rank('ficus', .76)]],
  }));
  assert.equal(result.status, 'clarify');
});

test('two clearly different plants in one request produce a request for a photo of the same plant', async () => {
  const result = await analyze({ ...identify, extraImageBase64: identify.imageBase64 },
    options(async () => assert.fail('cloud should be skipped'), {
      visualRecognizer: () => [
        [rank('monstera', .88), rank('ficus', .76)],
        [rank('ficus', .91), rank('monstera', .76)],
      ],
    }));
  assert.equal(result.status, 'clarify');
  assert.match(result.question, /разные растения/);
});

test('a cloud candidate for a close local result must agree with the reference matches', async () => {
  const visualRecognizer = () => [[rank('monstera', .82), rank('ficus', .81), rank(null, .77, 'outside')]];
  assert.deepEqual(await analyze(identify, options(async () =>
    completion({ status: 'result', candidateIds: ['ficus'] }), { visualRecognizer })),
  { status: 'result', candidateIds: ['ficus'] });
  const result = await analyze(identify, options(async () =>
    completion({ status: 'result', candidateIds: ['ficus'] }), {
    visualRecognizer: () => [[rank(null, .83, 'outside'), rank('ficus', .82), rank('monstera', .75)]],
  }));
  assert.equal(result.status, 'clarify');
  assert.deepEqual(await analyze(identify, options(async () =>
    completion({ status: 'result', candidateIds: ['ficus'] }), { visualRecognizer: () => null })),
  { status: 'result', candidateIds: ['ficus'] });
});

test('a visual candidate list constrains the prompt and omits manual catalog entries', async () => {
  const fullCatalog = { ...catalog, species: [...catalog.species,
    { id: 'ivy', name: 'Плющ', latinName: 'Hedera helix' },
    { id: 'rose', name: 'Роза', latinName: 'Rosa', recognition: 'manual' },
  ] };
  const result = await analyze(identify, options(async (_url, { body }) => {
    const prompt = JSON.parse(body).messages[1].content[0].text;
    assert.match(prompt, /"id":"monstera"/);
    assert.match(prompt, /"id":"ficus"/);
    assert.doesNotMatch(prompt, /"id":"(?:ivy|rose)"/);
    return completion({ status: 'result', candidateIds: ['ivy'] });
  }, { catalog: fullCatalog, visualRecognizer: () => [[
    rank('monstera', .829), rank('ficus', .82), rank('rose', .817), rank('ivy', .74),
  ]] }));
  assert.equal(result.status, 'clarify');
});

test('rejects invalid images before calling the provider', async () => {
  const unexpectedFetch = async () => assert.fail('provider must not be called');
  for (const imageBase64 of ['', '???', 'Zm9v', '/9j/4AAQ', identify.imageBase64 + '\n']) {
    await assert.rejects(analyze({ ...identify, imageBase64 }, options(unexpectedFetch)),
      hasError(400, 'INVALID_IMAGE'));
  }
  await assert.rejects(analyze({ ...identify, extraImageBase64: '???' }, options(unexpectedFetch)),
    hasError(400, 'INVALID_IMAGE'));
  await assert.rejects(analyze({ ...identify, imageBase64: 'A'.repeat(12 * 1024 * 1024) }, options(unexpectedFetch)),
    hasError(413, 'IMAGE_TOO_LARGE'));
  await assert.rejects(analyze({ ...identify, imageBase64: (await makeJpeg(10001, 16)).toString('base64') },
    options(unexpectedFetch)), hasError(413, 'IMAGE_TOO_LARGE'));
  await assert.rejects(analyze({ ...identify, imageBase64: (await makeJpeg(8000, 7000)).toString('base64') },
    options(unexpectedFetch)), hasError(413, 'IMAGE_TOO_LARGE'));
});

test('rejects bad request data and a missing API key before calling the provider', async () => {
  const unexpectedFetch = async () => assert.fail('provider must not be called');
  await assert.rejects(analyze({ ...identify, kind: 'other' }, options(unexpectedFetch)),
    hasError(400, 'INVALID_KIND'));
  await assert.rejects(analyze({ ...diagnose, speciesId: 'missing' }, options(unexpectedFetch)),
    hasError(400, 'INVALID_SPECIES'));
  await assert.rejects(analyze({ ...diagnose, answers: { note: 'x'.repeat(3000) } }, options(unexpectedFetch)),
    hasError(400, 'INVALID_ANSWERS'));
  await assert.rejects(analyze(identify, options(unexpectedFetch, { apiKey: '  ' })),
    hasError(503, 'VISION_UNAVAILABLE'));
  await assert.rejects(analyze(identify, options(unexpectedFetch, { model: 'gpt-4o-mini' })),
    hasError(503, 'VISION_UNAVAILABLE'));
});

test('rejects invented IDs, invalid states, and free text from the provider', async () => {
  const malformed = [
    null,
    { status: 'success', candidateIds: ['monstera'] },
    { status: 'result', candidateIds: [] },
    { status: 'result', candidateIds: ['monstera', 'made-up'] },
    { status: 'result', candidateIds: ['ficus', 'ficus'] },
    { status: 'result', candidateIds: 'monstera' },
    { status: 'result', symptomIds: ['leaf-spots'] },
    { status: 'result', candidateIds: ['ficus'], treatment: 'непроверенный совет' },
    { status: 'clarify', question: 'Попробуйте средство?' },
    { status: 'clarify', questionId: 'leaf-closeup' },
    { status: 'unknown', candidateIds: ['monstera'] },
  ];
  for (const result of malformed) {
    await assert.rejects(analyze(identify, options(async () => completion(result))),
      hasError(502, 'VISION_INVALID_RESPONSE'));
  }
  await assert.rejects(analyze(diagnose, options(async () =>
    completion({ status: 'result', symptomIds: ['invented'] }))), hasError(502, 'VISION_INVALID_RESPONSE'));
  await assert.rejects(analyze(identify, options(async () =>
    completion({ status: 'unknown' }, { finishReason: 'length' }))), hasError(502, 'VISION_INVALID_RESPONSE'));
  await assert.rejects(analyze(identify, options(async () => new Response('not JSON'))),
    hasError(502, 'VISION_INVALID_RESPONSE'));
  const fencedJson = Response.json({
    choices: [{ finish_reason: 'stop', message: { content: '```json\n{"status":"unknown"}\n```' } }],
  });
  await assert.rejects(analyze(identify, options(async () => fencedJson)),
    hasError(502, 'VISION_INVALID_RESPONSE'));
});

test('maps upstream failures to safe Russian errors', async () => {
  for (const [upstreamStatus, status, code] of [
    [401, 502, 'VISION_UPSTREAM_ERROR'],
    [429, 503, 'VISION_UNAVAILABLE'],
    [504, 504, 'VISION_TIMEOUT'],
  ]) {
    await assert.rejects(analyze(identify, options(async () => new Response('private details', {
      status: upstreamStatus,
    }))), hasError(status, code));
  }
  await assert.rejects(analyze(identify, options(async () => { throw new Error('private details'); })),
    hasError(502, 'VISION_UPSTREAM_ERROR'));
});

test('aborts stalled fetch and stalled response body on the same deadline', async () => {
  for (const stall of ['fetch', 'body']) {
    let signal;
    const never = new Promise(() => {});
    await assert.rejects(analyze(identify, options(async (_url, init) => {
      signal = init.signal;
      return stall === 'fetch' ? never : new Response(new ReadableStream({
        start(controller) {
          signal.addEventListener('abort', () => controller.error(signal.reason), { once: true });
        },
      }));
    }, { timeoutMs: 30 })), hasError(504, 'VISION_TIMEOUT'));
    assert.equal(signal.aborted, true);
  }
});
