import { readFileSync } from 'node:fs';

export const catalog = JSON.parse(
  readFileSync(new URL('../../shared/catalog.json', import.meta.url), 'utf8'),
);
