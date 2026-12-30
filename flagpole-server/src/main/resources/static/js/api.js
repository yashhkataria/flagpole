// Calls the admin API (docs/design.md, section 9). The dashboard has no other
// way to change anything, so the server's checks always apply.

const ROOT = '/api/v1/projects';
const TIMEOUT_MS = 10_000;

/** A failed call. `status` is 0 if the server couldn't be reached. */
export class ApiError extends Error {
  constructor(status, problem) {
    super(problem.detail ?? problem.title ?? `HTTP ${status}`);
    this.status = status;
    /** Validation problems: `{path, message}`. */
    this.errors = problem.errors ?? [];
  }

  /** Someone saved a newer version first. */
  get isConflict() {
    return this.status === 409;
  }
}

// AUTH: the signed-in user replaces this name (Phase 5A).
let actor = '';
export function setActor(name) {
  actor = name.trim();
}

/** Headers only carry bytes: the name's UTF-8 bytes, one character each. */
function headerText(text) {
  return String.fromCharCode(...new TextEncoder().encode(text));
}

async function call(method, path, { body, ifMatch } = {}) {
  const headers = { Accept: 'application/json' };
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (ifMatch !== undefined) {
    headers['If-Match'] = `"${ifMatch}"`;
  }
  if (actor) {
    headers['X-Actor'] = headerText(actor);
  }
  let response;
  let text;
  try {
    response = await fetch(ROOT + path, {
      method,
      headers,
      cache: 'no-store', // an old answer would show old targeting and make every save fail
      body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    text = await response.text();
  } catch {
    // A lost answer to a save doesn't prove it wasn't saved, so don't say so.
    const detail =
      method === 'GET'
        ? 'The FlagPole server isn’t answering.'
        : 'The FlagPole server didn’t answer, so this may not have been saved.';
    throw new ApiError(0, { detail });
  }
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    // not from FlagPole itself (a proxy's error page)
  }
  if (!response.ok) {
    throw new ApiError(response.status, json ?? {});
  }
  return json;
}

const at = (...parts) => '/' + parts.map(encodeURIComponent).join('/');
const flagAt = (project, key, ...rest) => at(project, 'flags', key, ...rest);

export const api = {
  projects: () => call('GET', ''),
  createProject: (project) => call('POST', '', { body: project }),
  environments: (project) => call('GET', at(project, 'environments')),

  flags: (project, env) => call('GET', `${at(project, 'flags')}?env=${encodeURIComponent(env)}`),
  createFlag: (project, flag) => call('POST', at(project, 'flags'), { body: flag }),
  flag: (project, key) => call('GET', flagAt(project, key)),
  updateFlag: (project, key, version, changes) =>
    call('PATCH', flagAt(project, key), { body: changes, ifMatch: version }),
  archive: (project, key) => call('DELETE', flagAt(project, key)),

  saveConfig: (project, key, env, version, config) =>
    call('PUT', flagAt(project, key, 'environments', env), { body: config, ifMatch: version }),
  toggle: (project, key, env, enabled) =>
    call('POST', flagAt(project, key, 'environments', env, 'toggle'), { body: { enabled } }),

  history: (project, key, before) =>
    call('GET', `${flagAt(project, key, 'audit')}?limit=20${before ? `&before=${before}` : ''}`),
  flagVersion: (project, key, version) => call('GET', flagAt(project, key, 'versions', version)),
  configVersion: (project, key, env, version) =>
    call('GET', flagAt(project, key, 'environments', env, 'versions', version)),
  evaluate: (project, request) => call('POST', at(project, 'evaluate'), { body: request }),
};
