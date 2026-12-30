-- Design section 7. The same column name means the same thing in every table:
-- project_key, env_id, flag_key.
--
-- Every version of a flag and of a configuration is stored once, in
-- flag_versions and flag_config_versions, and never changed. Everything else
-- (the current state, the change log, the audit log) refers to a version by
-- its number instead of holding a copy.

CREATE TABLE projects (
    project_key text PRIMARY KEY,
    name        text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- "sequence" numbers the changes of one environment. It is only incremented
-- while holding this row's lock, so commit order equals sequence order.
CREATE TABLE environments (
    project_key text NOT NULL REFERENCES projects,
    env_id      text NOT NULL,
    name        text NOT NULL,
    sequence    bigint NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_key, env_id)
);

-- What never changes about a flag, and which version is current.
CREATE TABLE flags (
    project_key text NOT NULL REFERENCES projects,
    flag_key    text NOT NULL,
    type        text NOT NULL,
    salt        text NOT NULL,
    version     integer NOT NULL,
    PRIMARY KEY (project_key, flag_key)
);

CREATE TABLE flag_versions (
    project_key text NOT NULL,
    flag_key    text NOT NULL,
    version     integer NOT NULL,
    description text,
    variations  jsonb NOT NULL,
    archived    boolean NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_key, flag_key, version),
    FOREIGN KEY (project_key, flag_key) REFERENCES flags
);

-- Which version of a flag's configuration is current in each environment.
CREATE TABLE flag_configs (
    project_key text NOT NULL,
    flag_key    text NOT NULL,
    env_id      text NOT NULL,
    version     integer NOT NULL,
    PRIMARY KEY (project_key, flag_key, env_id),
    FOREIGN KEY (project_key, flag_key) REFERENCES flags,
    FOREIGN KEY (project_key, env_id) REFERENCES environments
);

-- Rules, targets and fallthrough are one document, validated in Java before
-- it is written.
CREATE TABLE flag_config_versions (
    project_key text NOT NULL,
    flag_key    text NOT NULL,
    env_id      text NOT NULL,
    version     integer NOT NULL,
    config      jsonb NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_key, flag_key, env_id, version),
    FOREIGN KEY (project_key, flag_key, env_id) REFERENCES flag_configs
);

-- The current version must exist. A row and its first version are inserted by
-- one statement, because each refers to the other.
ALTER TABLE flags ADD CONSTRAINT flags_current_version
    FOREIGN KEY (project_key, flag_key, version) REFERENCES flag_versions;
ALTER TABLE flag_configs ADD CONSTRAINT flag_configs_current_version
    FOREIGN KEY (project_key, flag_key, env_id, version) REFERENCES flag_config_versions;

-- The change log replicas and SDKs catch up from. Old rows are deleted.
CREATE TABLE change_events (
    project_key    text NOT NULL,
    env_id         text NOT NULL,
    seq            bigint NOT NULL,
    flag_key       text NOT NULL,
    kind           text NOT NULL CHECK (kind IN ('upsert', 'delete')),
    flag_version   integer NOT NULL,
    config_version integer CHECK ((config_version IS NULL) = (kind = 'delete')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_key, env_id, seq),
    FOREIGN KEY (project_key, env_id) REFERENCES environments,
    FOREIGN KEY (project_key, flag_key, flag_version) REFERENCES flag_versions,
    FOREIGN KEY (project_key, flag_key, env_id, config_version) REFERENCES flag_config_versions
);
CREATE INDEX change_events_created_at ON change_events (created_at);

-- Who did what. env_id is null for a change to the flag itself; flag_key is
-- null for a change to the project. The versions are the configuration's when
-- env_id is set and the flag's otherwise; from_version is null for a creation.
CREATE TABLE audit_log (
    id           bigserial PRIMARY KEY,
    at           timestamptz NOT NULL DEFAULT now(),
    actor        text NOT NULL,
    request_id   text NOT NULL,
    project_key  text NOT NULL,
    flag_key     text,
    env_id       text,
    action       text NOT NULL,
    from_version integer,
    to_version   integer
);
CREATE INDEX audit_log_flag ON audit_log (project_key, flag_key, id DESC);

INSERT INTO projects (project_key, name) VALUES ('default', 'Default');
INSERT INTO environments (project_key, env_id, name)
VALUES ('default', 'dev', 'Development'), ('default', 'prod', 'Production');
