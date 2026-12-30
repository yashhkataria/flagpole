// The parts of a flag shared by every environment: description, variations,
// and archiving. Saved separately from the targeting.

import { api } from './api.js';
import { ask, button, difference, field, fill, h, problemList, toast } from './dom.js';
import { variationRows } from './flags-page.js';
import { mergeSettings, route } from './model.js';

export class SettingsTab {
  constructor(page) {
    this.page = page;
    this.base = page.flag; // what the edits are based on
    this.draft = part(page.flag);
    this.latest = null; // someone else's newer version
    this.problems = h('div');
    this.notice = h('div');
    this.saveButton = button('Save settings', () => this.save(), 'primary', { disabled: true });
    this.el = h('div');
  }

  isDirty() {
    return JSON.stringify(this.draft) !== JSON.stringify(part(this.base));
  }

  show() {
    if (!this.el.hasChildNodes()) {
      this.render(); // later calls keep what was typed
    }
  }

  render() {
    const { flag } = this.page;
    const boolean = flag.type === 'boolean';
    const edited = () => (this.saveButton.disabled = !this.isDirty() || this.latest !== null);
    const description = h('input', {
      value: this.draft.description ?? '',
      disabled: flag.archived,
      oninput: () => {
        this.draft.description = description.value.trim() || null;
        edited();
      },
    });
    const rows =
      !boolean &&
      !flag.archived &&
      variationRows(this.draft.variations, (list) => {
        this.draft.variations = structuredClone(list);
        edited();
      });
    fill(
      this.el,
      this.notice,
      h(
        'section',
        { class: 'card' },
        h('h2', null, 'Settings'),
        h('p', { class: 'muted' }, 'Shared by all environments.'),
        field('Description', description),
        h('h3', null, 'Variations'),
        rows
          ? rows.el
          : h('p', null, flag.variations.map((v) => h('code', { class: 'chip' }, boolean ? v.key : `${v.key}: ${v.value}`))),
        boolean && h('p', { class: 'muted' }, 'An on/off flag always has these two.'),
        this.problems,
        !flag.archived && h('div', { class: 'actions start' }, this.saveButton),
      ),
      !flag.archived &&
        h(
          'section',
          { class: 'card danger-zone' },
          h('h2', null, 'Archive this flag'),
          h(
            'p',
            null,
            'Apps stop seeing it, in every environment, and use the default in their code. ',
            h('strong', null, 'This can’t be undone, and the key can’t be used again.'),
          ),
          button('Archive…', () => this.archive(), 'danger'),
        ),
    );
  }

  async save() {
    const sure = this.latest === null && (await this.confirmed());
    if (!sure) {
      return;
    }
    const { page } = this;
    try {
      await api.updateFlag(page.project, page.flag.key, this.base.version, this.draft);
      toast('Settings saved.');
      await this.reload();
    } catch (e) {
      if (e.isConflict) {
        await page.refresh().catch(() => {});
        if (this.latest === null) {
          toast(`Not saved: ${e.message}`, 'error');
        }
      } else {
        fill(this.problems, e.errors?.length ? problemList(e.errors) : h('p', { class: 'error' }, e.message));
      }
    }
  }

  /** Values reach users in every environment, prod included, so ask. */
  async confirmed() {
    return (
      JSON.stringify(this.draft.variations) === JSON.stringify(this.base.variations) ||
      ask({
        title: 'Change the variations?',
        body: [h('p', null, 'This applies to every environment, prod included:'), difference(part(this.base), this.draft)],
        confirm: 'Save for all environments',
        danger: true,
      })
    );
  }

  /** Someone saved the settings while they were being edited here. */
  changedElsewhere(latest) {
    if (this.latest?.version === latest.version) {
      return;
    }
    this.latest = latest;
    this.saveButton.disabled = true;
    const merged = mergeSettings(part(this.base), this.draft, part(latest));
    fill(
      this.notice,
      h(
        'div',
        { class: 'card warn conflict', role: 'alert' },
        h('h2', null, 'These settings changed since you opened them'),
        h('p', null, 'Your edits are still here and nothing was overwritten. This is what they change in the new version:'),
        merged.clashes.length > 0 &&
          h('p', { class: 'warn-text' }, `You both changed ${merged.clashes.join(' and ')}. If you continue, yours replaces theirs.`),
        difference(part(latest), merged.result),
        h(
          'div',
          { class: 'actions' },
          button('Use their version', () => this.reload()),
          button(
            'Continue with both',
            () => {
              // Merged again: they may have typed since the message appeared.
              this.draft = mergeSettings(part(this.base), this.draft, part(latest)).result;
              this.base = latest;
              this.latest = null;
              fill(this.notice);
              this.render();
              this.saveButton.disabled = !this.isDirty();
            },
            'primary',
          ),
        ),
      ),
    );
  }

  /** Starts again from the server's state; targeting edits are kept. */
  async reload() {
    const { page } = this;
    delete page.tabs.settings;
    try {
      page.flag = { ...(await api.flag(page.project, page.flag.key)), environments: page.flag.environments };
    } catch (e) {
      toast(e.message, 'error');
    }
    page.renderAll();
  }

  async archive() {
    const { page } = this;
    const yes = await ask({
      title: `Archive ${page.flag.key}?`,
      body: h('p', null, 'It disappears from dev and prod at once. Make sure no app needs it any more.'),
      confirm: 'Archive for good',
      danger: true,
      typeToConfirm: page.flag.key,
    });
    if (!yes) {
      return;
    }
    try {
      await api.archive(page.project, page.flag.key);
      page.adopt(page.flag); // unsaved edits have no use now
      delete page.tabs.settings;
      toast(`${page.flag.key} is archived.`);
      location.hash = route(page.project, page.env);
    } catch (e) {
      toast(e.message, 'error');
    }
  }
}

function part(flag) {
  return { description: flag.description ?? null, variations: structuredClone(flag.variations) };
}
