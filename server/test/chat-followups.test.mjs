import assert from 'node:assert/strict';
import { test } from 'node:test';
import { answerPlantQuestion } from '../src/advice.mjs';
import { catalog } from '../src/catalog.mjs';

const species = catalog.species.find(s => s.id === 'monstera-deliciosa');
const localOnly = { apiKey: 'fixture', beforeProviderRequest() { assert.fail('Unexpected model request'); } };
const ask = (question, previousQuestions = [], options = localOnly) =>
  answerPlantQuestion({ question, previousQuestions, species, symptoms: catalog.symptoms }, options);
const body = result => result.sections.map(s => s.text).join(' ');

test('mistyped care words use the right local calendar without rewriting the saved question', async () => {
  for (const q of ['Как чясто паливать?', 'как часто полевать монстеру?', 'когда поливть']) {
    assert.match(body(await ask(q)), /раз в 7 дней/u);
  }
  assert.match(body(await ask('Когда подкармлевать?')), /28 дней/u);
  assert.match(body(await ask('Когда перисаживать?')), /раз в год/u);
});

test('short interval and moisture questions inherit only the nearest applicable topic', async () => {
  const prior = ['Как часто паливать?', 'А зимой?'];
  const interval = await ask('раз в неделю норм?', prior);
  assert.match(body(interval), /12 дней/u);
  assert.doesNotMatch(body(interval), /7 дней/u);
  assert.match(body(await ask('а если мокро?', [...prior, 'раз в неделю норм?'])), /пока не поливайте/u);
  assert.match(body(await ask('Ещё влажно', ['Когда поливать?'])), /пока не поливайте/u);
  assert.match(body(await ask('два раза в месяц можно?', ['Когда подкармливать?'])), /28 дней/u);
  assert.equal((await ask('Раз в неделю норм?')).status, 'insufficient');
  assert.equal((await ask('А если мокро?', ['Когда пересаживать?'])).status, 'insufficient');
  assert.equal((await ask('А если мокро?', ['Как часто поливать?', 'Спасибо'])).status, 'insufficient');
  assert.match((await ask('раз в неделю норм?', ['Когда поливать орхидею?'])).message, /открыта карточка/u);
});

test('conflicting moisture descriptions ask about depth, off-topic requests never consume quota', async () => {
  for (const q of ['Сверху сухо, а внутри влажно. Полить сегодня?', 'Земля мокрая и сухая, как часто поливать?']) {
    const clarification = await ask(q);
    assert.equal(clarification.status, 'insufficient');
    assert.match(clarification.message, /глубоко/u);
    assert.deepEqual(clarification.sources, []);
  }
  for (const q of ['Что готовить на ужин?', 'Как сделать швейцарский сыр?', 'Расскажи анекдот']) {
    assert.equal((await ask(q, ['Когда поливать?'])).status, 'off_topic');
  }
  for (const q of ['Кот съел лист, как чясто паливать?', 'Как часто полевать после пересадки?']) {
    assert.equal((await ask(q, [], {})).status, 'insufficient');
  }
});

test('standalone model queries omit earlier conversation, clarification sends only its immediate topic', async () => {
  const history = [];
  const options = {apiKey:'fixture', fetchImpl: async (url, init) => {
    if (url.endsWith('/search')) return Response.json({ results: [] });
    if (url.endsWith('/fetch')) return Response.json({
      title: 'Monstera', content: 'Monstera deliciosa has leaves that develop splits as the plant matures.',
    });
    history.push(JSON.parse(JSON.parse(init.body).messages[1].content).previousQuestions);
    return Response.json({choices:[{finish_reason:'stop',message:{content:'{"status":"insufficient"}'}}]});
  }};
  const question = 'Когда появляются прорези?';
  await ask(question, ['Другая тема'], options);
  await ask('А почему так?', ['Другая тема', question], options);
  await ask('А почему так?', [question, 'Что готовить на ужин?'], options);
  assert.deepEqual(history, [[], [question], []]);
});
