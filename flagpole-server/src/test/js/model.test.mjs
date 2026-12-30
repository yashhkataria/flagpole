import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { test } from 'node:test';
import * as m from '../../main/resources/static/js/model.js';

const STATIC = new URL('../../main/resources/static/', import.meta.url);
const SEED = JSON.parse(readFileSync(new URL('../../../../flags/calc-multiply.json', import.meta.url)));
const sum = (list) => list.reduce((a, b) => a + b, 0);

test('changing one percentage keeps the sum at exactly 100%', () => {
  assert.deepEqual(m.setWeight([20_000, 80_000], 0, 50_000), [50_000, 50_000]);
  assert.deepEqual(m.setWeight([0, 50_000, 50_000], 0, 40_000), [40_000, 30_000, 30_000]);
  assert.deepEqual(m.setWeight([0, 1, 1], 0, 99_999), [99_999, 1, 0]);
  assert.deepEqual(m.setWeight([100_000, 0, 0], 0, 70_000), [70_000, 30_000, 0]);
  assert.deepEqual(m.setWeight([100_000], 0, 5), [100_000]);
  assert.deepEqual(m.setWeight([50_000, 50_000], 1, 1e9), [0, 100_000]);
});

test('no sequence of slider moves ever breaks the sum', () => {
  let seed = 42;
  const random = (n) => (seed = (seed * 48271) % 2147483647) % n;
  for (let round = 0; round < 2000; round++) {
    let weights = Array.from({ length: 2 + random(6) }, (_, i) => (i === 0 ? m.TOTAL : 0));
    for (let move = 0; move < 8; move++) {
      const index = random(weights.length);
      const value = random(m.TOTAL + 1);
      weights = m.setWeight(weights, index, value);
      assert.equal(sum(weights), m.TOTAL);
      assert.equal(weights[index], value);
      assert.ok(weights.every((w) => Number.isInteger(w) && w >= 0));
    }
  }
});

test('percentages read back exactly as they were written', () => {
  for (const w of [0, 1, 999, 20_000, 33_333, 99_999, 100_000]) {
    assert.equal(m.parsePercent(m.percent(w)), w);
  }
  for (const bad of ['', ' ', 'x', '-1', '100.1', 'NaN']) {
    assert.equal(m.parsePercent(bad), null, bad);
  }
});

test('a split starts by serving what was served before', () => {
  assert.deepEqual(m.toRollout({ variation: 'off' }, ['off', 'on']).rollout, [
    { variation: 'off', weight: 100_000 },
    { variation: 'on', weight: 0 },
  ]);
  // The existing order decides who is in which bucket, so it stays.
  const listed = [{ variation: 'on', weight: 100_000 }];
  assert.deepEqual(m.completeRollout(listed, ['off', 'on']), [
    { variation: 'on', weight: 100_000 },
    { variation: 'off', weight: 0 },
  ]);
});

const values = (condition) => m.comparisons(condition).groups.flatMap((g) => g.options.map(([v]) => v));

test('every name can be compared in every way; only the user id is known to be text', () => {
  const c = { attribute: 'city', operator: 'in', values: ['Delhi'] };
  const all = values(c);
  for (const o of m.OPERATORS) {
    assert.ok(all.includes(o.name), o.name);
  }
  for (const attribute of ['location', 'appVersion', 'plan', 'constructor', '']) {
    assert.deepEqual(values({ ...c, attribute }), all, attribute);
    assert.deepEqual(m.withAttribute({ ...c, operator: 'gte', values: ['5'] }, attribute).values, ['5']);
  }
  assert.ok(!values({ ...c, attribute: 'userId' }).some((v) => /gt|lt|semver|within/.test(v)));
  const id = m.withAttribute({ ...c, operator: 'gte', values: ['5'] }, 'userId');
  assert.deepEqual(id, { attribute: 'userId', operator: 'in', values: ['5'] });
});

test('values follow the operator', () => {
  const c = { attribute: 'x', operator: 'in', values: ['ios', 'web'] };
  assert.deepEqual(m.withOperator(c, 'withinRadiusKm').values, ['', '', '10']);
  assert.deepEqual(m.withOperator(c, 'semverGte').values, ['ios']);
  assert.deepEqual(m.withOperator({ ...c, operator: 'gt', values: [''] }, 'in').values, []);
  assert.deepEqual(m.withOperator(m.withOperator(c, 'withinRadiusKm'), 'in').values, []);
});

test('only names the flag already uses are suggested', () => {
  assert.deepEqual(m.usedAttributes([SEED.environments.dev]), [
    { name: 'platform', type: 'text' },
    { name: 'appVersion', type: 'text' },
    { name: 'location', type: 'location' },
  ]);
  const config = structuredClone(SEED.environments.dev);
  config.rules = [
    { id: 'r1', conditions: [{ attribute: 'age', operator: 'in', values: ['18'] }, { attribute: '', operator: 'in', values: [] }], serve: { variation: 'on' } },
    { id: 'r2', conditions: [{ attribute: 'age', operator: 'gte', values: ['18'] }, { attribute: 'userId', operator: 'in', values: ['a'] }], serve: { rollout: [], bucketBy: 'teamId' } },
  ];
  assert.deepEqual(m.usedAttributes([config, null]), [{ name: 'age', type: 'number' }, { name: 'teamId', type: 'text' }]);
  assert.equal(m.newRule([], 'on').conditions[0].attribute, '');
});

test('"is not" is part of the comparison', () => {
  const c = { attribute: 'platform', operator: 'in', values: ['ios'] };
  assert.equal(m.comparisons(c).own, 'in');
  const not = m.withComparison(c, '!in');
  assert.deepEqual(not, { ...c, negate: true });
  assert.equal(m.comparisons(not).own, '!in');
  assert.deepEqual(m.withComparison(not, 'in'), c);
  // Saved by hand in JSON: shown as it is, not silently changed.
  const odd = { attribute: 'age', operator: 'gte', values: ['18'], negate: true };
  assert.deepEqual(m.comparisons(odd).groups[0].options, [['!gte', 'not ≥ (number)']]);
});

test('operators are the ones the server knows', () => {
  const java = readFileSync(
    new URL(
      '../../../../flagpole-core/src/main/java/io/github/yashhkataria/flagpole/core/operator/Operator.java',
      import.meta.url,
    ),
    'utf8',
  );
  const known = [...java.matchAll(/^ {2}[A-Z_]+\("(\w+)", Family/gm)].map((x) => x[1]);
  assert.deepEqual(m.OPERATORS.map((o) => o.name), known);
});

test('lists: one value per line, moving, new rule ids', () => {
  assert.deepEqual(m.linesToValues('Delhi\r\n\n delhi \nDELHI\nDehli\nDelhi\nNew Delhi'), [
    'Delhi',
    ' delhi ', // kept as typed: values belong to the app
    'DELHI',
    'Dehli',
    'New Delhi',
  ]);
  assert.deepEqual(m.moved([1, 2, 3], 2, -1), [1, 3, 2]);
  assert.deepEqual(m.moved([1, 2, 3], 0, -1), [1, 2, 3]);
  assert.equal(m.newRule([{ id: 'rule-2' }], 'on').id, 'rule-3');
});

test('equal configurations compare equal however they are written', () => {
  const config = SEED.environments.dev;
  assert.ok(m.isConfigShaped(config));
  const other = structuredClone(config);
  other.targets.off = [];
  other.rules[0].conditions[0].negate = false;
  other.rules[1].description = config.rules[1].description;
  assert.ok(m.sameConfig(config, other));
  assert.ok(m.sameConfig({ ...config, targets: { a: ['x'], b: ['y'] } }, { ...config, targets: { b: ['y'], a: ['x'] } }));
  other.rules.reverse();
  assert.ok(!m.sameConfig(config, other), 'the order of rules matters');
  assert.equal(m.tidy({ ...config, enabld: true }).enabld, true, 'typos reach the server');
});

test('two edits of one version are combined, and clashes are named', () => {
  const base = SEED.environments.dev;
  const mine = structuredClone(base);
  mine.targets.on.push('meera');
  const killed = { ...structuredClone(base), enabled: false, fallthrough: { variation: 'on' } };
  const both = m.merge(base, mine, killed);
  assert.deepEqual(both.clashes, []);
  assert.equal(both.config.enabled, false, 'my save must not undo their kill switch');
  assert.deepEqual(both.config.fallthrough, { variation: 'on' });
  assert.deepEqual(both.config.targets.on, ['yash', 'meera']);

  const theirs = structuredClone(base);
  theirs.targets.on = ['priya'];
  const clash = m.merge(base, mine, theirs);
  assert.deepEqual(clash.clashes, ['the named users']);
  assert.deepEqual(clash.config.targets.on, ['yash', 'meera']);
  assert.deepEqual(m.merge(base, mine, mine).clashes, [], 'the same change twice');
  assert.equal(m.merge(base, { ...mine, typo: 1 }, base).config.typo, 1);

  const settings = { description: 'a', variations: [1, 2] };
  assert.deepEqual(m.mergeSettings(settings, { ...settings, variations: [1, 3] }, { ...settings, description: 'b' }), {
    result: { description: 'b', variations: [1, 3] },
    clashes: [],
  });
});

test('JSON the editor cannot show is recognised', () => {
  const good = SEED.environments.dev;
  for (const bad of [
    null,
    [],
    {},
    { ...good, rules: {} },
    { ...good, rules: [null] },
    { ...good, targets: { on: 'yash' } },
    { ...good, targets: null, rules: null, fallthrough: null },
    { ...good, fallthrough: { rollout: [{ variation: 'on' }] } },
    { ...good, rules: [{ id: 'a1', conditions: [{ attribute: 'x' }], serve: { variation: 'on' } }] },
  ]) {
    assert.equal(m.isConfigShaped(bad), false, JSON.stringify(bad));
    assert.equal(m.tidy(bad), bad);
  }
});

test('an error lands on the closest field on screen', () => {
  const fields = ['rules[1]', 'rules[1].serve', 'rules[10]', 'fallthrough', 'targets.on'];
  assert.equal(m.nearestField('rules[1].serve.rollout[0].weight', fields), 'rules[1].serve');
  assert.equal(m.nearestField('rules[10].id', fields), 'rules[10]');
  assert.equal(m.nearestField('rules[1].conditions[0]', fields), 'rules[1]');
  assert.equal(m.nearestField('targets.on[3]', fields), 'targets.on');
  assert.equal(m.nearestField('targets.only', fields), null);
  assert.equal(m.nearestField('', fields), null);
});

test('addresses survive a round trip', () => {
  for (const r of [
    { project: 'my-shop', env: 'dev', flag: null, tab: null },
    { project: 'a b/c', env: 'prod', flag: 'x', tab: 'history' },
  ]) {
    assert.deepEqual(m.parseRoute(m.route(r.project, r.env, r.flag, r.tab)), r);
  }
  assert.equal(m.parseRoute('#/p/dev/f/nonsense').tab, 'targeting');
  assert.deepEqual(m.parseRoute('#/%E0%A4%A'), { project: null, env: null, flag: null, tab: null });
});

test('the code snippet escapes text values', () => {
  const environments = { dev: { config: SEED.environments.dev } };
  const flag = { key: 'theme', type: 'string', variations: [{ key: 'a', value: 'say "hi"' }], environments };
  const code = m.snippet(flag, 'p1', 'dev', 'http://x');
  assert.match(code, /\.attribute\("platform", "…"\)\n {4}\.attribute\("appVersion", "…"\)/);
  assert.match(code, /\.attribute\("location", latitude, longitude\)\.build\(\);/);
  assert.match(m.snippet(flag, 'p1', 'dev', 'http://x'), /stringVariation\("theme", user, "say \\"hi\\""\)/);
});

test('every module loads, and none puts text into the page as HTML', async () => {
  for (const file of readdirSync(new URL('js/', STATIC))) {
    const url = new URL(`js/${file}`, STATIC);
    const source = readFileSync(url, 'utf8');
    assert.doesNotMatch(source, /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\(/, file);
    if (file !== 'app.js') {
      await import(url);
    }
  }
});
