// The flag page, used the way a person uses it. A mouse click into another
// field first makes the browser send "change" to the field being left, before
// the click arrives. If that redraws the form, the click lands on nothing.

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { install } from './fake-dom.mjs';

install();
const { FlagPage } = await import('../../main/resources/static/js/flag-page.js');

const config = () => ({
  enabled: true,
  offVariation: 'off',
  targets: {},
  rules: [{ id: 'r1', conditions: [{ attribute: '', operator: 'in', values: [] }], serve: { variation: 'on' } }],
  fallthrough: { variation: 'off' },
});

function open() {
  const env = { version: 1, config: config() };
  const flag = {
    key: 'f1',
    type: 'boolean',
    version: 1,
    archived: false,
    description: null,
    variations: [{ key: 'off', value: false }, { key: 'on', value: true }],
    environments: { dev: env, prod: structuredClone(env) },
  };
  const page = new FlagPage('p1', 'dev', flag, 'targeting');
  const at = (path) => page.el.querySelector(`[data-path="rules[0].conditions[0].${path}"]`);
  return {
    page,
    key: () => at('attribute'),
    operator: () => at('operator'),
    values: () => at('values').querySelector('textarea'),
    save: () => page.saveBar.querySelectorAll('button').find((b) => b.textContent.startsWith('Save')),
    condition: () => page.draft.rules[0].conditions[0],
  };
}

test('clicking from the key into the values keeps the box that was clicked', () => {
  const p = open();
  const key = p.key();
  const values = p.values();
  key.focus();
  key.type('city');
  key.fire('change'); // the mouse is down on the values box
  assert.ok(values.isIn(p.page.el), 'the values box was replaced under the mouse');
  assert.equal(document.activeElement, key, 'the cursor was moved somewhere else');
  values.type('Delhi\nBengaluru');
  assert.deepEqual(p.condition(), { attribute: 'city', operator: 'in', values: ['Delhi', 'Bengaluru'] });
});

test('clicking Save right after typing reaches the same button', () => {
  const p = open();
  p.values().type('Delhi');
  const save = p.save();
  p.key().type('city');
  p.key().fire('change'); // the mouse is down on Save
  assert.equal(p.save(), save, 'Save was replaced under the mouse');
  assert.ok(save.isIn(p.page.el));
  assert.equal(save.disabled, false);
});

test('choosing a comparison changes the value boxes, not the rest of the form', () => {
  const p = open();
  const key = p.key();
  key.type('home');
  p.operator().value = 'withinRadiusKm';
  p.operator().fire('change');
  assert.equal(p.key(), key);
  assert.deepEqual(p.condition(), { attribute: 'home', operator: 'withinRadiusKm', values: ['', '', '10'] });
  assert.equal(p.values(), null);
  p.operator().value = '!in';
  p.operator().fire('change');
  assert.deepEqual(p.condition(), { attribute: 'home', operator: 'in', values: [], negate: true });
  p.operator().value = 'in';
  p.operator().fire('change');
  assert.ok(!('negate' in p.condition()));
});

test('typing userId offers only what fits it, without moving the cursor', () => {
  const p = open();
  const key = p.key();
  key.type('age');
  p.operator().value = 'gte';
  p.operator().fire('change');
  key.focus();
  key.type('userId');
  assert.equal(p.key(), key);
  assert.equal(document.activeElement, key);
  assert.equal(p.condition().operator, 'in');
  assert.equal(p.operator().value, 'in');
  assert.ok(!p.operator().textContent.includes('number'));
  assert.ok(p.values(), 'the values box fits the new comparison');
});

// ------------------------------------------------------- talking to the server

/** Answers the page's calls; `calls` collects them. */
function serve(answer) {
  const calls = [];
  globalThis.fetch = async (url, options) => {
    calls.push({ url, ...options });
    const { status, body } = answer(options.method, url);
    return { ok: status < 400, status, text: async () => JSON.stringify(body) };
  };
  return calls;
}
const messages = () => document.getElementById('toasts').textContent;

test('nothing is ever read from the browser’s own store of old answers', async () => {
  const p = open();
  const calls = serve(() => ({ status: 200, body: p.page.flag }));
  await p.page.refresh();
  assert.ok(calls.length > 0);
  assert.ok(calls.every((c) => c.cache === 'no-store'));
});

test('a refused save is never silent, even if the page can’t see why', async () => {
  const p = open();
  p.key().type('city');
  p.values().type('Delhi');
  // Refused as out of date, yet the latest flag looks the same as ours.
  serve((method) =>
    method === 'PUT' ? { status: 409, body: { detail: 'version is now 5' } } : { status: 200, body: p.page.flag },
  );
  await p.page.save();
  assert.match(messages(), /Not saved/);
  assert.deepEqual(p.condition().values, ['Delhi'], 'the edits are kept');
  assert.equal(p.save().disabled, false);
});

test('a save someone else came before shows what they changed', async () => {
  const p = open();
  p.values().type('Delhi');
  const latest = structuredClone(p.page.flag);
  latest.environments.dev = { version: 2, config: { ...config(), enabled: false } };
  serve((method, url) => {
    if (method === 'PUT') return { status: 409, body: { detail: 'version is now 2' } };
    return { status: 200, body: url.includes('/audit') ? [{ env: 'dev', toVersion: 2, actor: 'Priya' }] : latest };
  });
  await p.page.save();
  assert.match(p.page.notice.textContent, /Priya saved version 2/);
  assert.equal(p.save().disabled, true);
});
