import assert from 'node:assert/strict';
import { test } from 'node:test';
import { answerPlantQuestion } from '../src/advice.mjs';

const source = 'https://plants.ces.ncsu.edu/plants/monstera-deliciosa/';
const evidence = 'Allow the top two inches of the potting mix to dry before watering the plant again.';
const input = {
  species: { latinName: 'Monstera deliciosa', name: 'Монстера', source, care: {} },
  question: 'А зимой?',
  previousQuestions: ['Как понять, что пора поливать?'],
};

function provider(result, calls, approved = [0]) {
  return async (url, options) => {
    const path = new URL(url).pathname;
    assert.equal(new URL(url).origin, 'https://api.deepseek.com');
    assert.equal(options.redirect, 'error');
    const request = JSON.parse(options.body);
    calls.push(path);
    if (path === '/v1/tools/search') {
      assert.match(request.query, /Monstera deliciosa.*winter.*watering/i);
      assert.equal(request.need_content, true);
      return Response.json({ results: [
        { url: 'https://plants.ces.ncsu.edu.evil.test/monstera', title: 'Неизвестный сайт', content: evidence },
        { url: 'javascript:alert(1)', title: 'Недопустимая ссылка', content: evidence },
      ] });
    }
    if (path === '/v1/tools/fetch') {
      assert.equal(request.url, source);
      return Response.json({ title: 'NC State Extension', content: evidence });
    }
    const context = JSON.parse(request.messages[1].content);
    assert.equal(request.model, 'deepseek-flash');
    assert.deepEqual(context.previousQuestions, input.previousQuestions);
    if (context.sections) {
      assert.deepEqual(context.sections[0].quotes, [evidence]);
      return Response.json({ choices: [
        { finish_reason: 'stop', message: { content: JSON.stringify({ approved }) } },
      ] });
    }
    assert.deepEqual(context.sources, [{ id: 'S1', title: 'NC State Extension', text: evidence }]);
    return Response.json({ choices: [{ finish_reason: 'stop', message: { content: JSON.stringify(result) } }] });
  };
}

test('plant advice searches for the plant and follow-up topic, and returns only verified citation URLs', async () => {
  const calls = [];
  const text = 'Проверьте верхние пять сантиметров субстрата перед поливом.';
  const fetchImpl = provider({
    status: 'answered',
    sections: [{ text, support: [{ source: 'S1', quote: evidence }] }],
  }, calls);
  const result = await answerPlantQuestion(input, { apiKey: 'fixture', fetchImpl });
  assert.deepEqual(calls, ['/v1/tools/search', '/v1/tools/fetch', '/chat/completions', '/chat/completions']);
  assert.deepEqual(result, {
    status: 'answered', sections: [{ text, citations: [1] }],
    sources: [{ number: 1, title: 'NC State Extension', url: source }],
  });
});

test('a real quote alone does not publish an unsupported recommendation', async () => {
  const fetchImpl = provider({
    status: 'answered',
    sections: [{ text: 'Поливайте монстеру строго каждый день.', support: [{ source: 'S1', quote: evidence }] }],
  }, [], []);
  const result = await answerPlantQuestion(input, { apiKey: 'fixture', fetchImpl });
  assert.equal(result.status, 'insufficient');
  assert.deepEqual(result.sources, []);
});

test('invented evidence, unverified source IDs and model-written web links never become advice', async () => {
  for (const [sourceId, quote, text] of [
    ['S1', 'This supposed quotation does not occur inside the source page.', 'Поливайте монстеру строго каждый день.'],
    ['S2', evidence, 'Поливайте монстеру строго каждый день.'],
    ['S1', evidence, 'Подробнее можно прочитать на https://evil.test/.'],
    ['S1', evidence, 'По источнику S1, поливайте после просыхания грунта.'],
  ]) {
    const fetchImpl = provider({ status: 'answered', sections: [{ text, support: [{ source: sourceId, quote }] }] }, []);
    const result = await answerPlantQuestion(input, { apiKey: 'fixture', fetchImpl });
    assert.equal(result.status, 'insufficient');
    assert.deepEqual(result.sources, []);
    assert.deepEqual(result.sections, []);
  }
});

test('failed search surfaces a retryable error even when the catalog page is available', async () => {
  const fetchImpl = async (url) => new URL(url).pathname === '/v1/tools/search'
    ? new Response(null, { status: 503 })
    : Response.json({ title: 'NC State Extension', content: evidence });
  await assert.rejects(() => answerPlantQuestion(input, { apiKey: 'fixture', fetchImpl }), {
    code: 'ADVICE_UNAVAILABLE',
  });
});
