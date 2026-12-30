// Small helpers for building the page. Text always goes in as text, never as
// HTML, so a flag's name or description can't run as code.

import { collapse, diffLines, pretty } from './diff.js';
import { tidy } from './model.js';

/**
 * Creates an element: `h('button', {class: 'x', onclick: f}, 'Save')`.
 * Properties that are null or false are left out; children that are null or
 * false are skipped; lists of children are flattened.
 */
export function h(tag, props, ...children) {
  const el = document.createElement(tag);
  for (const [name, value] of Object.entries(props ?? {})) {
    if (value === null || value === undefined || value === false) {
      continue;
    }
    if (name.startsWith('on')) {
      el.addEventListener(name.slice(2), value);
    } else if (name === 'value') {
      el.value = value;
    } else {
      el.setAttribute(name, value === true ? '' : value);
    }
  }
  el.append(...present(children));
  if (tag === 'select' && props?.value !== undefined) {
    el.value = props.value; // only possible once the options are there
  }
  return el;
}

export function fill(el, ...children) {
  el.replaceChildren(...present(children));
}

function present(children) {
  return children.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false);
}

export function button(label, onclick, kind = '', more = {}) {
  return h('button', { type: 'button', class: `btn ${kind}`, onclick, ...more }, label);
}

export function field(label, input, hint) {
  return h('label', { class: 'field' }, h('span', null, label), input, hint && h('small', null, hint));
}

export function options(values, selected) {
  return values.map((v) => {
    const [value, label] = Array.isArray(v) ? v : [v, v];
    return h('option', { value, selected: value === selected }, label);
  });
}

/** The same in named groups: `[{group, options: [[value, label]]}]`. */
export function optionGroups(groups, selected) {
  return groups.map((g) => h('optgroup', { label: g.group }, options(g.options, selected)));
}

/** An on/off switch; the caller decides what a click does. */
export function toggle(on, label, onclick) {
  return h(
    'button',
    { type: 'button', role: 'switch', class: 'switch', 'aria-checked': String(on), 'aria-label': label, onclick },
    h('span', { class: 'knob' }),
    h('span', { class: 'word' }, on ? 'ON' : 'OFF'),
  );
}

export function toast(message, kind = 'ok') {
  const el = h('div', { class: `toast ${kind}` }, message);
  document.getElementById('toasts').append(el);
  setTimeout(() => el.remove(), kind === 'error' ? 8000 : 3500);
}

/**
 * Asks before doing something. Resolves to true only for the confirm button.
 *
 * @param typeToConfirm text the person has to type first
 */
export function ask({ title, body, confirm, danger = false, typeToConfirm = null }) {
  return new Promise((resolve) => {
    const ok = h('button', { type: 'submit', class: `btn ${danger ? 'danger' : 'primary'}` }, confirm);
    const typed =
      typeToConfirm &&
      h('input', { autocomplete: 'off', oninput: () => (ok.disabled = typed.value !== typeToConfirm) });
    ok.disabled = Boolean(typeToConfirm);
    const dialog = openDialog(
      title,
      [
        body,
        typeToConfirm && field(`Type ${typeToConfirm} to confirm`, typed),
        h('div', { class: 'actions' }, button('Cancel', () => dialog.close()), ok),
      ],
      () => dialog.close('yes'),
    );
    dialog.addEventListener('close', () => resolve(dialog.returnValue === 'yes'));
  });
}

/** A dialog holding a form; it removes itself when closed. */
export function openDialog(title, content, onsubmit) {
  const dialog = h(
    'dialog',
    { 'aria-label': title },
    h(
      'form',
      {
        onsubmit: (e) => {
          e.preventDefault();
          onsubmit();
        },
      },
      h('h2', null, title),
      content,
    ),
  );
  dialog.addEventListener('close', () => dialog.remove());
  document.body.append(dialog);
  dialog.showModal();
  return dialog;
}

/** What changes from one configuration (or any JSON) to another. */
export function difference(before, after) {
  const lines = collapse(diffLines(pretty(tidy(before)), pretty(tidy(after))));
  if (lines.every((l) => l.kind === 'skipped')) {
    return h('p', { class: 'muted' }, 'No difference.');
  }
  const sign = { same: ' ', removed: '−', added: '+' };
  return h(
    'pre',
    { class: 'diff', tabindex: '0' },
    lines.map((l) =>
      l.kind === 'skipped'
        ? h('div', { class: 'skipped' }, `… ${l.count} unchanged line${l.count === 1 ? '' : 's'}`)
        : h('div', { class: l.kind }, `${sign[l.kind]} ${l.text}`),
    ),
  );
}

/** The server's problems with a document, as a list. */
export function problemList(errors) {
  return h(
    'ul',
    { class: 'problems' },
    errors.map((e) => h('li', null, e.path && h('code', null, e.path), e.path && ' ', e.message)),
  );
}

export function when(iso) {
  const date = new Date(iso);
  const seconds = Math.max(0, Math.round((Date.now() - date) / 1000));
  const words =
    seconds < 60
      ? 'just now'
      : seconds < 3600
        ? `${Math.floor(seconds / 60)} min ago`
        : seconds < 86_400
          ? `${Math.floor(seconds / 3600)} h ago`
          : date.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
  return h('time', { datetime: iso, title: date.toLocaleString() }, words);
}
