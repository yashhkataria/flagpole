# Build notes

One entry per phase, written before the phase is tagged. Every field is
required; write "none" only when that is true.

## Template

### Phase N: <name> (<date>)
- **What I built:**
- **Key decision and why:**
- **Trade-off I accepted:**
- **Something that broke and how I fixed it:**
- **Interview question this phase prepares me for (and my answer):**
- **Numbers recorded (if any):**

## Entries

### Phase 0: Project setup (2026-12-13)
- **What I built:** A Gradle 9.9.4 multi-module build (Kotlin DSL, version
  catalog, wrapper with a pinned checksum) with four modules on a Java 25
  toolchain: `flagpole-core` and `flagpole-sdk-java` as plain libraries,
  `flagpole-server` and `demo-calculator` on Spring Boot 4.2.0 (web and
  actuator only, bound to 127.0.0.1, virtual threads, problem details, ECS
  JSON logs). `deploy/compose.yaml` runs `postgres:18.7-alpine` and
  `redis:8.12.2-alpine` with health checks and named volumes on localhost
  ports. A Makefile (`help`, `tools`, `up`, `down`, `test`, `lint`, `build`),
  `scripts/check-tools.sh`, Spotless with google-java-format, a GitHub
  Actions workflow, README, docs/setup.md, MIT license and the seed file
  `flags/calc-multiply.json`. Placeholder code with real tests:
  `FlagKeys` (the key pattern from design section 3, 12 table-driven cases)
  and a boot-and-health test for each Spring app (14 tests).
- **Key decision and why:** The module boundaries are enforced by the
  build, not just by convention. `flagpole-core`'s `check` fails if it has
  any runtime dependency, and `flagpole-sdk-java`'s fails if anything other
  than core and Jackson reaches its runtime classpath (tested by adding
  AssertJ, which it rejected). The SDK runs inside other teams' apps, so a
  stray Spring or Guava dependency would become their version conflict.
  Also: Jackson 3 (`tools.jackson`) in the SDK, because Spring Boot 4 uses
  it, so an app with both carries one Jackson, not two.
- **Trade-off I accepted:** google-java-format pinned at 1.36.1 instead of
  the newest 1.37.0 (see below), and Spring dependency versions come from
  the Boot BOM as a Gradle `platform()` rather than the
  `io.spring.dependency-management` plugin: one less plugin and standard
  Gradle semantics, but core and SDK pin Jackson and JUnit themselves, so
  they must be bumped together with Boot.
- **Something that broke and how I fixed it:** (1) Docker Desktop hung
  every `docker` call with a 500 error: its Linux VM process had died days
  earlier while the host-side processes kept dialing it (`no route to host
  192.168.65.7:2376`), and clicking the app only focused the stuck instance.
  A clean quit and relaunch fixed it (engine up in 3 s), and
  `check-tools.sh` now limits `docker info` to 10 s so `make tools` reports
  a dead daemon instead of hanging. (2) google-java-format 1.37.0 throws an
  `InvocationTargetException` inside Spotless 8.12.0 on both JDK 25 and 27,
  even with the `--add-exports` flags on the Gradle daemon, while 1.36.1
  works; a misleading detail was that Gradle's build cache replayed the
  old failure (`FROM-CACHE`), so a fix looked like it didn't work until I
  reran with `--no-build-cache --rerun-tasks`. (3) A dependency-guard
  task referenced a script-level value and broke the configuration cache;
  moved the value inside the task. (4) `by tasks.registering` is deprecated
  for Gradle 10; switched to `tasks.register(...)`.
- **Interview question this phase prepares me for (and my answer):** "Why
  split the project into modules instead of one Spring Boot app?" The SDK
  is embedded in other people's applications, so it must not drag in
  Spring, a web server or our database driver; it needs only the evaluation
  logic and a JSON parser. Putting evaluation in a pure `flagpole-core`
  that both server and SDK share means the dashboard's "try it" and every
  client compute exactly the same result from the same code, and the build
  enforces the boundary so it can't erode quietly.
- **Numbers recorded (if any):** MacBook Air (Apple silicon), JDK 25.0.5.1,
  Docker 29.8.2.
  - `make up`: 54.7 s cold (includes pulling both images), 5.3 s warm
    (5.26 s and 5.24 s over two runs) until both containers are healthy.
  - `make test` from clean, first run in the session: 23.5 s (includes
    starting the Gradle daemon); 4.9 s in a fresh copy of the repo with a
    single-use daemon and dependencies already in `~/.gradle`.
  - `make build` (compile, lint, 14 tests, dependency guards, jars): 3.2 s
    from clean with a warm daemon, 5.4 s in a fresh copy with a cold
    daemon, 0.5 s when nothing changed.
  - Startup to "Started" (3 runs each): flagpole-server 0.71 / 0.65 /
    0.66 s, demo-calculator 0.74 / 0.66 / 0.66 s.
  - Executable jars: 22.3 MB each (server and demo); `flagpole-core` jar
    1.6 KB.

### Phase 1: Evaluation engine (2026-12-19)
- **What I built:** The whole evaluation engine in `flagpole-core`, still
  with zero runtime dependencies: the flag model as records (sealed `Serve`,
  `FlagValue`, `AttributeValue` and `Reason`), `EvalContext` with a builder,
  all 14 operators (`in` over strings, numbers and booleans; prefix, suffix
  and substring; numeric comparisons; a strict SemVer 2.0 parser and
  comparator; haversine `withinRadiusKm`), MurmurHash3 x86_32 and the
  `Bucketer`, a `Validator` that returns every problem with its path, and
  `PreparedFlag` + `Evaluator`, which follow design section 4 and never
  throw. `testdata/bucketing-vectors.json` has 64 cases (Hindi, Arabic,
  CJK, emoji, a combining accent) and 10 raw hashes, generated by an
  independent implementation (Python `mmh3` 5.3.2) through
  `scripts/gen-bucketing-vectors.py`. JMH benchmarks run with `make bench`.
  290 table-driven tests in core.
- **Key decision and why:** Prepare once, evaluate many times. A
  `PreparedFlag` is built when a flag changes: target lists become a hash
  map, `in` values a hash set, numbers and semvers are parsed, and every
  result that doesn't depend on the user (off, targets, fixed rule
  matches, fallthrough) is built ahead of time. Evaluation then only reads
  it, so the common paths allocate nothing and it is safe to share across
  threads. Measured: the same demo path costs 21 ns and 0 bytes prepared
  versus 1,277 ns and 8 KB when prepared on every call. A second decision
  with the same aim: the model keeps operators and flag types as text, so a
  bad document still becomes objects and the Validator can say where it is
  wrong (`rules[1].conditions[0].operator: unknown operator "regex"`).
- **Trade-off I accepted:** A condition's outcome has three values (match,
  no match, inapplicable) instead of a boolean, so `negate` can't turn a
  missing or wrongly typed attribute into a match; slightly more code in
  every operator. SemVer and rollout paths still allocate (368 B for the
  20% rollout: parsing the user's app version and building the hash input);
  caching the parsed version in `EvalContext` would remove most of it, but
  the paths are already 5-10x under the 1 µs target, so I left it.
  `bucketBy` only takes string attributes, giving up bucketing by a number
  so that every language hashes the same bytes.
- **Something that broke and how I fixed it:** (1) A seeded fuzz test
  (10,000 random, mostly broken flags) made the Validator throw a
  `NullPointerException`: `Set.of(...).contains(null)` throws, unlike
  `HashSet`. Fixed with a null check, and `PreparedFlag.prepare` now also
  catches anything unexpected and reports the flag as malformed, so "never
  throws" holds even for a bug. (2) A test method named `demoFlag(...)`
  hid the imported `demoFlag()` fixture, so the evaluator tests didn't
  compile; my quiet Gradle output plus old XML reports made the other
  suites look green. I now delete old reports before counting. (3) After
  that, 51 evaluator tests failed because my test rules used the id `"r"`,
  which the Validator rightly rejects (ids need 2+ characters); the
  `match` test helper now asserts the test flag is valid first. (4) The
  version-catalog names `jmh` and `jmh-plugin` clashed (Gradle made `jmh`
  a group), renamed to `jmh-core` and `jmh-gradle-plugin`.
- **Interview question this phase prepares me for (and my answer):** "How
  do you make a percentage rollout sticky per user, and safe to ramp up?"
  Hash `flagKey:salt:userId` with MurmurHash3 into one of 100,000 buckets
  and walk the cumulative weights in a fixed order. The same user always
  hashes to the same bucket (sticky, with no stored assignments); the flag
  key and salt in the input make buckets independent across flags (being
  in the first 10% of one flag says nothing about another, measured at
  10% ± 1%); and because the list order never changes, raising `on` from
  10% to 20% only moves bucket boundaries, so everyone who had `on` keeps
  it. Portability comes from shared test vectors produced by an
  independent implementation. And there's no regex operator because a
  user-written regex could be catastrophically slow (ReDoS) inside every
  client app.
- **Numbers recorded (if any):** MacBook Air (Apple silicon), JDK
  25.0.5.1, JMH 1.37, 2 forks, 3 × 1 s warm-up, 5 × 1 s measurement,
  average time with the gc profiler.
  - Demo flag, prepared: targeted user 1.7 ns, Gurugram radius rule 21 ns,
    fallthrough 24 ns, all 0 B/op; Android 20% rollout (semver + hash)
    110 ns, 368 B/op. Target was < 1 µs.
  - 100 rules, only the last matches: 704 ns, 312 B/op.
  - Preparing the demo flag (once per change): 1,251 ns, 7.9 KB.
    Prepare-and-evaluate on every call: 1,277 ns, 8.0 KB/op.
  - Bucketing accuracy over 100,000 ids: every variation within ±0.5
    points for 50/50, 20/80, 1/99, three-way and five-way splits.
  - Tests: 290 in core (292 in the build); core's suite runs in about
    0.5 s of test time; `make bench` takes 1 min 56 s.

### Phase 2: Server, storage and admin API (2026-12-25)
- **What I built:** Flags now live in PostgreSQL and are managed over HTTP.
  Projects (each with `dev` and `prod`, so two owners can use the same flag
  key); the Flyway schema; the write path as one transaction (lock the
  environment, check the version, validate, save, log a numbered change
  event, write the audit entry); the admin API with `If-Match`/`409`/`428`,
  problem details with paths, `X-Actor` and request ids; `POST /evaluate`;
  seed files, export and import; an in-memory snapshot per environment that
  catches up from the change log every 5 s and serves SDKs with
  `ETag`/`304`; cleanup of old change events. The JSON mapping is a new
  module, `flagpole-json`, that the SDK will share.
- **Key decision and why:** Number each environment's changes with a
  counter on its row, incremented under that row's lock, instead of a
  `bigserial`. A `bigserial` number is handed out before commit, so 11 can
  become visible before 10, and a reader that has seen 11 skips 10 forever.
  With the lock, commit order is number order, and "give me everything
  after N" is always complete. A second decision: projects went in now,
  before any SDK or dashboard exists, because they are part of every
  primary key and URL; login can be added on top later (Phase 5A). A third,
  from my review of the first schema: it stored the same configuration JSON
  four times per edit (current row, change event, audit before, audit
  after). Now each version is stored once and never changed, and the rest
  refer to it by number, so copies can't disagree and undo is "save version
  N again". I kept `project_key` in the keys (one-to-many needs a column,
  not a relation table) and kept the change log and audit log apart
  (different readers, numbering and lifetimes).
- **Trade-off I accepted:** Writes to one environment happen one at a time.
  Fine for flags, which are read constantly and changed rarely, but it
  means nothing slow may happen under the lock. Snapshots can be up to 5 s
  behind until Phase 5's Redis doorbell; `POST /evaluate` reads Postgres
  so "save, then try it" is never stale. Reading a flag from Postgres now
  needs a join, and old versions are kept forever.
- **Something that broke and how I fixed it:** (1) Importing 1,000 flags
  took 22 s, about 9 round trips per flag, all while holding the locks, so
  a kill switch would have waited (and timed out). Now each table gets one
  `INSERT ... SELECT FROM jsonb_to_recordset(...)` whatever the number of
  flags: 0.7-1.8 s on the same busy machine. (2) A lock timeout answered 500 instead of 503: Spring has
  no exception for Postgres' `55P03`, so it arrived as an "uncategorized"
  error; the test that holds a lock found it. (3) With Postgres frozen, a
  request waited 5 s, not the 3 s I had configured, because Hikari's
  connection check has its own timeout. (4) Exporting without the bucketing
  salt would have reshuffled every rollout on import; caught while planning.
- **Interview question this phase prepares me for (and my answer):** "Where
  do you use optimistic and pessimistic locking, and why both?" Optimistic
  for people: someone opens a flag, thinks for five minutes and saves. You
  can't hold a database lock that long, so the save carries the version it
  was based on and gets 409 if it changed. Pessimistic for the write itself:
  every write in an environment needs the next sequence number, so
  conflicts are certain, not rare; a row lock held for milliseconds is
  simpler than retrying. Flag-level changes lock all environments, always
  in id order, so two of them can't deadlock.
- **Numbers recorded (if any):** MacBook Air (Apple silicon, 10 cores), JDK
  25.0.5.1, PostgreSQL 18.7 in Docker Desktop, `make measure`
  on a quiet machine (2026-12-30), two runs.
  - Config update over HTTP, 1 writer: p50 2.2-2.3 ms, p99 4.5-6.0 ms
    (n = 1,000).
  - 20 writers on one environment: p50 34-35 ms, p99 49-69 ms, 531-567
    writes/s. They queue for the same row lock, so most of it is waiting.
  - Storing each version once, compared with the first schema in alternating
    runs: database after 1,000 flags and 3,300 edits 7.7 MB instead of
    16 MB; write speed the same within noise (531-567 vs 560-586 writes/s).
  - Import of 1,000 flags: 0.33-0.35 s (the 22 s before the fix was measured
    on a busy machine, so the two aren't directly comparable).
  - Snapshot with 1,000 copies of the demo flag: 799 KB; full download p50
    0.28 ms, p99 0.90 ms; unchanged (`304`) p50 0.09 ms, p99 0.28 ms
    (measured before the schema change, which doesn't affect them).
  - The first runs shared the Mac with a kind cluster using up to 9 of its
    10 cores, and one writer's p50 was 21-23 ms: check the load before
    trusting a benchmark.
  - Tests: 356 in the build (47 in the server, most against a real
    Postgres); the server suite takes about 15 s.

### Phase 3: Java SDK (2026-12-30)
- **What I built:** `flagpole-sdk-java`: an app downloads its flags once,
  answers from memory, and checks for changes in the background with
  `If-None-Match`. States, change listeners, a startup wait, `close()`. The
  server now refreshes its snapshots right after a save, and its ETag
  includes a fingerprint of the content. `make publish-local` makes the SDK
  importable, and a small calculator outside this repository imports it.
- **Key decision and why:** The test app is not part of this repository (my
  correction to the plan). Inside one build, Gradle links the modules
  directly, so a dependency missing from the published library would go
  unnoticed. A second decision: strict in, tolerant out. The server rejects
  unknown fields in what people write, because they are typos; the SDK skips
  them, because they come from a newer server and apps can't be upgraded
  together with it. A flag it can't understand falls back alone.
- **Trade-off I accepted:** Polling: a change takes up to one interval to
  arrive, and every app downloads all flags again when one changes
  (streaming in Phase 5 fixes both). An app can be behind, but never down.
  Several edits between two polls reach a listener as one change.
- **Something that broke and how I fixed it:** Three traps found before they
  could bite, each now covered by a test. (1) Java's `HttpRequest.timeout`
  stops counting when the response headers arrive: a server that froze
  mid-body was still hanging after 6 s with a 1 s timeout. The SDK limits
  the whole download itself. (2) The ETag was only the change number, so
  after a database reset the same number could mean different flags and
  apps would keep the old ones. (3) A location of 999 threw an exception
  while building the context, inside the app's own code; it now counts as
  missing.
- **Interview question this phase prepares me for (and my answer):** "How do
  you design an SDK that can't take down its host?" It answers from an
  immutable map behind one volatile reference, so a check takes no lock and
  no network call. Everything that can fail or hang (downloads, the app's
  own listeners) runs on background threads, with a limit on every wait and
  queue. Without fresh data it uses the last known flags, without any data
  the caller's default. It retries with backoff and jitter so that recovering
  servers aren't flooded, and it brings only Jackson along.
- **Numbers recorded (if any):** MacBook Air (Apple silicon, 10 cores), JDK
  25.0.5.1, `make measure`, two runs, with a kind cluster also running
  (load about 3).
  - From sending a change to the SDK using it, 1 s poll, 20 clients with
    1,000 flags each: p50 0.59-0.60 s, p99 0.94-0.97 s, max 1.01 s
    (n = 300 per run).
  - SDK memory with 1,000 flags: 4.2-4.3 MB per client.
  - The refresh after every save doesn't slow saving: 1 writer p50
    2.2-2.3 ms, 20 writers 529-549 writes/s (Phase 2: 2.2-2.3 ms, 531-567).
  - Outside calculator at a 1 s poll: kill switch in effect after 0.65 s;
    with the server killed it kept answering 12; started without a server it
    answered 7 (its default) and recovered by itself.
  - Tests: 389 in the build (23 in the SDK, 51 in the server, one of them the
    real SDK against the real server).

### Phase 4: Dashboard (2026-12-30)
- **What I built:** A web page, served by the server, where a project owner
  creates flags, edits targeting (named users, rules, percentage sliders),
  tries a user, uses the kill switch, reads the history and undoes changes.
  It is plain HTML, CSS and JavaScript and uses only the admin API.
- **Key decision and why:** What to do when two people edit the same flag.
  The design only had a reload button, which throws your work away. The page
  keeps your edits and merges them with the other person's, part by part
  (switch, named users, rules, everyone else): a part only one of you changed
  keeps that change. The server's `If-Match` check still decides; the page
  only makes the 409 something a person can act on. A second decision, from
  my review: no built-in attributes. The SDK had `.platform()`, `.city()`
  and so on, and the dashboard suggested only those. Custom names already
  worked, but it looked like a fixed list, and anyone needing another one
  would have come to us. Now every name is the app's own, only the kind of
  value matters, and a test proves that none of it is ever sent to us. Keys
  and values are also never changed or corrected, not even a trailing
  space: guessing what an app meant would be wrong for some app.
- **Trade-off I accepted:** No framework and no build step: nothing to
  install or update, and it runs inside a cluster without internet, but
  updating the page is written by hand. It would stop paying off if the
  dashboard grew several times larger. The page itself has no automated
  browser tests, only a checklist (docs/setup.md); its logic does.
  Free attribute names mean a typo is silent: the rule just doesn't match.
- **Something that broke and how I fixed it:** All found by clicking through
  it. (1) My first "keep my edits" saved my whole copy on top of the other
  person's version, so saving a list of users would have turned a flag back
  on that someone had just killed. Now only the parts I changed are mine, and
  a test covers exactly this. The settings tab had the same mistake. (2) A
  name in Hindi couldn't save anything, because browsers refuse such text in
  a header, and the server garbled accented names from curl. Names now
  travel as UTF-8. (3) "Nothing was saved" when the server didn't answer was
  a guess: the save may have worked and only the answer got lost. The page
  now says it may not have been saved, and recognises its own save later
  instead of reporting a conflict with yourself. (4) I couldn't save a rule
  with my mouse, though every test passed. Leaving the key box redrew the
  form, and that happens between the mouse button going down and up: the
  values box or the Save button I was clicking on was replaced and never got
  the click. The earlier checks had pressed buttons from a script. Edits now
  replace only what they must, Save is one lasting button, and tests send
  the page the events of a real click (page.test.mjs).
  (5) After that fix saving still failed for me, in Brave. `GET /flags/{key}`
  sent the flag's own version as its `ETag`, but its body also contains the
  targeting of every environment. After a targeting change the ETag stayed
  the same, so the server told the browser "304, keep your copy": the page
  showed the old state, and every save from it got a 409. The page then
  loaded the same old copy again and said nothing. The test browser never
  got a 304, so it couldn't show this; my server's request log did (304 next
  to 409), and so did driving a separate Brave. Now the admin API sends no
  ETag and `no-store`, and the page always reports a refused save.
- **Interview question this phase prepares me for (and my answer):** "How do
  you stop two users overwriting each other in a web app?" Every
  configuration has a version; the page sends the one it started from, and
  the server refuses the save if it isn't the latest. That is the safety.
  Then a person needs a way out: show who changed what, keep their work, and
  do a three-way merge (their version, mine, and the one we both started
  from). With only two versions you can't tell "I left this alone" from "I
  want it back the way it was".
- **Numbers recorded (if any):** MacBook Air (Apple silicon, 10 cores).
  - The whole dashboard is 96 KB, uncompressed, with no packages.
  - Listing 1,000 flags: 12 ms p50, 145 KB; drawing them takes under 50 ms,
    searching 2-46 ms.
  - A rule for 20% of iOS users made in the dashboard: the outside
    calculator multiplied for 56 of 300 (18.7%). It also followed the kill
    switch and the undo.
  - Tests: 410 in the build (65 in the server), and 30 for the JavaScript (0.1 s),
    including 16,000 random slider moves that always sum to 100%.

### Phase 5: Real-time streaming and multiple replicas (2026-12-30)
- **What I built:** Apps keep one connection open and get each change the
  moment it is saved (server-sent events). Several servers tell each other
  through Redis that something changed. After a broken connection an app says
  which change it had last and gets exactly what it missed. `make replicas`
  runs two servers behind HAProxy.
- **Key decision and why:** Redis is only a doorbell. Its pub/sub delivers a
  message at most once: whoever isn't connected never hears it. So the
  message says "look at Postgres", and Postgres' gap-free numbered log says
  what changed. A lost message costs up to 5 s, never a change. A second
  decision: a random id per database in front of every number, because "41"
  in a new database is a different change 41.
- **Trade-off I accepted:** An open connection per app costs memory (about
  120 KB each) and a limit per server (5,000), where polling cost nothing
  between requests. In return changes take milliseconds instead of up to a
  minute, and a kill switch works at once. Saving got 3-5% slower.
- **Something that broke and how I fixed it:** (1) Tried before writing any
  code: sending to all apps from one thread stops for everyone when one app
  stops reading. Now each connection has its own small queue and virtual
  thread, and a full queue means disconnect. (2) Also tried first: Spring's
  graceful shutdown waits for running requests, and streams never end, so it
  gave up after its time limit. Streams are now closed before the web server
  stops. (3) After noticing a missed change the SDK forgot its position, and
  its next poll could have taken older flags from a server that was behind;
  a test found it. (4) After an outage the SDK took 5 s to reconnect, because
  failures of the previous outage still counted; killing servers one after
  the other showed it. (5) Every save built the full 800 KB download on every
  server although nobody asked for it any more; now it is built when needed.
  (6) CI failed although everything passed here: a test allowed 0.4 s of
  silence, and GitHub's busier machine paused for longer. Overloading my Mac
  with 60 busy loops showed the same failure once in 5 runs; with more room
  it passed 9 of 9. Tests about time need limits far from normal pauses.
- **Interview question this phase prepares me for (and my answer):** "How do
  you push updates to thousands of clients across several servers without
  losing any?" Separate the signal from the data. The data is a numbered log
  in the database, written in the same transaction as the change. The signal
  may get lost, because every server also checks the log regularly. Clients
  remember their last number, so a broken connection, a crashed server or a
  repeated message are all handled the same way: "give me everything after
  N", and anything not newer than N is ignored.
- **Numbers recorded (if any):** MacBook Air (Apple silicon, 10 cores), JDK
  25.0.5.1, `make measure` with both servers, Postgres, Redis and the apps on
  this one Mac (load 4-6, a kind cluster also running). Delays run from
  sending the save to the app using it.
  - Stream, 1 app: p50 3.7-4.8 ms, p99 13.5-14.2 ms (n = 300). Phase 3's 1 s
    poll: p50 620-670 ms.
  - Stream, 100 apps: p50 6.9-7.4 ms, p99 15-23 ms (n = 6,000).
  - 100 apps on the other server, through Redis: p50 9-10 ms, p99 115-118 ms
    (n = 6,000; the p99 is a single slow change out of 60).
  - Killing servers while flags kept changing (`kill -9` and normal stops of
    each, then Redis frozen and back): 404 changes, all 404 reached the
    outside calculator, each once and in order. Longest wait 4.6 s, with
    Redis frozen.
  - 2,000 idle streams: 119-120 KB of heap each.
  - Saving, alternating with Phase 4's build: 1 writer p50 2.3 vs 2.3 ms, 20
    writers 528-530 vs 556-563 writes/s.
  - Tests: 436 in the build (37 in the SDK, 78 in the server) and
    30 for the JavaScript.
