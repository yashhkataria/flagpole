// "Try it": what would this user get, and why? Asks the server, which reads
// the saved flag, so unsaved edits don't count.

import { api } from './api.js';
import { button, field, fill, h, options } from './dom.js';
import { explain, usedAttributes } from './model.js';

const TYPES = [
  ['text', 'text or version'],
  ['number', 'number'],
  ['boolean', 'true / false'],
  ['location', 'location'],
];

export class TryTab {
  constructor(page) {
    this.page = page;
    this.userId = h('input', { placeholder: 'user-42', autocomplete: 'off' });
    this.rows = []; // {name, type, value, lat, lon}
    this.rowsEl = h('div');
    this.result = h('div', { 'aria-live': 'polite' });
    this.note = h('div');
    this.el = h(
      'div',
      null,
      this.note,
      h(
        'form',
        {
          class: 'card',
          onsubmit: (e) => {
            e.preventDefault();
            this.run();
          },
        },
        h(
          'p',
          { class: 'muted' },
          'Describe a user as your app would. An empty value counts as missing. The server uses this for the answer and doesn’t keep it; a made-up user works just as well.',
        ),
        field('User id', this.userId),
        this.rowsEl,
        h(
          'div',
          { class: 'actions start' },
          h('button', { class: 'btn primary' }, 'What do they get?'),
          button('+ Add attribute', () => {
            this.rows.push({ name: '', type: 'text', value: '' });
            this.renderRows();
            this.rowsEl.lastElementChild.querySelector('input').focus();
          }),
        ),
      ),
      this.result,
    );
  }

  show() {
    fill(
      this.note,
      this.page.isDraftChanged() &&
        h('p', { class: 'card warn' }, 'You have unsaved changes. This tries the saved version.'),
    );
    // A row for everything the saved rules look at, ready to fill in.
    for (const { name, type } of usedAttributes([this.page.saved.config])) {
      if (!this.rows.some((r) => r.name === name)) {
        this.rows.push({ name, type, value: '' });
      }
    }
    this.renderRows();
  }

  renderRows() {
    const input = (row, key, label, more) =>
      h('input', {
        value: row[key] ?? '',
        placeholder: label,
        'aria-label': label,
        oninput: (e) => (row[key] = e.target.value), // as typed: the app's keys and values
        ...more,
      });
    fill(
      this.rowsEl,
      this.rows.map((row) =>
        h(
          'div',
          { class: 'row' },
          input(row, 'name', 'your key, e.g. city'),
          h(
            'select',
            {
              'aria-label': 'Kind of value',
              onchange: (e) => {
                row.type = e.target.value;
                this.renderRows();
              },
            },
            options(TYPES, row.type),
          ),
          row.type === 'location'
            ? [input(row, 'lat', 'latitude', { inputmode: 'decimal' }), input(row, 'lon', 'longitude', { inputmode: 'decimal' })]
            : input(row, 'value', row.type === 'boolean' ? 'true or false' : 'value'),
          button(
            '✕',
            () => {
              this.rows = this.rows.filter((r) => r !== row);
              this.renderRows();
            },
            'icon',
            { 'aria-label': 'Remove attribute' },
          ),
        ),
      ),
    );
  }

  /** The context the form describes; throws an Error with a readable message. */
  context() {
    const attributes = {};
    for (const { name, type, value, lat, lon } of this.rows.filter((r) => r.name)) {
      if (type === 'location') {
        if (lat?.trim() || lon?.trim()) {
          attributes[name] = { lat: number(lat, `${name}: latitude`), lon: number(lon, `${name}: longitude`) };
        }
      } else if (value) {
        if (type === 'boolean' && !['true', 'false'].includes(value.trim())) {
          throw new Error(`${name} must be true or false.`);
        }
        attributes[name] = type === 'number' ? number(value, name) : type === 'boolean' ? value.trim() === 'true' : value;
      }
    }
    const userId = this.userId.value;
    return userId ? { userId, attributes } : { attributes };
  }

  async run() {
    const { page } = this;
    this.show();
    try {
      const r = await api.evaluate(page.project, { flagKey: page.flag.key, env: page.env, context: this.context() });
      const served = r.variation !== null;
      fill(
        this.result,
        h(
          'div',
          { class: 'card result' },
          h('strong', null, served ? r.variation : 'the app’s own default'),
          served && typeof r.value === 'string' && h('code', null, JSON.stringify(r.value)),
          h('p', null, explain(r)),
          h('small', { class: 'muted' }, `${page.env}, version ${r.configVersion}`),
        ),
      );
    } catch (e) {
      const why = e.errors?.length ? e.errors.map((x) => `${x.path}: ${x.message}`).join('; ') : e.message;
      fill(this.result, h('p', { class: 'card error' }, why));
    }
  }
}

function number(text, name) {
  const n = Number(text);
  if (!text?.trim() || !Number.isFinite(n)) {
    throw new Error(`${name} must be a number.`);
  }
  return n;
}
