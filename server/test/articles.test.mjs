import { test } from 'node:test';
import assert from 'node:assert/strict';
import { localizeRecord, russianTitle, isRussianPage } from '../src/articles.mjs';
import { answerPlantQuestion } from '../src/advice.mjs';
import { catalog } from '../src/catalog.mjs';

const species = catalog.species.find(s => s.id === 'monstera-deliciosa');
const russian = 'https://www.greeninfo.ru/indoor_plants/monstera_deliciosa.html';
const english = 'https://extension.umd.edu/resource/yellowing-leaves-indoor-plants';

test('legacy history gets localized labels and only the cited paragraphs without rewriting stored links', () => {
  const item = { id:'legacy', answer: {
    status:'answered',
    sections: [
      {text:'Осмотрите листья [1].',citations:[1]},
      {text:'Проверьте грунт.',citations:[2]},
    ],
    sources:[
      { number:1, title:'Yellowing Leaves on Indoor Plants', url:english },
      { number:2, title:'Monstera deliciosa', url:russian },
    ],
  } };
  const saved = structuredClone(item);
  const [a,b] = localizeRecord(item, species).answer.sources;
  assert.equal(a.titleRu, 'Почему желтеют листья комнатных растений');
  assert.equal(a.publisher,'Мэрилендский университет');
  assert.equal(a.summaryRu,'Осмотрите листья.');
  assert.equal(b.summaryRu,'Проверьте грунт.');
  assert.equal(a.language,'en');
  assert.equal(b.language,'ru');
  assert.deepEqual(item,saved);
});

test('Russian editorial pages are prioritized over equally relevant English evidence and links remain bound to quotes', async () => {
  const quoteRu = 'Проверяйте влажность верхнего слоя почвы перед очередным поливом растения.';
  const quoteEn = 'Check the top of the soil and let it dry before watering the plant again.';
  const fetchImpl = async (url, opts) => {
    const body = JSON.parse(opts.body);
    if (url.endsWith('search')) {
      assert.match(body.query,/Монстера/);
      return Response.json({results:[
        {title:'English',url:english,content:quoteEn},
        {title:'Spoof',url:'https://greeninfo.ru.fake.test/indoor_plants/x',content:quoteRu},
        {title:'Монстера деликатесная',url:russian,content:quoteRu},
      ]});
    }
    if (url.endsWith('fetch')) return Response.json({title:'Watering your Monstera',content:quoteEn});
    const context = JSON.parse(body.messages[1].content);
    if (context.sources) {
      assert.equal(context.sources[0].title,'Монстера деликатесная');
      assert.ok(!context.sources.some(s=>s.title==='Spoof'));
    }
    const result = context.sections
      ? { approved:[0], titlesRu:{S2:'Как поливать монстеру', S3:'https://bad.test'} }
      : {status:'answered',sections:[{text:'Перед поливом проверьте состояние верхнего слоя грунта.',
        support:[{source:'S1',quote:quoteRu},{source:'S2',quote:quoteEn}]}]};
    return Response.json({choices:[{finish_reason:'stop',message:{content:JSON.stringify(result)}}]});
  };
  const answer = await answerPlantQuestion({ species, question:'Как поливать?' },{ apiKey:'fixture', fetchImpl });
  const result = localizeRecord({ answer },species).answer;
  assert.deepEqual(result.sources.map(s=>s.url),[russian,species.source]);
  assert.equal(result.sources[1].titleRu,'Как поливать монстеру');
  assert.equal(result.sources[0].language,'ru');
  assert.equal(result.sources[1].language,'en');
  assert.deepEqual(result.sections[0].citations,[1,2]);
});

test('article labels reject links, and user forums are not accepted as Russian editorial sources', () => {
  assert.equal(russianTitle('Перейти на https://example.com'),'');
  assert.equal(isRussianPage(new URL('https://www.greeninfo.ru/indoor_plants/forum/1')),false);
  assert.equal(isRussianPage(new URL('https://www.greeninfo.ru/other')),false);
  assert.equal(isRussianPage(new URL('https://botsad-spb.com/ru/oranzherei/')),true);
});

test('all catalog cards use a publisher label and keep the original language for Russian summaries', async () => {
  for (const plant of catalog.species) {
    const answer = await answerPlantQuestion({species:plant, question:'Как поливать?'});
    const info = localizeRecord({answer},plant).answer.sources[0];
    assert.equal(info.url,plant.source);
    assert.equal(info.language,'en');
    assert.match(info.publisher,/[а-я]/u);
    assert.ok(info.summaryRu.length);
  }
});
