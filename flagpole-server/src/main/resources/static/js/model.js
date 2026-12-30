// The dashboard's logic without the page: rollout percentages, rule edits,
// comparing configurations, finding where an error belongs. No DOM, no network,
// so Node can test it (flagpole-server/src/test/js).

/** Weights are thousandths of a percent and sum to this (design section 3). */
export const TOTAL = 100_000;

export const KEY_PATTERN = '[a-z0-9][a-z0-9\\-]{1,63}';
export const KEY_HINT = '2 to 64 characters: a-z, 0-9 and -, starting with a letter or number';

/**
 * `values`: how many values the operator takes ("many", "one" or "circle": lat, lon, km).
 * `not`: its opposite in words; the comparisons have none, because < is the opposite of ≥.
 */
export const OPERATORS = [
  { name: 'in', group: 'Any value', label: 'is one of', not: 'is not one of', values: 'many' },
  { name: 'startsWith', group: 'Text', label: 'starts with', not: 'doesn’t start with', values: 'many' },
  { name: 'endsWith', group: 'Text', label: 'ends with', not: 'doesn’t end with', values: 'many' },
  { name: 'contains', group: 'Text', label: 'contains', not: 'doesn’t contain', values: 'many' },
  { name: 'lt', group: 'Number', label: '< (number)', values: 'one' },
  { name: 'lte', group: 'Number', label: '≤ (number)', values: 'one' },
  { name: 'gt', group: 'Number', label: '> (number)', values: 'one' },
  { name: 'gte', group: 'Number', label: '≥ (number)', values: 'one' },
  { name: 'semverEq', group: 'Version', label: '= (version)', values: 'one' },
  { name: 'semverLt', group: 'Version', label: '< (version)', values: 'one' },
  { name: 'semverLte', group: 'Version', label: '≤ (version)', values: 'one' },
  { name: 'semverGt', group: 'Version', label: '> (version)', values: 'one' },
  { name: 'semverGte', group: 'Version', label: '≥ (version)', values: 'one' },
  { name: 'withinRadiusKm', group: 'Location', label: 'is within', not: 'is not within', values: 'circle' },
];

/**
 * The only attribute name FlagPole knows. All others belong to the app that
 * sends them, so any comparison may be right for them.
 */
export const USER_ID = 'userId';

function fits(attribute, o) {
  return attribute !== USER_ID || ['Any value', 'Text'].includes(o.group);
}

/**
 * The attributes these configurations use, with the kind of value they are
 * compared as: `[{name, type}]`. Offering the names again avoids typos.
 */
export function usedAttributes(configs) {
  const types = new Map();
  for (const config of configs.filter(isConfigShaped)) {
    for (const rule of config.rules ?? []) {
      for (const c of rule.conditions) {
        const type = { Number: 'number', Location: 'location' }[operator(c.operator).group] ?? 'text';
        if (c.attribute && c.attribute !== USER_ID && (types.get(c.attribute) ?? 'text') === 'text') {
          types.set(c.attribute, type);
        }
      }
    }
    for (const { bucketBy } of [...(config.rules ?? []).map((r) => r.serve), config.fallthrough]) {
      if (bucketBy && bucketBy !== USER_ID && !types.has(bucketBy)) {
        types.set(bucketBy, 'text');
      }
    }
  }
  return [...types].map(([name, type]) => ({ name, type }));
}

export function operator(name) {
  return OPERATORS.find((o) => o.name === name) ?? { name, label: name, values: 'many' };
}

/**
 * The comparisons to choose from, by kind: `[{group, options: [[value, label]]}]`;
 * `!in` means "not in". The condition's own is always there, even if it doesn't
 * fit the attribute.
 */
export function comparisons(condition) {
  const own = (condition.negate ? '!' : '') + condition.operator;
  const groups = Object.entries(Object.groupBy(
    OPERATORS.filter((o) => fits(condition.attribute, o)),
    (o) => o.group,
  )).map(([group, list]) => ({
    group,
    options: list.flatMap((o) => (o.not ? [[o.name, o.label], [`!${o.name}`, o.not]] : [[o.name, o.label]])),
  }));
  if (!groups.some((g) => g.options.some(([value]) => value === own))) {
    const o = operator(condition.operator);
    const label = condition.negate ? (o.not ?? `not ${o.label}`) : o.label;
    groups.unshift({ group: 'Saved', options: [[own, label]] });
  }
  return { own, groups };
}

/** Applies a value from {@link comparisons}. */
export function withComparison(condition, value) {
  const { negate, ...rest } = withOperator(condition, value.replace(/^!/, ''));
  return value.startsWith('!') ? { ...rest, negate: true } : rest;
}

/** Changes a condition's attribute; an operator that can't match it is replaced. */
export function withAttribute(condition, attribute) {
  const next = { ...condition, attribute };
  return fits(attribute, operator(condition.operator)) ? next : withOperator(next, 'in');
}

/** Changes a condition's operator, keeping the values that still make sense. */
export function withOperator(condition, name) {
  const before = operator(condition.operator).values;
  const now = operator(name).values;
  let values = condition.values;
  if (before !== now) {
    const filled = before === 'circle' || now === 'circle' ? [] : values.filter((v) => v !== '');
    values = { many: filled, one: [filled[0] ?? ''], circle: ['', '', '10'] }[now];
  }
  return { ...condition, operator: name, values };
}

// ---------------------------------------------------------------- lists

/**
 * One value per line, exactly as typed: values belong to the app, so spaces and
 * capitals are kept. Only empty lines and exact repeats are dropped.
 */
export function linesToValues(text) {
  return [...new Set(text.split(/\r?\n/).filter((line) => line !== ''))];
}

/** A copy with element `index` moved by `delta`; unchanged at the ends. */
export function moved(list, index, delta) {
  const to = index + delta;
  if (to < 0 || to >= list.length) {
    return list;
  }
  const copy = [...list];
  copy.splice(to, 0, ...copy.splice(index, 1));
  return copy;
}

export function newRule(rules, variation) {
  const taken = new Set(rules.map((r) => r.id));
  let n = rules.length + 1;
  while (taken.has(`rule-${n}`)) {
    n++;
  }
  return {
    id: `rule-${n}`,
    conditions: [{ attribute: '', operator: 'in', values: [] }],
    serve: { variation },
  };
}

// ------------------------------------------------------------- rollouts

/**
 * Sets one weight and shares the rest between the others in their old
 * proportions, so the sum stays exactly 100%.
 */
export function setWeight(weights, index, value) {
  if (weights.length === 1) {
    return [TOTAL];
  }
  const chosen = Math.min(TOTAL, Math.max(0, Math.round(value)));
  const rest = TOTAL - chosen;
  const others = weights.reduce((sum, w, i) => (i === index ? sum : sum + w), 0);
  const firstOther = index === 0 ? 1 : 0;
  const exact = weights.map((w, i) => {
    if (i === index) return chosen;
    if (others === 0) return i === firstOther ? rest : 0;
    return (w * rest) / others;
  });
  const next = exact.map(Math.floor);
  let missing = TOTAL - next.reduce((a, b) => a + b, 0);
  // Rounding down lost a few thousandths: give them to those that lost most.
  const byLoss = exact
    .map((e, i) => ({ i, loss: e - next[i] }))
    .filter((x) => x.i !== index)
    .sort((a, b) => b.loss - a.loss || a.i - b.i);
  for (let k = 0; missing > 0; k++, missing--) {
    next[byLoss[k % byLoss.length].i]++;
  }
  return next;
}

/** 20000 → "20", 33333 → "33.333". */
export function percent(weight) {
  return String(weight / 1000);
}

/** "33.333" → 33333; null if it isn't a number from 0 to 100. */
export function parsePercent(text) {
  const n = Number(text);
  return String(text).trim() !== '' && n >= 0 && n <= 100 ? Math.round(n * 1000) : null;
}

/**
 * The rollout with every variation listed. Those it left out are added at the
 * end with 0%: the order of the others decides who is in which bucket.
 */
export function completeRollout(rollout, variationKeys) {
  const listed = new Set(rollout.map((w) => w.variation));
  return [
    ...rollout,
    ...variationKeys.filter((k) => !listed.has(k)).map((variation) => ({ variation, weight: 0 })),
  ];
}

/** Turns "serve one variation" into a split that starts out serving the same. */
export function toRollout(serve, variationKeys) {
  return {
    rollout: variationKeys.map((variation) => ({
      variation,
      weight: variation === serve.variation ? TOTAL : 0,
    })),
  };
}

// ------------------------------------------------------- configurations

/** Whether the editor can show this; the JSON tab lets people type anything. */
export function isConfigShaped(c) {
  const object = (v) => typeof v === 'object' && v !== null && !Array.isArray(v);
  const text = (v) => typeof v === 'string';
  const texts = (v) => Array.isArray(v) && v.every(text);
  const serve = (s) =>
    object(s) &&
    (s.rollout === undefined
      ? text(s.variation)
      : s.variation === undefined &&
        Array.isArray(s.rollout) &&
        s.rollout.every((w) => object(w) && text(w.variation) && Number.isInteger(w.weight)) &&
        (s.bucketBy === undefined || text(s.bucketBy)));
  const condition = (k) =>
    object(k) && text(k.attribute) && text(k.operator) && texts(k.values);
  const rule = (r) =>
    object(r) &&
    text(r.id) &&
    Array.isArray(r.conditions) &&
    r.conditions.every(condition) &&
    serve(r.serve);
  return (
    object(c) &&
    text(c.offVariation) &&
    object(c.targets ?? {}) &&
    Object.values(c.targets ?? {}).every(texts) &&
    Array.isArray(c.rules ?? []) &&
    (c.rules ?? []).every(rule) &&
    serve(c.fallthrough)
  );
}

/**
 * The configuration in one fixed field order and without empty optional parts,
 * so equal configurations look equal. Unknown fields are kept: the server
 * should say they are wrong, not have them vanish.
 */
export function tidy(config) {
  if (!isConfigShaped(config)) {
    return config;
  }
  const { enabled, offVariation, targets = {}, rules = [], fallthrough, ...unknown } = config;
  return {
    enabled,
    offVariation,
    targets: Object.fromEntries(
      Object.keys(targets)
        .sort()
        .filter((k) => targets[k].length > 0)
        .map((k) => [k, targets[k]]),
    ),
    rules: rules.map(({ id, description, conditions, serve, ...more }) => ({
      id,
      ...(description ? { description } : {}),
      conditions: conditions.map(({ attribute, operator: op, values, negate, ...rest }) => ({
        attribute,
        operator: op,
        values,
        ...(negate ? { negate } : {}),
        ...rest,
      })),
      serve: tidyServe(serve),
      ...more,
    })),
    fallthrough: tidyServe(fallthrough),
    ...unknown,
  };
}

function tidyServe({ variation, rollout, bucketBy, ...more }) {
  return rollout === undefined
    ? { variation, ...(bucketBy === undefined ? {} : { bucketBy }), ...more }
    : {
        rollout: rollout.map(({ variation: v, weight, ...rest }) => ({
          variation: v,
          weight,
          ...rest,
        })),
        ...(bucketBy ? { bucketBy } : {}),
        ...more,
      };
}

export function sameConfig(a, b) {
  return JSON.stringify(tidy(a)) === JSON.stringify(tidy(b));
}

const CONFIG_PARTS = {
  enabled: 'the on/off switch',
  offVariation: 'the answer when off',
  targets: 'the named users',
  rules: 'the rules',
  fallthrough: 'what everyone else gets',
};

/**
 * Combines two edits of the same version. A part only one side changed keeps
 * that change, so saving my rule can't turn a flag back on that someone just
 * switched off. A part both changed differently is a clash, and mine is used.
 *
 * @returns {{config: object, clashes: string[]}} the clashes in words
 */
export function merge(base, mine, theirs) {
  const { result, clashes } = mergeParts(CONFIG_PARTS, tidy(base), tidy(mine), tidy(theirs));
  return { config: result, clashes };
}

/** The same for a flag's settings: `{description, variations}`. */
export function mergeSettings(base, mine, theirs) {
  const parts = { description: 'the description', variations: 'the variations' };
  return mergeParts(parts, base, mine, theirs);
}

function mergeParts(parts, base, mine, theirs) {
  const same = (x, y) => JSON.stringify(x) === JSON.stringify(y);
  const result = { ...mine };
  const clashes = [];
  for (const [part, words] of Object.entries(parts)) {
    if (same(mine[part], base[part])) {
      result[part] = theirs[part];
    } else if (!same(theirs[part], base[part]) && !same(theirs[part], mine[part])) {
      clashes.push(words);
    }
  }
  return { result: structuredClone(result), clashes };
}

// --------------------------------------------------------------- errors

/**
 * The field on screen an error belongs to: the error's own path or its closest
 * parent, or null if none is shown. `rules[0].serve.rollout[1].weight` belongs
 * to `rules[0].serve` if that is the most precise field there is.
 */
export function nearestField(path, fields) {
  let best = null;
  for (const field of fields) {
    const next = path[field.length];
    const covers = path.startsWith(field) && (next === undefined || next === '.' || next === '[');
    if (field !== '' && covers && (best === null || field.length > best.length)) {
      best = field;
    }
  }
  return best;
}

// ---------------------------------------------------------------- words

/** Explains a result of POST /evaluate in one sentence. */
export function explain(result) {
  switch (result.reason) {
    case 'OFF':
      return 'The flag is off in this environment.';
    case 'TARGET_MATCH':
      return 'This user is one of the named users.';
    case 'RULE_MATCH':
      return `Rule ${result.ruleIndex + 1} (${result.ruleId}) matched.`;
    case 'FALLTHROUGH':
      return 'No named user or rule matched, so they get what everyone else gets.';
    case 'FLAG_NOT_FOUND':
      return 'The flag is archived or doesn’t exist, so the app uses its own default.';
    default:
      return result.error === 'MISSING_BUCKET_KEY'
        ? 'The percentage split needs an attribute this user doesn’t have, so the app uses its own default.'
        : `The flag can’t be evaluated (${result.error}), so the app uses its own default.`;
  }
}

const ACTIONS = {
  'flag.create': 'created the flag',
  'flag.import': 'imported the flag',
  'flag.update': 'changed the flag’s settings',
  'flag.archive': 'archived the flag',
  'config.update': 'changed the targeting',
};

/** What a history entry did; `enabled` is the switch after it, if known. */
export function describeAction(action, enabled) {
  if (action === 'config.toggle') {
    return enabled === undefined ? 'used the on/off switch' : `turned it ${enabled ? 'on' : 'off'}`;
  }
  return ACTIONS[action] ?? action;
}

/** The lines an app needs to use this flag. */
export function snippet(flag, project, env, baseUrl) {
  const [method, type, fallback] =
    flag.type === 'boolean'
      ? ['boolVariation', 'boolean', 'false']
      : ['stringVariation', 'String', JSON.stringify(flag.variations[0]?.value ?? '')];
  const attributes = usedAttributes([flag.environments[env].config])
    .map(({ name, type: kind }) => {
      const value = { text: '"…"', number: '…', location: 'latitude, longitude' }[kind];
      return `\n    .attribute(${JSON.stringify(name)}, ${value})`;
    })
    .join('');
  return `// once, when your app starts
FlagPoleClient flags = FlagPoleClient.builder()
    .baseUrl(${JSON.stringify(baseUrl)}).project("${project}").environment("${env}").build();

// wherever you need the answer
EvalContext user = EvalContext.builder(userId)${attributes}.build();
${type} value = flags.${method}("${flag.key}", user, ${fallback});`;
}

// --------------------------------------------------------------- routes

export const TABS = ['targeting', 'try', 'history', 'json', 'settings'];

/** `#/shop/dev/new-checkout/history` → its parts; missing ones are null. */
export function parseRoute(hash) {
  let parts;
  try {
    parts = hash.replace(/^#?\/?/, '').split('/').filter(Boolean).map(decodeURIComponent);
  } catch {
    parts = []; // a broken % escape
  }
  const [project = null, env = null, flag = null, tab] = parts;
  return { project, env, flag, tab: flag && (TABS.includes(tab) ? tab : TABS[0]) };
}

export function route(project, env, flag, tab) {
  return '#/' + [project, env, flag, tab].filter(Boolean).map(encodeURIComponent).join('/');
}
