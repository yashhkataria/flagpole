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
