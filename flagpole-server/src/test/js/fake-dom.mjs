// Just enough of a browser's document to build the dashboard's pages in Node
// and send them the events a person causes. Not a real one: no layout, no
// focus rules, only the selectors the dashboard uses.

class FakeElement {
  constructor(tag) {
    this.tagName = tag.toUpperCase();
    this.children = [];
    this.parent = null;
    this.attributes = {};
    this.listeners = {};
    this.style = {};
    this.value = '';
    this.disabled = false;
    this.hidden = false;
    const names = () => (this.attributes.class ?? '').split(' ').filter(Boolean);
    this.classList = {
      contains: (c) => names().includes(c),
      add: (c) => (this.attributes.class = [...new Set([...names(), c])].join(' ')),
      remove: (c) => (this.attributes.class = names().filter((n) => n !== c).join(' ')),
      toggle: (c, on) => (on ? this.classList.add(c) : this.classList.remove(c)),
    };
  }
  get dataset() {
    return { path: this.attributes['data-path'] };
  }
  get textContent() {
    return this.children.map((c) => (typeof c === 'string' ? c : c.textContent)).join('');
  }
  set textContent(text) {
    this.children = [String(text)];
  }
  setAttribute(name, value) {
    this.attributes[name] = String(value);
    if (name === 'disabled' || name === 'hidden') this[name] = true;
  }
  getAttribute(name) {
    return this.attributes[name] ?? null;
  }
  addEventListener(type, listener) {
    (this.listeners[type] ??= []).push(listener);
  }
  append(...nodes) {
    for (const n of nodes) {
      if (n instanceof FakeElement) n.parent = this;
      this.children.push(n instanceof FakeElement ? n : String(n));
    }
  }
  after(node) {
    node.parent = this.parent;
    this.parent.children.splice(this.parent.children.indexOf(this) + 1, 0, node);
  }
  replaceChildren(...nodes) {
    for (const c of this.children) if (c instanceof FakeElement) c.parent = null;
    this.children = [];
    this.append(...nodes);
  }
  remove() {
    if (this.parent) this.parent.children = this.parent.children.filter((c) => c !== this);
    this.parent = null;
  }
  hasChildNodes() {
    return this.children.length > 0;
  }
  matches(selector) {
    return selector.split(',').some((part) => {
      const [, tag, cls, path] = /^(\w+)?(?:\.([\w-]+))?(?:\[data-path(?:="(.*)")?\])?$/.exec(part.trim());
      return (
        (!tag || this.tagName === tag.toUpperCase()) &&
        (!cls || this.classList.contains(cls)) &&
        (!part.includes('[data-path') || (path === undefined ? 'data-path' in this.attributes : this.attributes['data-path'] === path))
      );
    });
  }
  querySelectorAll(selector) {
    return this.children
      .filter((c) => c instanceof FakeElement)
      .flatMap((c) => [...(c.matches(selector) ? [c] : []), ...c.querySelectorAll(selector)]);
  }
  querySelector(selector) {
    return this.querySelectorAll(selector)[0] ?? null;
  }
  closest(selector) {
    return this.matches(selector) ? this : (this.parent?.closest(selector) ?? null);
  }
  /** Still part of the page whose root is `root`? */
  isIn(root) {
    return this === root || Boolean(this.parent?.isIn(root));
  }
  fire(type) {
    for (const listener of this.listeners[type] ?? []) listener({ target: this, preventDefault() {} });
  }
  /** What a person does: type into a field. */
  type(text) {
    this.value = text;
    this.fire('input');
  }
  focus() {
    globalThis.document.activeElement = this;
  }
  scrollIntoView() {}
}

export function install() {
  // Messages disappear after seconds; don't keep the tests waiting for that.
  const real = globalThis.setTimeout;
  globalThis.setTimeout = (f, ms) => real(f, ms).unref();
  const byId = {};
  globalThis.document = {
    createElement: (tag) => new FakeElement(tag),
    getElementById: (id) => (byId[id] ??= new FakeElement('div')),
    activeElement: null,
  };
  globalThis.location = { origin: 'http://localhost', hash: '' };
  globalThis.CSS = { escape: (s) => s };
}
