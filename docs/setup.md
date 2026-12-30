# Setup

## Required tools

| Tool | Version | Install (macOS) | Notes |
|---|---|---|---|
| JDK | 25 | `brew install --cask temurin@25` | Gradle's toolchain needs a JDK 25 it can find; it does not download one. |
| Docker | Desktop with Compose v2 | https://docs.docker.com/get-docker/ | Runs PostgreSQL and Redis. |
| Node | 22 or newer, optional | `brew install node` | Only for `make test-ui` (the dashboard's JavaScript tests). No packages. |
| make | any (3.81 works) | `xcode-select --install` | |

Gradle itself is not needed: use `./gradlew` (the wrapper, Gradle 9.9.4,
checksum pinned in `gradle/wrapper/gradle-wrapper.properties`).

Later phases also need `kind`, `kubectl`, `helm` (Phase 8) and `k6`
(Phase 8): `brew install kind kubectl helm k6`.

Run `make tools` to check everything. It exits non-zero if a required tool
is missing, or if the Docker daemon doesn't answer within 10 seconds.

## First run

```bash
git clone <repo-url> flagpole && cd flagpole
make tools
make up      # PostgreSQL 18 on 127.0.0.1:5432, Redis 8 on 127.0.0.1:6379
make build
```

`make down` stops the containers and keeps their data volumes. To delete
the data too: `docker compose -f deploy/compose.yaml down -v`.

## Running the server

`make up`, then `make server` in its own terminal; `make demo-api` walks a
flag through its life. The integration tests start their own throwaway
Postgres with Testcontainers, so `make test` needs Docker running but not
`make up`. `make test-unit` runs only the tests that don't need Docker.

## Checking the dashboard by hand

After changing the dashboard, run `make test-ui`, then walk through this
with `make server` running. Use the mouse to move between boxes and to press
buttons: scripts and the Tab key miss mistakes that a click finds. Use your
everyday browser, and reload after each save: what you saved must still be
there. To see edits without a restart, start it with
`./gradlew :flagpole-server:bootRun --args='--spring.web.resources.static-locations=file:flagpole-server/src/main/resources/static/'`
and reload the page.

1. **Flags:** open http://127.0.0.1:8080, type your name, create a project,
   then an on/off flag and a text flag. Search finds them by key and by
   description.
2. **Targeting:** add a rule without values and save: the problem appears at
   the field. Fix it, choose a percentage split, set 20%, save. Reorder two
   rules, remove one, discard.
   Use a key of your own, such as `city` or `plan`, in a condition.
3. **Try it:** a user the rule matches, one it doesn't, and one without a
   user id.
4. **Kill switch:** turn the flag off from the list and from its page. Apps
   follow within their check interval.
5. **History:** open an entry, compare, go back to an older version.
6. **JSON:** break the JSON (saving is off), misspell a field (the server
   says which), fix it.
7. **Two people:** open the flag in two tabs. Edit named users in one; turn
   the flag off in the other. Within 5 s the first tab says so. "Continue
   with both", save: your users are saved and the flag stays off.
8. **prod:** the page turns red, and saving shows the changes and asks.
9. **Leaving:** with unsaved edits, click another flag, another environment,
   and close the tab: each asks first.
10. **Server down:** stop the server: the page says so and keeps your edits.
    Start it again and save.
11. **Archive:** only works after typing the key; the flag's page then can't
    be edited, and its history is still there.
12. Repeat 1 and 2 in a narrow window, and with the system's dark mode.

## Running two servers

`make up`, then `make replicas`: two servers on the same Postgres and Redis,
behind HAProxy on http://127.0.0.1:8090. Point an app at that address, change
a flag in the dashboard there, and kill either server (the script prints the
commands): the app keeps following. Ctrl+C stops everything. It uses the same
database as `make server`; the two can run at the same time.

## Trying the SDK from another app

`make publish-local` puts the SDK in `~/.m2`; the README shows how an app
imports it. Run it again after changing the SDK, then rebuild the app.
`make measure` measures the server and the SDK in a throwaway database.

## Formatting

Java code follows google-java-format, checked by Spotless as part of
`make build` and `make lint`. Fix formatting with `./gradlew spotlessApply`.

## Troubleshooting

- **`make tools` says the Docker daemon did not answer.** Restart Docker
  Desktop (Docker menu → Restart) and wait until it shows "Engine running".
- **Gradle says no compatible toolchain was found for Java 25.** Install
  JDK 25 (above). On macOS, `/usr/libexec/java_home -v 25` must print a path.
- **Port 5432 or 6379 is already in use.** Set `POSTGRES_PORT` or
  `REDIS_PORT` before `make up`, e.g. `POSTGRES_PORT=55432 make up`.
