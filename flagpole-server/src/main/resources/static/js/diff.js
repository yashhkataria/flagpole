// Compares two JSON values as text, line by line. No DOM (tested with Node).

/** Above this many line pairs, a changed block is shown as replaced as a whole. */
const MAX_PAIRS = 4_000_000;

/** JSON with short objects and lists on one line, so a rule reads like a sentence. */
export function pretty(value, width = 80) {
  return format(value, '', width, true);
}

function format(value, indent, width, mustExpand) {
  if (typeof value !== 'object' || value === null) {
    return JSON.stringify(value) ?? 'null';
  }
  const list = Array.isArray(value);
  const [open, close] = list ? ['[', ']'] : ['{', '}'];
  const entries = Object.entries(value);
  if (entries.length === 0) {
    return open + close;
  }
  // A list of objects always gets a line each, so changing one shows as one line.
  const objects = list && value.some((v) => typeof v === 'object' && v !== null);
  if (!mustExpand && !objects) {
    const line = inline(value);
    if (indent.length + line.length <= width) {
      return line;
    }
  }
  const deeper = indent + '  ';
  const lines = entries.map(
    ([k, v]) => deeper + (list ? '' : JSON.stringify(k) + ': ') + format(v, deeper, width, false),
  );
  return `${open}\n${lines.join(',\n')}\n${indent}${close}`;
}

function inline(value) {
  if (typeof value !== 'object' || value === null) {
    return JSON.stringify(value) ?? 'null';
  }
  if (Array.isArray(value)) {
    return `[${value.map(inline).join(', ')}]`;
  }
  return `{${Object.entries(value)
    .map(([k, v]) => `${JSON.stringify(k)}: ${inline(v)}`)
    .join(', ')}}`;
}

/** Every line of both texts, in order: `{kind: 'same' | 'removed' | 'added', text}`. */
export function diffLines(before, after) {
  const a = before.split('\n');
  const b = after.split('\n');
  let start = 0;
  while (start < a.length && start < b.length && a[start] === b[start]) {
    start++;
  }
  let end = 0;
  while (
    end < a.length - start &&
    end < b.length - start &&
    a[a.length - 1 - end] === b[b.length - 1 - end]
  ) {
    end++;
  }
  const line = (kind) => (text) => ({ kind, text });
  return [
    ...a.slice(0, start).map(line('same')),
    ...middle(a.slice(start, a.length - end), b.slice(start, b.length - end), line),
    ...a.slice(a.length - end).map(line('same')),
  ];
}

/** Longest common subsequence of the lines between the common start and end. */
function middle(a, b, line) {
  if (a.length === 0 || b.length === 0 || a.length * b.length > MAX_PAIRS) {
    return [...a.map(line('removed')), ...b.map(line('added'))];
  }
  const w = b.length + 1;
  const common = new Uint32Array((a.length + 1) * w); // common[i * w + j]: of a from i, b from j
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      common[i * w + j] =
        a[i] === b[j]
          ? common[(i + 1) * w + j + 1] + 1
          : Math.max(common[(i + 1) * w + j], common[i * w + j + 1]);
    }
  }
  const out = [];
  let i = 0;
  let j = 0;
  while (i < a.length || j < b.length) {
    if (i < a.length && j < b.length && a[i] === b[j]) {
      out.push(line('same')(a[i]));
      i++;
      j++;
    } else if (j === b.length || (i < a.length && common[(i + 1) * w + j] >= common[i * w + j + 1])) {
      out.push(line('removed')(a[i++]));
    } else {
      out.push(line('added')(b[j++]));
    }
  }
  return out;
}

/** Hides unchanged lines further than `context` from a change: `{kind: 'skipped', count}`. */
export function collapse(lines, context = 3) {
  const near = new Uint8Array(lines.length);
  lines.forEach((l, i) => {
    if (l.kind !== 'same') {
      near.fill(1, Math.max(0, i - context), i + context + 1);
    }
  });
  const out = [];
  lines.forEach((l, i) => {
    if (near[i]) {
      out.push(l);
    } else if (out.at(-1)?.kind === 'skipped') {
      out.at(-1).count++;
    } else {
      out.push({ kind: 'skipped', count: 1 });
    }
  });
  return out;
}
