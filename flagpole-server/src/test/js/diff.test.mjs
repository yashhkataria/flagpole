import assert from 'node:assert/strict';
import { test } from 'node:test';
import { collapse, diffLines, pretty } from '../../main/resources/static/js/diff.js';

const side = (lines, kind) => lines.filter((l) => l.kind !== kind).map((l) => l.text).join('\n');

test('short parts stay on one line and the result is still JSON', () => {
  const value = { a: true, list: ['x', 'y'], long: ['x'.repeat(50), 'y'.repeat(50)], none: {} };
  const text = pretty(value);
  assert.deepEqual(JSON.parse(text), value);
  assert.match(text, /^ {2}"list": \["x", "y"\],$/m);
  assert.equal(text.split('\n').length, 9);
});

test('one change in a list of objects shows as one line', () => {
  const list = (value) => pretty({ v: [{ key: 'blue', value: '#00f' }, { key: 'green', value }] });
  const changed = diffLines(list('<b>"0f0"</b>'), list('#0f0')).filter((l) => l.kind !== 'same');
  assert.deepEqual(changed.map((l) => l.kind), ['removed', 'added']);
});

test('shows only what changed', () => {
  assert.deepEqual(diffLines('a\nb\nc', 'a\nx\nc'), [
    { kind: 'same', text: 'a' },
    { kind: 'removed', text: 'b' },
    { kind: 'added', text: 'x' },
    { kind: 'same', text: 'c' },
  ]);
  assert.ok(diffLines('a\na', 'a\na').every((l) => l.kind === 'same'));
});

test('both versions can be rebuilt from any comparison', () => {
  let seed = 7;
  const random = (n) => (seed = (seed * 48271) % 2147483647) % n;
  const text = () => Array.from({ length: random(9) }, () => 'abc'[random(3)]).join('\n');
  for (let i = 0; i < 3000; i++) {
    const [a, b] = [text(), text()];
    const lines = diffLines(a, b);
    assert.equal(side(lines, 'added'), a);
    assert.equal(side(lines, 'removed'), b);
  }
});

test('huge changes fall back to replacing the block, quickly', () => {
  const many = (p) => Array.from({ length: 10_000 }, (_, i) => p + i).join('\n');
  const lines = diffLines(many('a'), many('b'));
  assert.equal(lines.length, 20_000);
});

test('long unchanged parts are folded', () => {
  const lines = diffLines('1\n2\n3\n4\n5\n6', '1\n2\n3\n4\n5\nX');
  assert.deepEqual(collapse(lines, 1), [
    { kind: 'skipped', count: 4 },
    { kind: 'same', text: '5' },
    { kind: 'removed', text: '6' },
    { kind: 'added', text: 'X' },
  ]);
});
