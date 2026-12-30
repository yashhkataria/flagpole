// Who changed what and when. Opening an entry fetches its two versions and
// compares them; an old version can be saved again, as a new version.

import { api } from './api.js';
import { ask, button, difference, fill, h, toast, when } from './dom.js';
import { describeAction } from './model.js';

const PAGE_SIZE = 20;

export class HistoryTab {
  constructor(page) {
    this.page = page;
    this.el = h('div', null, h('p', { class: 'muted' }, 'Loading…'));
  }

  async show() {
    const { page } = this;
    try {
      const entries = await api.history(page.project, page.flag.key);
      this.list = h('ol', { class: 'history card' }, entries.map((e) => this.entry(e)));
      this.more = h('div');
      fill(this.el, this.list, this.more);
      this.offerMore(entries);
    } catch (e) {
      fill(this.el, h('p', { class: 'card error' }, e.message), button('Try again', () => this.show()));
    }
  }

  offerMore(entries) {
    fill(
      this.more,
      entries.length === PAGE_SIZE &&
        button('Show older', async () => {
          try {
            const older = await api.history(this.page.project, this.page.flag.key, entries.at(-1).id);
            this.list.append(...older.map((e) => this.entry(e)));
            this.offerMore(older);
          } catch (e) {
            toast(e.message, 'error');
          }
        }),
    );
  }

  entry(e) {
    const what = h('span', null, describeAction(e.action));
    const details = h('div', { class: 'entry-body' });
    let loaded = false;
    const el = h(
      'details',
      {
        ontoggle: async () => {
          if (!el.open || loaded) {
            return;
          }
          loaded = true;
          try {
            await this.open(e, what, details);
          } catch (error) {
            loaded = false;
            fill(details, h('p', { class: 'error' }, error.message));
          }
        },
      },
      h(
        'summary',
        null,
        h('strong', null, e.actor),
        ' ',
        what,
        h('span', { class: `badge ${e.env === 'prod' ? 'prod' : ''}` }, e.env ?? 'all environments'),
        h('span', { class: 'muted versions' }, e.fromVersion ? `v${e.fromVersion} → v${e.toVersion}` : `v${e.toVersion}`),
        when(e.at),
      ),
      details,
    );
    return h('li', null, el);
  }

  async open(e, what, details) {
    const { page } = this;
    const get = async (version) =>
      version === null
        ? null
        : e.env
          ? (await api.configVersion(page.project, page.flag.key, e.env, version)).config
          : flagPart(await api.flagVersion(page.project, page.flag.key, version));
    const [before, after] = await Promise.all([get(e.fromVersion), get(e.toVersion)]);
    if (e.env) {
      fill(what, describeAction(e.action, after.enabled));
    }
    fill(
      details,
      e.action === 'flag.archive'
        ? h('p', { class: 'muted' }, 'Apps stopped seeing the flag.')
        : before
          ? difference(before, after)
          : h('p', { class: 'muted' }, 'It started turned off everywhere, unless it was imported with its targeting.'),
      !page.flag.archived &&
        h(
          'div',
          { class: 'actions start' },
          [[e.fromVersion, before], [e.toVersion, after]]
            .filter(([version, content]) => content && version !== this.current(e.env))
            .map(([version, content]) =>
              button(`Go back to v${version}`, () => this.restore(e.env, version, content)),
            ),
        ),
    );
  }

  /** The version in use now: of the flag, or of its targeting in `env`. */
  current(env) {
    const { flag } = this.page;
    return env ? flag.environments[env].version : flag.version;
  }

  async restore(env, version, content) {
    const { page } = this;
    if (page.isDirty()) {
      toast('Save or discard your unsaved changes first.', 'error');
      return;
    }
    try {
      // Compare with what is saved right now, not with what this page last saw.
      const latest = await api.flag(page.project, page.flag.key);
      const now = env ? latest.environments[env] : latest;
      const yes = await ask({
        title: `Go back to version ${version}${env ? ` in ${env}` : ''}?`,
        body: [
          h('p', null, `It is saved again as version ${now.version + 1}; nothing is deleted from the history. This will change:`),
          difference(env ? now.config : flagPart(now), content),
        ],
        confirm: env ? `Go back in ${env}` : 'Go back in all environments',
        danger: env !== 'dev',
      });
      if (!yes) {
        return;
      }
      if (env) {
        await api.saveConfig(page.project, page.flag.key, env, now.version, content);
      } else {
        await api.updateFlag(page.project, page.flag.key, now.version, content);
      }
      toast(`Back to version ${version}, saved as version ${now.version + 1}.`);
      page.adopt(await api.flag(page.project, page.flag.key));
      delete page.tabs.settings;
      page.renderAll();
    } catch (e) {
      const why = e.errors?.length ? e.errors.map((x) => `${x.path}: ${x.message}`).join('; ') : e.message;
      toast(e.isConflict ? 'Someone changed the flag just now. Look at the history again.' : why, 'error');
      if (e.isConflict) {
        this.show();
      }
    }
  }
}

/** What can be changed about a flag itself. */
function flagPart(flag) {
  return { description: flag.description ?? null, variations: flag.variations };
}
