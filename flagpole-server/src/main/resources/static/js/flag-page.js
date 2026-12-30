// One flag in one environment. Holds the unsaved edits, which the Targeting
// and JSON tabs share, and everything about saving them: the server's
// problems, the question before changing prod, and conflicts with others.

import { api } from './api.js';
import { ask, button, difference, fill, h, problemList, toast, toggle } from './dom.js';
import { pretty } from './diff.js';
import { switchFlag } from './flags-page.js';
import { HistoryTab } from './history-tab.js';
import { JsonTab } from './json-tab.js';
import { isConfigShaped, merge, route, sameConfig, snippet, TABS, tidy } from './model.js';
import { SettingsTab } from './settings-tab.js';
import { TargetingTab } from './targeting-tab.js';
import { TryTab } from './try-tab.js';

const TAB_NAMES = { targeting: 'Targeting', try: 'Try it', history: 'History', json: 'JSON', settings: 'Settings' };
const TAB_CLASSES = { targeting: TargetingTab, try: TryTab, history: HistoryTab, json: JsonTab, settings: SettingsTab };

export class FlagPage {
  static async open(project, env, key, tab) {
    return new FlagPage(project, env, await api.flag(project, key), tab);
  }

  constructor(project, env, flag, tab) {
    this.project = project;
    this.env = env;
    this.tabs = {}; // name → tab, created when first shown
    this.adopt(flag);
    this.head = h('div');
    this.nav = h('nav', { class: 'tabs', 'aria-label': 'Flag' });
    this.notice = h('div');
    this.body = h('div');
    // Made once and then only updated: a button replaced while someone is
    // clicking on it never gets the click.
    this.saveStatus = h('span');
    this.showEdits = h('a', null, 'Show them');
    this.saveButton = button(`Save to ${env}`, () => this.save(), 'primary');
    this.saveBar = h(
      'div',
      { class: 'save-bar', hidden: true },
      this.saveStatus,
      this.showEdits,
      button('Discard', () => this.discard()),
      this.saveButton,
    );
    this.el = h('section', null, this.head, this.nav, this.notice, this.body, this.saveBar);
    this.renderHead();
    this.showTab(tab);
  }

  /** Takes the server's state and drops unsaved targeting edits. */
  adopt(flag) {
    this.flag = flag;
    this.saved = flag.environments[this.env];
    this.draft = structuredClone(tidy(this.saved.config));
    this.jsonText = null; // set only while the JSON tab holds text that isn't JSON
    this.errors = [];
    this.conflict = null;
  }

  get variationKeys() {
    return this.flag.variations.map((v) => v.key);
  }

  isDraftChanged() {
    return this.jsonText !== null || !sameConfig(this.draft, this.saved.config);
  }

  isDirty() {
    return this.isDraftChanged() || Boolean(this.tabs.settings?.isDirty());
  }

  // ------------------------------------------------------------------ parts

  renderHead() {
    const { flag, env } = this;
    const code = snippet(flag, this.project, env, location.origin);
    fill(
      this.head,
      h('a', { class: 'back', href: route(this.project, env) }, '← All flags'),
      h(
        'div',
        { class: 'title' },
        h('div', null, h('h1', null, flag.key), h('p', { class: 'muted' }, flag.description)),
        flag.archived
          ? h('span', { class: 'badge' }, 'Archived')
          : h(
              'div',
              { class: 'switch-with-env' },
              h('span', { class: 'muted' }, `in ${env}`),
              toggle(this.saved.config.enabled, `${flag.key} in ${env}`, () => this.flip()),
            ),
      ),
      flag.archived &&
        h('p', { class: 'card warn' }, 'This flag is archived. Apps no longer see it and use their own default. Its history is kept.'),
      !flag.archived &&
        h(
          'details',
          { class: 'code card' },
          h('summary', null, 'Use this flag in your code'),
          h('pre', { tabindex: '0' }, code),
          button('Copy', async () => {
            try {
              await navigator.clipboard.writeText(code);
              toast('Copied.');
            } catch {
              toast('Your browser didn’t allow copying; select the text instead.', 'error');
            }
          }),
        ),
    );
  }

  showTab(name) {
    this.tab = name;
    fill(
      this.nav,
      TABS.map((t) =>
        h(
          'a',
          { href: route(this.project, this.env, this.flag.key, t), 'aria-current': t === name && 'page' },
          TAB_NAMES[t],
        ),
      ),
    );
    this.tabs[name] ??= new TAB_CLASSES[name](this);
    fill(this.body, this.tabs[name].el);
    this.tabs[name].show();
    this.renderSaving();
  }

  /** Call after every edit of the draft. */
  edited() {
    this.renderSaving();
  }

  renderSaving() {
    const onEditor = this.tab === 'targeting' || this.tab === 'json';
    const changed = this.isDraftChanged();
    const broken = this.jsonText !== null;
    this.saveBar.hidden = !changed;
    this.saveStatus.classList.toggle('error', this.errors.length > 0 || broken);
    this.saveStatus.textContent = broken
      ? 'The JSON isn’t complete yet.'
      : this.errors.length > 0
        ? `Not saved: ${this.errors.length === 1 ? '1 problem' : `${this.errors.length} problems`} to fix`
        : `Unsaved changes in ${this.env}`;
    this.showEdits.hidden = onEditor;
    this.showEdits.setAttribute('href', route(this.project, this.env, this.flag.key, 'targeting'));
    this.saveButton.disabled = broken || this.conflict !== null || Boolean(this.saving);
    this.renderNotice();
  }

  renderNotice() {
    const c = this.conflict;
    if (!c) {
      fill(this.notice);
      return;
    }
    const mergeable = this.jsonText === null && isConfigShaped(this.draft);
    const merged = mergeable && merge(this.saved.config, this.draft, c.latest.config);
    fill(
      this.notice,
      h(
        'div',
        { class: 'card warn conflict', role: 'alert' },
        h('h2', null, 'This flag changed since you opened it'),
        h(
          'p',
          null,
          `${c.who} saved version ${c.latest.version} while you were editing version ${this.saved.version}. `,
          'Your edits are still here and nothing was overwritten.',
        ),
        h('h3', null, 'What they changed'),
        difference(this.saved.config, c.latest.config),
        merged
          ? [
              h('h3', null, 'Your edits, on top of theirs'),
              merged.clashes.length > 0 &&
                h('p', { class: 'warn-text' }, `You both changed ${merged.clashes.join(' and ')}. If you continue, yours replaces theirs.`),
              difference(c.latest.config, merged.config),
            ]
          : h('p', null, 'Your JSON has a mistake, so it can’t be combined with their version yet.'),
        h(
          'div',
          { class: 'actions' },
          button('Use their version', () => {
            this.adopt(c.flag);
            this.renderAll();
          }),
          button(
            'Continue with both',
            () => {
              // The next save is based on their version, knowingly.
              this.draft = merged.config;
              this.flag = c.flag;
              this.saved = c.latest;
              this.conflict = null;
              this.errors = [];
              this.renderAll();
            },
            'primary',
            { disabled: !merged },
          ),
        ),
      ),
    );
  }

  renderAll() {
    this.renderHead();
    this.showTab(this.tab);
  }

  // ----------------------------------------------------------------- saving

  async save() {
    const config = tidy(this.draft);
    if (this.env === 'prod') {
      const yes = await ask({
        title: 'Save to prod?',
        body: [
          h('p', null, 'This changes what real users get:'),
          difference(this.saved.config, config),
        ],
        confirm: 'Save to prod',
        danger: true,
      });
      if (!yes) {
        return;
      }
    }
    this.saving = true;
    this.renderSaving();
    try {
      const saved = await api.saveConfig(this.project, this.flag.key, this.env, this.saved.version, config);
      this.saving = false;
      this.adopt(this.withConfig(saved));
      this.renderAll();
      toast(`Saved to ${this.env} as version ${saved.version}.`);
    } catch (e) {
      this.saving = false;
      if (e.isConflict) {
        const tried = this.saved.version;
        await this.refresh().catch(() => {});
        if (this.conflict === null && this.saved.version === tried) {
          toast(`Not saved: ${e.message}`, 'error'); // never refuse without a word
        }
      } else if (e.errors?.length) {
        this.errors = e.errors;
        this.tabs[this.tab].show();
      } else {
        toast(e.message, 'error');
      }
      this.renderSaving();
    }
  }

  async discard() {
    const yes = await ask({
      title: 'Discard your changes?',
      body: h('p', null, `The targeting goes back to version ${this.saved.version}.`),
      confirm: 'Discard',
      danger: true,
    });
    if (yes) {
      this.adopt(this.conflict?.flag ?? this.flag);
      this.renderAll();
    }
  }

  /** The kill switch: works with unsaved edits too, and keeps them. */
  async flip() {
    const before = this.saved;
    const enabled = !before.config.enabled;
    const saved = await switchFlag(this.project, this.flag.key, this.env, enabled);
    if (!saved) {
      return;
    }
    if (!this.isDraftChanged()) {
      this.adopt(this.withConfig(saved));
      this.renderAll();
    } else if (saved.version === before.version + 1 && this.jsonText === null) {
      // Only the switch changed, so the edits simply continue from here.
      this.flag = this.withConfig(saved);
      this.saved = saved;
      this.draft.enabled = enabled;
      this.renderAll();
    } else {
      await this.refresh().catch(() => {});
    }
  }

  withConfig(saved) {
    return { ...this.flag, environments: { ...this.flag.environments, [this.env]: saved } };
  }

  // ------------------------------------------------------- others' changes

  /** Follows changes made elsewhere; with unsaved edits, says so instead. */
  async refresh() {
    if (this.saving) {
      return;
    }
    const latest = await api.flag(this.project, this.flag.key);
    const config = latest.environments[this.env];
    const newConfig = config.version !== this.saved.version;
    const newFlag = latest.version !== this.flag.version;
    if (!newConfig && !newFlag) {
      return;
    }
    if (newFlag && this.tabs.settings?.isDirty()) {
      this.tabs.settings.changedElsewhere(latest);
      return;
    }
    // If the new version is exactly the draft, it is our own save whose answer got lost.
    if (newConfig && this.isDraftChanged() && !sameConfig(config.config, this.draft)) {
      if (this.conflict?.latest.version !== config.version) {
        this.conflict = { flag: latest, latest: config, who: await this.whoSaved(config.version) };
        this.renderSaving();
      }
      return;
    }
    if (newConfig) {
      this.adopt(latest);
    } else {
      this.flag = latest; // description or variations; the edits stay
    }
    delete this.tabs.settings; // built from the old description
    this.renderAll();
  }

  async whoSaved(version) {
    const entries = await api.history(this.project, this.flag.key).catch(() => []);
    return entries.find((e) => e.env === this.env && e.toVersion === version)?.actor ?? 'Someone';
  }

  /** The draft as text, for the JSON tab. */
  draftText() {
    return this.jsonText ?? pretty(isConfigShaped(this.draft) ? tidy(this.draft) : this.draft);
  }

  problems() {
    return this.errors.length > 0 && problemList(this.errors);
  }
}
