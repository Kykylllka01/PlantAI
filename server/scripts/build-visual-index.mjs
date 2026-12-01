import { randomUUID } from 'node:crypto';
import { readFile, rename, rm, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { catalog } from '../src/catalog.mjs';
import { createImageEncoder, visualModel } from '../src/visual-encoder.mjs';

const fixtures = new URL('../fixtures/recognition/', import.meta.url);
const modelPath = process.argv[2] ? resolve(process.argv[2])
  : fileURLToPath(new URL('../../.plantai-local/' + visualModel.fileName, import.meta.url));
const manifests = ['references.json', 'references-extra.json', 'references-neighbors.json',
  'references-catalog-050.json', 'references-near-050.json', 'references-lookalikes-051.json'];
const selected = (await Promise.all(manifests.map(async (name) =>
  JSON.parse(await readFile(new URL(name, fixtures), 'utf8'))))).flat();
const taxonAliases = JSON.parse(await readFile(new URL('catalog-taxa-050.json', fixtures), 'utf8'));
const normalize = (taxon) => taxon.toLowerCase().replace(/\s*×\s*/g, ' ').replace(/\s+/g, ' ').trim();
const speciesById = new Map(catalog.species.map((species) => [species.id, species]));
const speciesByLatin = new Map(catalog.species.flatMap((species) =>
  [species.latinName, ...(taxonAliases[species.id] ?? [])].map((taxon) => [normalize(taxon), species])));
const entries = [
  ...selected.map(({ image, expectedId, name }) => {
    const taxon = name.split(' · ')[0];
    const species = speciesById.get(expectedId) ?? speciesByLatin.get(normalize(taxon));
    const knownId = species?.recognition === 'manual' ? null : species?.id ?? null;
    return { label: knownId ?? `outside:${species?.latinName ?? taxon}`, knownId, source: image };
  }),
  ...catalog.species.map(({ id, latinName, photo, recognition }) => recognition === 'manual'
    ? { label: `outside:${latinName}`, knownId: null, source: `../../../shared/${photo}` }
    : { label: id, knownId: id, source: `../../../shared/${photo}` }),
];
const encoder = await createImageEncoder(modelPath, process.env.PLANTAI_VISUAL_PYTHON);
try {
  const references = [];
  for (const [index, reference] of entries.entries()) {
    const image = await readFile(new URL(reference.source, fixtures));
    const vectors = (await encoder.encode(image)).map((vector) =>
      Array.from(vector, (value) => Math.round(value * 100_000)));
    references.push({ ...reference, vectors });
    if ((index + 1) % 12 === 0) console.log(`Готово ${index + 1} из ${entries.length}`);
  }
  const indexFile = new URL('../models/visual-index.json', import.meta.url);
  const temporary = new URL(`../models/visual-index.${randomUUID()}.tmp`, import.meta.url);
  try {
    await writeFile(temporary, JSON.stringify({ version: 1, references }) + '\n');
    await rename(temporary, indexFile);
  } finally {
    await rm(temporary, { force: true });
  }
  console.log(`В индекс записано ${references.length} эталонов.`);
} finally {
  await encoder.close();
}
