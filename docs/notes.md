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
