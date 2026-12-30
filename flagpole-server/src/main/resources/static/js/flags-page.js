// The list of a project's flags in one environment, with their switches.

import { api } from './api.js';
import { ask, button, field, fill, h, openDialog, problemList, toast, toggle } from './dom.js';
import { KEY_HINT, KEY_PATTERN, route } from './model.js';

export class FlagsPage {
  static async open(project, env) {
    return new FlagsPage(project, env, await api.flags(project, env));
  }

  constructor(project, env, flags) {
    this.project = project;
    this.env = env;
    this.flags = flags;
    this.list = h('div');
    this.search = h('input', {
      type: 'search',
      placeholder: 'Search flags',
      'aria-label': 'Search flags',
      oninput: () => this.render(),
    });
    this.el = h(
      'section',
      null,
      h(
        'div',
        { class: 'toolbar' },
        this.search,
        button('+ New flag', () => newFlag(project, env), 'primary'),
      ),
      this.list,
    );
    this.render();
  }

  isDirty() {
    return false;
  }

  async refresh() {
    const latest = await api.flags(this.project, this.env);
    if (JSON.stringify(latest) !== JSON.stringify(this.flags)) {
      this.flags = latest;
      this.render();
    }
  }

  render() {
    if (this.flags.length === 0) {
      fill(
        this.list,
        h(
          'div',
          { class: 'card empty' },
          h('h2', null, 'No flags yet'),
          h('p', null, 'A flag turns a part of your app on or off without a new release.'),
          button('Create the first flag', () => newFlag(this.project, this.env), 'primary'),
        ),
      );
      return;
    }
    const words = this.search.value.toLowerCase().trim();
    const found = this.flags.filter((f) =>
      `${f.key} ${f.description ?? ''}`.toLowerCase().includes(words),
    );
    fill(
      this.list,
      found.length === 0
        ? h('p', { class: 'muted' }, `No flag matches “${this.search.value}”.`)
        : h('ul', { class: 'flags card' }, found.map((f) => this.row(f))),
    );
  }

  row(f) {
    return h(
      'li',
      null,
      h(
        'a',
        { href: route(this.project, this.env, f.key) },
        h('strong', null, f.key),
        h('span', { class: 'muted' }, f.description),
      ),
      h('span', { class: 'muted rules' }, f.rules === 1 ? '1 rule' : `${f.rules} rules`),
      toggle(f.enabled, `${f.key} in ${this.env}`, async () => {
        if (await switchFlag(this.project, f.key, this.env, !f.enabled)) {
          await this.refresh().catch(() => {}); // the next round shows it
        }
      }),
    );
  }
}

/** Asks, then turns a flag on or off. Returns the saved configuration, or null. */
export async function switchFlag(project, key, env, enabled) {
  const yes = await ask({
    title: `Turn ${key} ${enabled ? 'on' : 'off'} in ${env}?`,
    body: h(
      'p',
      null,
      enabled
        ? 'Named users, rules and percentages apply again.'
        : 'Everyone gets the “off” answer, whatever the rules say. Apps follow within their check interval.',
    ),
    confirm: `Turn ${enabled ? 'on' : 'off'} in ${env}`,
    danger: env === 'prod' || !enabled,
  });
  if (!yes) {
    return null;
  }
  try {
    const saved = await api.toggle(project, key, env, enabled);
    toast(`${key} is ${enabled ? 'on' : 'off'} in ${env}.`);
    return saved;
  } catch (e) {
    toast(e.message, 'error');
    return null;
  }
}

function newFlag(project, env) {
  const key = h('input', { required: true, pattern: KEY_PATTERN, title: KEY_HINT, autocomplete: 'off', placeholder: 'new-checkout' });
  const description = h('input', { autocomplete: 'off', placeholder: 'New checkout page' });
  const type = h(
    'select',
    { onchange: () => (texts.hidden = type.value !== 'string') },
    h('option', { value: 'boolean' }, 'On / off'),
    h('option', { value: 'string' }, 'Text (choose between several values)'),
  );
  const rows = variationRows([
    { key: '', value: '' },
    { key: '', value: '' },
  ]);
  const texts = h('fieldset', { hidden: true }, h('legend', null, 'Variations'), rows.el);
  const problems = h('div');
  const dialog = openDialog(
    'New flag',
    [
      field('Key (used in code, can’t be changed)', key, KEY_HINT),
      field('Description', description),
      field('Type', type),
      texts,
      h('p', { class: 'muted' }, 'It starts turned off in every environment.'),
      problems,
      h(
        'div',
        { class: 'actions' },
        button('Cancel', () => dialog.close()),
        h('button', { class: 'btn primary' }, 'Create flag'),
      ),
    ],
    async () => {
      const flag = {
        key: key.value.trim(),
        type: type.value,
        variations:
          type.value === 'boolean'
            ? [
                { key: 'off', value: false },
                { key: 'on', value: true },
              ]
            : rows.values(),
      };
      if (description.value.trim()) {
        flag.description = description.value.trim();
      }
      try {
        await api.createFlag(project, flag);
        dialog.close();
        toast(`Flag ${flag.key} created.`);
        location.hash = route(project, env, flag.key);
      } catch (e) {
        fill(problems, e.errors?.length ? problemList(e.errors) : h('p', { class: 'error' }, e.message));
      }
    },
  );
}

/** Editable rows for a text flag's variations. */
export function variationRows(variations, onchange = () => {}) {
  let list = variations.map((v) => ({ ...v }));
  const el = h('div', { class: 'variations' });
  const changed = () => onchange(list);
  const render = () =>
    fill(
      el,
      list.map((v, i) =>
        h(
          'div',
          { class: 'row' },
          h('input', {
            value: v.key,
            placeholder: 'name, e.g. blue',
            'aria-label': `Name of variation ${i + 1}`,
            oninput: (e) => {
              v.key = e.target.value.trim();
              changed();
            },
          }),
          h('input', {
            value: v.value,
            placeholder: 'value your app gets',
            'aria-label': `Value of variation ${i + 1}`,
            oninput: (e) => {
              v.value = e.target.value;
              changed();
            },
          }),
          button(
            '✕',
            () => {
              list = list.filter((x) => x !== v);
              changed();
              render();
            },
            'icon',
            { 'aria-label': `Remove variation ${i + 1}`, disabled: list.length <= 2 },
          ),
        ),
      ),
      button('+ Add variation', () => {
        list.push({ key: '', value: '' });
        changed();
        render();
      }),
    );
  render();
  return { el, values: () => list };
}
