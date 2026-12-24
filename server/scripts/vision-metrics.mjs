// A requested clarification may satisfy the UI contract without identifying a symptom.
export function scoreVisionCase(entry, result) {
  const ids = result.candidateIds ?? result.symptomIds ?? [];
  const matchesExpected = entry.kind === 'identify'
    ? ids[0] === entry.expectedId
    : ids.includes(entry.expectedId);
  const passed = entry.expectedStatuses.includes(result.status) &&
    (result.status !== 'result' || entry.expectedId == null || matchesExpected) &&
    (entry.allowedIds == null || ids.every(id => entry.allowedIds.includes(id)));
  return { kind: entry.kind, name: entry.name, status: result.status, ids, passed };
}

export function diagnosisSummary(cases, results) {
  const diagnostic = cases.map((entry, i) => ({ entry, result: results[i] }))
    .filter(({entry}) => entry.kind === 'diagnose');
  const known = diagnostic.filter(({entry}) => typeof entry.expectedId === 'string');
  const controls = diagnostic.filter(({entry}) =>
    entry.expectedId == null && !entry.expectedStatuses.includes('result'));
  const hasContext = ({entry}) => Boolean(entry.extraImage || Object.keys(entry.answers ?? {}).length);
  const photoOnly = known.filter(pair => !hasContext(pair));
  const withContext = known.filter(hasContext);
  const detected = rows => ({
    correct: rows.filter(({result}) => result.status === 'result' && result.passed).length,
    total: rows.length,
  });
  return {
    total: diagnostic.length,
    passed: diagnostic.filter(({result}) => result.passed).length,
    clarifications: diagnostic.filter(({result}) => result.status === 'clarify').length,
    errors: diagnostic.filter(({result}) => result.code).length,
    distinctPositiveImages: new Set(known.map(({entry}) => entry.image)).size,
    photoOnly: detected(photoOnly),
    withContext: detected(withContext),
    controls: {
      falseMatches: controls.filter(({result}) => result.status === 'result').length,
      total: controls.length,
    },
  };
}
