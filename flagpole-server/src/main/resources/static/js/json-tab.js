// The draft as raw JSON, with the server's problems next to it.

import { fill, h } from './dom.js';

export class JsonTab {
  constructor(page) {
    this.page = page;
    this.side = h('div', { class: 'side' });
    this.text = h('textarea', {
      class: 'json',
      rows: '28',
      spellcheck: 'false',
      'aria-label': 'Configuration as JSON',
      oninput: () => this.typed(),
    });
    this.el = h(
      'div',
      { class: 'json-tab' },
      h('p', { class: 'muted' }, `The complete targeting of this flag in ${page.env}. To copy it to another environment, paste it there.`),
      h('div', { class: 'json-columns' }, this.text, this.side),
    );
  }

  show() {
    this.text.value = this.page.draftText();
    this.text.disabled = this.page.flag.archived;
    this.showProblems();
  }

  typed() {
    const { page } = this;
    page.errors = [];
    try {
      page.draft = JSON.parse(this.text.value);
      page.jsonText = null;
      this.showProblems();
    } catch (e) {
      page.jsonText = this.text.value;
      this.showProblems(e.message);
    }
    page.edited();
  }

  showProblems(syntax) {
    fill(this.side, syntax && h('p', { class: 'error' }, syntax), this.page.problems());
  }
}
