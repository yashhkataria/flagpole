// The visual editor of the draft: named users, rules, everyone else.
// Typing changes the draft in place; only adding, removing or reordering
// something draws the form again, so the cursor stays where it is.

import { button, field, fill, h, optionGroups, options, problemList } from './dom.js';
import {
  comparisons, completeRollout, isConfigShaped, linesToValues, moved, nearestField, newRule, operator,
  parsePercent, percent, setWeight, toRollout, usedAttributes, USER_ID, withAttribute, withComparison,
} from './model.js';

const SPLIT = '\u0000split'; // can't be a variation's key

export class TargetingTab {
  constructor(page) {
    this.page = page;
    this.el = h('div', { class: 'targeting' });
  }

  show(focus) {
    const { page } = this;
    if (!isConfigShaped(page.draft) || page.jsonText !== null) {
      fill(
        this.el,
        h('p', { class: 'card warn' }, 'The JSON tab holds something this editor can’t show. Fix it there, or discard it.'),
        page.problems(),
      );
      return;
    }
    const d = page.draft;
    d.targets ??= {};
    d.rules ??= [];
    fill(
      this.el,
      this.names(d),
      h('div', { class: 'other-problems' }),
      this.namedUsers(d),
      h(
        'section',
        { 'data-path': 'rules' },
        h('h2', null, 'Rules'),
        h(
          'p',
          { class: 'muted' },
          'Checked from top to bottom. The first rule that matches decides. Use any key your app passes to the SDK, such as city or plan, spelled exactly the same.',
        ),
        d.rules.map((rule, i) => this.rule(d, rule, i)),
        !page.flag.archived &&
          button('+ Add rule', () => {
            d.rules.push(newRule(d.rules, page.variationKeys.at(-1)));
            this.changed(`rules[${d.rules.length - 1}].conditions[0].attribute`);
          }),
      ),
      h(
        'section',
        { class: 'card', 'data-path': 'fallthrough' },
        h('h2', null, 'Everyone else gets'),
        this.serve(d.fallthrough, (s) => (d.fallthrough = s), 'fallthrough'),
      ),
      h(
        'section',
        { class: 'card inline', 'data-path': 'offVariation' },
        h('h2', null, 'When the flag is off, everyone gets'),
        h(
          'select',
          {
            'aria-label': 'Variation when off',
            onchange: (e) => {
              d.offVariation = e.target.value;
              page.edited();
            },
          },
          options(this.variationOptions(), d.offVariation),
        ),
      ),
    );
    if (page.flag.archived) {
      this.el.querySelectorAll('input, select, textarea, button').forEach((x) => (x.disabled = true));
    }
    this.placeErrors();
    if (focus) {
      const target = this.el.querySelector(`[data-path="${CSS.escape(focus)}"]`);
      target?.scrollIntoView({ block: 'nearest' });
      (target?.matches('input, select, textarea') ? target : target?.querySelector('input, select, textarea'))?.focus();
    }
  }

  /** Suggests names this flag already uses, in any environment, to avoid typos. */
  names(d) {
    const saved = Object.values(this.page.flag.environments).map((e) => e.config);
    const used = usedAttributes([d, ...saved]).map((a) => a.name);
    return h('datalist', { id: 'attributes' }, [USER_ID, ...used].map((value) => h('option', { value })));
  }

  /** After adding, removing or moving something. */
  changed(focus) {
    this.page.errors = []; // their positions may be wrong now; saving finds them again
    this.show(focus);
    this.page.edited();
  }

  variationOptions() {
    return this.page.flag.variations.map((v) => [
      v.key,
      typeof v.value === 'boolean' ? v.key : `${v.key} (${shorten(v.value)})`,
    ]);
  }

  // ----------------------------------------------------------- named users

  namedUsers(d) {
    return h(
      'section',
      { class: 'card', 'data-path': 'targets' },
      h('h2', null, 'Named users'),
      h('p', { class: 'muted' }, 'These user ids always get this answer, whatever the rules say. One per line.'),
      h(
        'div',
        { class: 'columns' },
        this.page.variationKeys.map((key) => {
          const users = Object.hasOwn(d.targets, key) ? d.targets[key] : [];
          return field(
            `Always get “${key}”`,
            h('textarea', {
              rows: Math.min(8, Math.max(2, users.length + 1)),
              value: users.join('\n'),
              'data-path': `targets.${key}`,
              spellcheck: 'false',
              oninput: (e) => {
                d.targets[key] = linesToValues(e.target.value);
                this.page.edited();
              },
            }),
          );
        }),
      ),
    );
  }

  // ----------------------------------------------------------------- rules

  rule(d, rule, i) {
    const path = `rules[${i}]`;
    const move = (delta) => () => {
      d.rules = moved(d.rules, i, delta);
      this.changed(`rules[${i + delta}]`);
    };
    return h(
      'article',
      { class: 'card rule', 'data-path': path, 'aria-label': `Rule ${i + 1}` },
      h(
        'header',
        null,
        h('span', { class: 'number' }, i + 1),
        h('input', {
          value: rule.id,
          'aria-label': 'Rule id, shown as the reason',
          title: 'Rule id: shown as the reason in “Try it” and in your app',
          class: 'rule-id',
          'data-path': `${path}.id`,
          oninput: (e) => {
            rule.id = e.target.value.trim();
            this.page.edited();
          },
        }),
        h('input', {
          value: rule.description ?? '',
          placeholder: 'What is this rule for? (optional)',
          'aria-label': 'Rule description',
          class: 'grow',
          oninput: (e) => {
            rule.description = e.target.value;
            this.page.edited();
          },
        }),
        button('↑', move(-1), 'icon', { 'aria-label': 'Move rule up', disabled: i === 0 }),
        button('↓', move(1), 'icon', { 'aria-label': 'Move rule down', disabled: i === d.rules.length - 1 }),
        button(
          '✕',
          () => {
            d.rules.splice(i, 1);
            this.changed();
          },
          'icon',
          { 'aria-label': 'Remove rule' },
        ),
      ),
      h(
        'div',
        { class: 'conditions', 'data-path': `${path}.conditions` },
        rule.conditions.length === 0 &&
          h('p', { class: 'warn-text' }, 'No conditions: this rule matches everyone.'),
        rule.conditions.map((c, k) => this.condition(rule, c, k, `${path}.conditions[${k}]`)),
        button('+ Add condition', () => {
          rule.conditions.push({ attribute: '', operator: 'in', values: [] });
          this.changed(`${path}.conditions[${rule.conditions.length - 1}].attribute`);
        }),
      ),
      h(
        'div',
        { class: 'then', 'data-path': `${path}.serve` },
        h('span', { class: 'word' }, 'THEN'),
        this.serve(rule.serve, (s) => (rule.serve = s), `${path}.serve`),
      ),
    );
  }

  condition(rule, c, k, path) {
    // Edits replace only what they must, and never on leaving a field: that
    // happens between a mouse button going down and up, and redrawing then
    // takes away the box or the Save button the person is clicking on.
    const values = h('div', { class: 'values', 'data-path': `${path}.values` });
    const comparison = h('select', {
      'aria-label': 'Comparison',
      'data-path': `${path}.operator`,
      onchange: () => apply(withComparison(c, comparison.value)),
    });
    const drawComparison = () => {
      const { own, groups } = comparisons(c);
      fill(comparison, optionGroups(groups, own));
      comparison.value = own;
    };
    const drawValues = () => fill(values, this.values(c, path));
    const apply = (next) => {
      const before = c.operator;
      delete c.negate; // `next` has it if it is still wanted
      Object.assign(c, next);
      if (c.operator !== before) {
        drawValues();
      }
      this.page.edited();
    };
    drawComparison();
    drawValues();
    return h(
      'div',
      { class: 'condition', 'data-path': path },
      h('span', { class: 'word' }, k === 0 ? 'IF' : 'AND'),
      h('input', {
        value: c.attribute,
        list: 'attributes',
        placeholder: 'your key, e.g. city',
        'aria-label': 'Attribute: a key your app sends',
        title: 'Any key your app passes to the SDK, spelled exactly the same',
        'data-path': `${path}.attribute`,
        oninput: (e) => {
          const before = c.attribute;
          apply(withAttribute(c, e.target.value)); // the app's own key, kept as typed
          if ([before, c.attribute].includes(USER_ID)) {
            drawComparison(); // the user id has fewer comparisons
          }
        },
      }),
      comparison,
      values,
      button(
        '✕',
        () => {
          rule.conditions.splice(k, 1);
          this.changed();
        },
        'icon',
        { 'aria-label': 'Remove condition' },
      ),
    );
  }

  values(c, path) {
    const one = (i, label, more = {}) =>
      h('input', {
        value: c.values[i] ?? '',
        'aria-label': label,
        placeholder: label,
        'data-path': `${path}.values[${i}]`,
        ...more,
        oninput: (e) => {
          c.values[i] = e.target.value.trim(); // a number or version, not the app's text
          this.page.edited();
        },
      });
    switch (operator(c.operator).values) {
      case 'one':
        return one(0, c.operator.startsWith('semver') ? 'version, e.g. 5.0.0' : 'number');
      case 'circle':
        return [
          one(2, 'km', { class: 'short', inputmode: 'decimal' }),
          h('span', null, 'km of'),
          one(0, 'latitude', { class: 'short', inputmode: 'decimal' }),
          one(1, 'longitude', { class: 'short', inputmode: 'decimal' }),
        ];
      default:
        return h('textarea', {
          rows: Math.min(8, Math.max(1, c.values.length)),
          value: c.values.join('\n'),
          'aria-label': 'Values, one per line',
          placeholder: 'values, one per line',
          spellcheck: 'false',
          oninput: (e) => {
            c.values = linesToValues(e.target.value);
            this.page.edited();
          },
        });
    }
  }

  // ----------------------------------------------------------------- serve

  /** One variation, or a percentage split. `set` puts a new serve in the draft. */
  serve(serve, set, path) {
    const keys = this.page.variationKeys;
    const split = serve.rollout !== undefined;
    return h(
      'div',
      { class: 'serve' },
      h(
        'select',
        {
          'aria-label': 'Answer',
          onchange: (e) => {
            if (e.target.value !== SPLIT) {
              set({ variation: e.target.value });
            } else {
              set(toRollout(serve, keys));
            }
            this.changed(path);
          },
        },
        options([...this.variationOptions(), [SPLIT, 'a percentage split…']], split ? SPLIT : serve.variation),
      ),
      split && this.split(serve, keys),
    );
  }

  split(serve, keys) {
    let rollout = completeRollout(serve.rollout, keys);
    let start = rollout.map((w) => w.weight); // before the current drag
    const colour = (w) => `c${Math.max(0, keys.indexOf(w.variation)) % 6}`; // the same everywhere
    const bar = h('div', { class: 'split-bar', 'aria-hidden': 'true' });
    const rows = rollout.map((w, i) => {
      const slider = h('input', {
        type: 'range', min: '0', max: '100', step: '1', 'aria-label': `Share of ${w.variation}`,
        oninput: () => apply(setWeight(start, i, Number(slider.value) * 1000), slider),
        onchange: () => (start = rollout.map((x) => x.weight)),
      });
      const number = h('input', {
        class: 'short', inputmode: 'decimal', 'aria-label': `Percent of ${w.variation}`,
        oninput: () => {
          const value = parsePercent(number.value);
          number.classList.toggle('bad', value === null);
          if (value !== null) {
            apply(setWeight(start, i, value), number);
          }
        },
        onchange: () => {
          start = rollout.map((x) => x.weight);
          number.classList.remove('bad');
          draw();
        },
      });
      return { slider, number, el: h('div', { class: 'split-row' }, h('span', { class: `dot ${colour(w)}` }), h('span', null, w.variation), slider, number, h('span', null, '%')) };
    });
    const draw = (except) => {
      rollout.forEach((w, i) => {
        // Leave alone what the person is typing in or dragging.
        if (rows[i].slider !== except) rows[i].slider.value = w.weight / 1000;
        if (rows[i].number !== except) rows[i].number.value = percent(w.weight);
      });
      fill(
        bar,
        rollout.map((w) => {
          const part = h('span', { class: colour(w) });
          part.style.flexGrow = w.weight;
          return part;
        }),
      );
    };
    const apply = (weights, except) => {
      rollout = rollout.map((w, i) => ({ ...w, weight: weights[i] }));
      serve.rollout = rollout;
      draw(except);
      this.page.edited();
    };
    draw();
    return h(
      'div',
      { class: 'split' },
      bar,
      rows.map((r) => r.el),
      h(
        'label',
        { class: 'inline muted' },
        'The same',
        h('input', {
          value: serve.bucketBy ?? '',
          placeholder: 'userId',
          list: 'attributes',
          'aria-label': 'Split by attribute',
          oninput: (e) => {
            const by = e.target.value;
            if (by) {
              serve.bucketBy = by;
            } else {
              delete serve.bucketBy;
            }
            this.page.edited();
          },
        }),
        'always gets the same answer',
      ),
    );
  }

  // ---------------------------------------------------------------- errors

  placeErrors() {
    const fields = [...this.el.querySelectorAll('[data-path]')];
    const paths = fields.map((f) => f.dataset.path);
    const homeless = [];
    for (const error of this.page.errors) {
      const path = nearestField(error.path, paths);
      const el = fields[paths.indexOf(path)];
      if (!el) {
        homeless.push(error);
        continue;
      }
      const message = h('p', { class: 'error' }, error.message);
      if (el.matches('input, select, textarea')) {
        el.classList.add('bad');
        el.setAttribute('aria-invalid', 'true');
        (el.closest('.condition, .field, header') ?? el).after(message);
      } else {
        el.append(message);
      }
    }
    if (homeless.length > 0) {
      fill(this.el.querySelector('.other-problems'), problemList(homeless));
    }
    this.el.querySelector('.error')?.scrollIntoView({ block: 'center' });
  }
}

function shorten(text) {
  return text.length > 30 ? `${text.slice(0, 29)}…` : text;
}
