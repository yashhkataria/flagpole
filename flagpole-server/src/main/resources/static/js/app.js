// The frame around the pages: project, environment and name at the top, and
// the page the address names (#/project/environment/flag/tab) below.

import { api, setActor } from './api.js';
import { ask, button, field, fill, h, openDialog, options, problemList, toast } from './dom.js';
import { FlagPage } from './flag-page.js';
import { FlagsPage } from './flags-page.js';
import { KEY_HINT, KEY_PATTERN, parseRoute, route } from './model.js';

const REFRESH_MS = 5_000;

const bar = document.getElementById('bar');
const main = document.getElementById('page');

let projects = [];
let environments = [];
let shown = null; // the route on screen
let page = null;
let navigation = 0; // counts up, so an old answer can't replace a newer page

const remembered = {
  get: (name) => {
    try {
      return localStorage.getItem(`flagpole.${name}`);
    } catch {
      return null; // storage is blocked: just don't remember
    }
  },
  set: (name, value) => {
    try {
      localStorage.setItem(`flagpole.${name}`, value);
    } catch {
      // same
    }
  },
};

// -------------------------------------------------------------- navigation

export async function go(hash) {
  if (location.hash === hash) {
    await navigate();
  } else {
    location.hash = hash;
  }
}

async function navigate() {
  const wanted = parseRoute(location.hash);
  const samePage =
    shown &&
    page &&
    ['project', 'env', 'flag'].every((k) => shown[k] === wanted[k]) &&
    wanted.flag !== null;
  if (samePage) {
    shown = wanted;
    page.showTab(wanted.tab);
    return;
  }
  if (page?.isDirty()) {
    history.replaceState(null, '', route(shown.project, shown.env, shown.flag, shown.tab));
    const leave = await ask({
      title: 'Leave without saving?',
      body: h('p', null, 'Your changes on this page haven’t been saved.'),
      confirm: 'Leave and lose them',
      danger: true,
    });
    if (!leave) {
      renderBar(); // puts the pickers back
      return;
    }
    page = null;
    location.hash = route(wanted.project, wanted.env, wanted.flag, wanted.tab);
    return;
  }

  const turn = ++navigation;
  page = null;
  try {
    if (!projects.some((p) => p.key === wanted.project)) {
      projects = await api.projects();
    }
    const project = pick(projects, 'key', wanted.project, remembered.get('project'));
    environments = await api.environments(project);
    const env = pick(environments, 'id', wanted.env, remembered.get('env'));
    if (turn !== navigation) {
      return;
    }
    if (project !== wanted.project || env !== wanted.env) {
      if (wanted.project && !projects.some((p) => p.key === wanted.project)) {
        toast(`There is no project “${wanted.project}”.`, 'error');
      }
      history.replaceState(null, '', route(project, env, wanted.project === project ? wanted.flag : null));
      await navigate();
      return;
    }
    remembered.set('project', project);
    remembered.set('env', env);
    shown = wanted;
    renderBar();
    const next = wanted.flag
      ? await FlagPage.open(project, env, wanted.flag, wanted.tab)
      : await FlagsPage.open(project, env);
    if (turn === navigation) {
      page = next;
      document.title = `${wanted.flag ?? projectName(project)} · ${env} · FlagPole`;
      fill(main, page.el);
    }
  } catch (e) {
    if (turn === navigation) {
      showFailure(e, wanted);
    }
  }
}

/** The wanted value if it exists, else the remembered one, else the first. */
function pick(list, key, wanted, last) {
  const has = (v) => list.some((x) => x[key] === v);
  return has(wanted) ? wanted : has(last) ? last : list[0][key];
}

function showFailure(e, wanted) {
  console.error(e);
  fill(
    main,
    h(
      'div',
      { class: 'card empty' },
      h('h2', null, e.status === 404 ? 'Not found' : 'This page didn’t load'),
      h('p', null, e.message),
      e.status === 404 && shown
        ? h('a', { href: route(wanted.project, wanted.env) }, 'Back to the flags')
        : button('Try again', navigate, 'primary'),
    ),
  );
}

// --------------------------------------------------------------------- bar

function projectName(key) {
  return projects.find((p) => p.key === key)?.name ?? key;
}

function renderBar() {
  const { project, env } = shown;
  document.body.classList.toggle('is-prod', env === 'prod');
  const name = h('input', {
    value: remembered.get('actor') ?? '',
    placeholder: 'your name',
    maxlength: '40',
    'aria-label': 'Your name, shown in the history',
    title: 'Shown in the history. Not checked until FlagPole has a login.',
    oninput: () => {
      setActor(name.value);
      remembered.set('actor', name.value);
    },
  });
  fill(
    bar,
    h('a', { class: 'brand', href: route(project, env) }, h('img', { src: 'icon.svg', alt: '' }), 'FlagPole'),
    h(
      'select',
      {
        'aria-label': 'Project',
        value: project,
        onchange: (e) => {
          if (e.target.value === '') {
            e.target.value = project;
            newProject();
          } else {
            go(route(e.target.value, env));
          }
        },
      },
      options([...projects.map((p) => [p.key, p.name]), ['', '+ New project…']], project),
    ),
    h(
      'nav',
      { class: 'envs', 'aria-label': 'Environment' },
      environments.map((e) =>
        h(
          'a',
          {
            href: route(project, e.id, shown.flag, shown.tab),
            class: `env-${e.id === 'prod' ? 'prod' : 'other'}`,
            'aria-current': e.id === env && 'true',
            title: e.name,
          },
          e.id,
        ),
      ),
    ),
    h('label', { class: 'who' }, h('span', null, 'You'), name),
  );
}

function newProject() {
  const key = h('input', { required: true, pattern: KEY_PATTERN, title: KEY_HINT, autocomplete: 'off' });
  const name = h('input', { required: true, maxlength: '100', autocomplete: 'off' });
  const problems = h('div');
  const dialog = openDialog(
    'New project',
    [
      h('p', { class: 'muted' }, 'One app or team, with its own flags and its own dev and prod.'),
      field('Name', name),
      field('Key (used in code, can’t be changed)', key, KEY_HINT),
      problems,
      h(
        'div',
        { class: 'actions' },
        button('Cancel', () => dialog.close()),
        h('button', { class: 'btn primary' }, 'Create project'),
      ),
    ],
    async () => {
      try {
        await api.createProject({ key: key.value.trim(), name: name.value.trim() });
        projects = await api.projects();
        dialog.close();
        toast(`Project “${name.value.trim()}” created.`);
        go(route(key.value.trim(), 'dev'));
      } catch (e) {
        fill(problems, e.errors?.length ? problemList(e.errors) : h('p', { class: 'error' }, e.message));
      }
    },
  );
}

// -------------------------------------------------------------- keep fresh

let refreshing = false;
async function refresh() {
  if (refreshing || !page || document.hidden || document.querySelector('dialog')) {
    return;
  }
  refreshing = true;
  try {
    await page.refresh();
    document.body.classList.remove('is-offline');
  } catch {
    document.body.classList.add('is-offline'); // the bar says so; the page stays as it is
  } finally {
    refreshing = false;
  }
}

setActor(remembered.get('actor') ?? '');
window.addEventListener('hashchange', navigate);
window.addEventListener('beforeunload', (e) => {
  if (page?.isDirty()) {
    e.preventDefault();
  }
});
document.addEventListener('visibilitychange', refresh);
setInterval(refresh, REFRESH_MS);
navigate();
