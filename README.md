# Fake Artist Goes to New York

[![Java CI](https://github.com/echodot69420/fake-artist-webgame/actions/workflows/ci.yml/badge.svg)](https://github.com/echodot69420/fake-artist-webgame/actions/workflows/ci.yml)

A party drawing game for 3–10 players, built with **Spring Boot** and vanilla HTML/CSS/JS.
One player gets the same secret theme as everyone else — except the fake artist,
who is faking it.

## Setup

**Prerequisites:** Java 17+ and Maven. Check with `java --version` and `mvn --version`.

1. **Get the code** (skip if you already have it):

   ```bash
   git clone https://github.com/echodot69420/fake-artist-webgame.git
   cd fake-artist-webgame
   ```

2. **Build the application:**

   ```bash
   mvn clean package
   ```

   This downloads the Spring Boot and WebSocket dependencies through Maven.

## Testing

To run the fast unit tests (`*Test` classes):

```bash
mvn test
```

To run everything, including the Spring-context integration tests (`*IT` classes):

```bash
mvn verify
```

Every test is tagged with the requirement(s) it verifies (`@Tag("FR-14")`), or `NON-REQ`
when it maps to none. Run one requirement's tests with `mvn verify -Dgroups=FR-14`.

`HomePageIT` and `LobbyPageIT` drive the real pages in headless Chromium using
[Playwright](https://playwright.dev/java/). The first run downloads the browser (about 150 MB).
Skip them with `mvn verify -DexcludedGroups=browser`, and skip the timing test with
`-DexcludedGroups=performance`.

### What the tests cover

| Layer | Classes | What they check |
| ----- | ------- | --------------- |
| Unit (`*Test`) | `GameControllerTest`, `LobbyHandler*Test`, `errors/*Test` | Game rules, WebSocket message handling, kick, start, and topic logic, and error mapping, with mocks and no Spring context |
| Integration (`*IT`) | `GameApiIT`, `GameApiErrorIT`, `GameApiMetricsIT`, `FeatureFlagsIT` | The real HTTP API running in Spring: success paths, every error code, metrics, and feature flags |
| Browser (`*PageIT`) | `HomePageIT`, `LobbyPageIT` | The real pages in headless Chromium through Playwright |
| Performance | `HostEndpointPerformanceIT` | `/host` responds in under 500 ms (NFR-11) |

Input validation is tested with **equivalence partitioning** and **boundary
value analysis**. For example, `GameApiErrorIT` checks usernames of 16
characters (accepted) and 17 (rejected), and themes of 20 and 21 characters.
[requirements-traceability.md](requirements-traceability.md) maps every
requirement in [requirements.md](requirements.md) to the tests that verify it.

## Continuous integration workflow

GitHub Actions runs `mvn --batch-mode verify` for every push on both Java 17 and
Java 21. Java 17 is the project baseline, while Java 21 checks compatibility
with a newer LTS runtime. Keep changes small enough to review and verify
independently: run the tests locally, make one focused commit, push it, and
confirm both matrix legs are green before starting the next change. This keeps
incomplete work safe to integrate when it is protected by a disabled feature
flag.

## Dependency lockfile

`lockfile.json` records the exact version and SHA-256 checksum of every direct
and transitive dependency and Maven plugin. The
[maven-lockfile](https://github.com/chains-project/maven-lockfile) plugin
validates it during every build (at the `compile` phase, so `mvn test` and CI
both check it). If a resolved artifact doesn't match, the build fails. This
catches a dependency that was changed without updating the lockfile, or a jar
that was tampered with. Validation needs network access, so it fails under
`mvn -o` (offline).

After adding, removing, or upgrading a dependency in `pom.xml`, regenerate the
lockfile and commit both files together:

```bash
mvn io.github.chains-project:maven-lockfile:5.19.1:generate -DincludeEnvironment=false -DlockfileVersion=2
```

`-DincludeEnvironment=false` leaves out the local OS and Java version, which
would otherwise fail validation on CI's Linux, Java 17 and Java 21 runs. The
lockfile also checksums `pom.xml`, so `.gitattributes` keeps that file (and
the lockfile) on LF line endings on every OS.

## Launch

Run this from the repository root. The server reads `index.html` and
`lobby.html` from the current directory, so launching it from another folder
leaves the pages unavailable.

```bash
java -jar target/fake-artist-1.0.0.jar
```

You should see:

```
Started FakeArtistApplication in ... seconds
```

Then open <http://127.0.0.1:8000> in a browser. After code changes, stop the
server, rebuild with `mvn clean package`, and launch it again.

By default the server listens on `127.0.0.1:8000`, so only this machine can
reach it. Both settings live in `src/main/resources/application.properties`
and can be overridden at launch without editing it:

| Setting | Default | Override |
| ------- | ------- | -------- |
| `server.address` | `127.0.0.1` (this machine only) | `--server.address=0.0.0.0` (all network interfaces) |
| `server.port` | `8000` | `--server.port=9000` |

Environment variables work too (`SERVER_ADDRESS`, `SERVER_PORT`). A
command-line argument wins over an environment variable, which wins over the
properties file.

**Stop the server** with `Ctrl+C` in the terminal.

### Verify it's running

```bash
curl http://127.0.0.1:8000/health   # should return {"status":"ok",...}
```

Or open the interactive API docs (Swagger UI) at <http://127.0.0.1:8000/docs>.
They are generated from the controllers by [springdoc-openapi](https://springdoc.org/),
and the raw OpenAPI 3 spec is at <http://127.0.0.1:8000/v3/api-docs>. Swagger UI
covers the HTTP endpoints only; the WebSocket protocol is documented
[below](#websocket-wslobby).

### Play a quick round

1. Open <http://127.0.0.1:8000>, enter a **username** and a
   **theme** (1–20 characters), and click **Host a game**. Note the 4-letter code.
2. In another browser window (or on another device; see below), open the same
   address, enter a **username** and the **code**, then click **Join**.
3. Both players land in the lobby at `/lobby` with a live player list.
   Everyone stays connected via the WebSocket described below.

> To let players on *other* devices connect, start the server listening on
> every network interface:
>
> ```bash
> java -jar target/fake-artist-1.0.0.jar --server.address=0.0.0.0
> ```
>
> Then have them visit `http://<your-local-IP>:8000`. Anyone on your network
> can reach the server while it runs this way, so stop it when you're done.
> On Windows, allow Java through Windows Defender Firewall if prompted. The
> homepage builds its WebSocket URL from the page host, so no other changes
> are needed.

### Troubleshooting

| Problem | Fix |
| ------- | --- |
| `mvn` is not recognized | Install Maven and ensure it is on `PATH`. |
| `Address already in use` (port 8000) | Another process has the port: stop it, or start with `--server.port=<other port>`. |
| Other devices can't connect | Start with `--server.address=0.0.0.0` (the default only accepts this machine), check that the firewall allows Java, and use this machine's local IP, not `127.0.0.1`. |
| Page loads but the lobby says "Connecting…" | Make sure you're opening `http://127.0.0.1:8000/lobby` through the server, not `lobby.html` as a local file — the WebSocket URL is derived from the page host. |
| Players disappear after ~15 s | Expected: the server drops silent connections. Check the browser console for WebSocket errors. |
| "Game not found" when joining | The server restarted, which wipes all games (state is in memory). Host a new one. |
| Console fills with `GET /health … 404` every 30 s | Local tooling (e.g. OpenCode) probing port 8000, which is also vLLM's default. `GET /health` now answers `200`, so the probes no longer fail. |

## Pages

| Route     | File          | Purpose                                             |
| --------- | ------------- | --------------------------------------------------- |
| `/`       | `index.html`  | Homepage: username, theme, host/join form           |
| `/lobby`  | `lobby.html`  | Lobby: game code, theme, live player list           |
| `/docs`   | generated by springdoc | Interactive API docs (Swagger UI) for the HTTP endpoints |

The homepage stores the session (`code`, `player_id`, `username`, `theme`) in
`sessionStorage` and redirects to `/lobby`, which opens the WebSocket below.

## HTTP API

| Method | Path            | Body                                    | Returns                                                                                              |
| ------ | --------------- | --------------------------------------- |------------------------------------------------------------------------------------------------------|
| POST   | `/host`         | `{username, theme}`                     | New `Game` (creator is host)                                                                         |
| POST   | `/connect`      | `{username, code}`                      | Updated `Game`                                                                                       |
| POST   | `/quit`         | `{code, player_id}`                     | Remaining players, or deletion                                                                       |
| GET    | `/game/{code}`  | —                                       | Current game state                                                                                   |
| GET    | `/health`       | —                                       | `{"status": "ok", ...}`                                                                              |
| GET    | `/models`       | —                                       | Empty OpenAI-style model list - exists to stop errors on my machine, should be removed in the future |

- **Username:** 1–16 alphanumeric characters, unique per game.
- **Theme:** 1–20 characters, chosen by the host.
- **Code:** 4 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`
  (no `I`, `O`, `0`, `1`), case-insensitive on connect.

Every error response has the body `{"code", "detail"}`, where `code` is a
stable error name and `detail` is a readable message. The full list of error
codes, with the HTTP status and message for each, is in
[`ErrorCode.java`](src/main/java/com/github/echodot69420/fakeartist/errors/ErrorCode.java).

### Health check

`GET /health` returns `200 {"status": "ok", "service", "games", "players"}`.

### Metrics

`GET /actuator/metrics/fakeartist.games.hosted` returns the number of games
created since the server started. Rejected host requests are not counted, and
the count resets to 0 on restart. If it stops rising when players are expected,
hosting may be broken or the site unreachable.

`GET /actuator/metrics` lists every available metric. No other Actuator
endpoints are exposed.

## WebSocket: `/ws/lobby`

One persistent connection per player, opened by `lobby.html`:

```
ws://127.0.0.1:8000/ws/lobby?code=ABCD&player_id=...
```

| Direction  | Message                                       |
| ---------- | --------------------------------------------- |
| client → server | `{"type": "ping"}` — heartbeat            |
| client → server | `{"type": "away"}` — tab hidden, relaxed timeout |
| client → server | `{"type": "quit"}` — leave the game      |
| client → server | `{"type": "start"}` — host opens topic selection (requires 3+ players) |
| client → server | `{"type": "topic", "value": "..."}` — player submits a topic |
| client → server | `{"type": "kick", "player_id": "..."}` — host removes a player (requires the kick-player flag) |
| server → client | `{"type": "players", code, theme, players, started, collecting_topics, kick_enabled, game_exists}` |
| server → client | `{"type": "topic_prompt", "theme", "submitted", "total"}` — opens topic selection |
| server → client | `{"type": "topic_progress", "submitted", "total"}` — topic response count |
| server → client | `{"type": "player_popup", "message"}` — private role or topic at round start |
| server → client | `{"type": "round_results", "message"}` — round results (requires the round-results flag) |
| server → client | `{"type": "error", "code", "detail"}` — a client message was rejected |
| server → client | `{"type": "pong"}` — heartbeat reply     |
| server → client | `{"type": "bye", "reason", "game_exists"}` — being disconnected |

### Liveness checks

The client pings every **5 seconds**. A background sweeper runs every
**15 seconds** and disconnects anyone silent for longer than their timeout:

| State          | Timeout |
| -------------- | ------- |
| Active tab     | 15 s    |
| Hidden tab (`away`) | 120 s (browsers throttle hidden-tab timers) |

On timeout the server sends a `bye`, closes the socket, removes the player
from the game (host duties pass to the next player), and broadcasts the new
player list. Closing the tab or losing the network triggers the same cleanup.

## Project layout

```
pom.xml                        Maven build and Spring Boot dependencies
lockfile.json                  Pinned dependency versions and checksums
src/main/java/                 Spring Boot app: static pages, lobby HTTP API, WebSocket
src/main/resources/            application.properties (port, address, feature flags)
src/test/java/                 Unit, integration, browser, and performance tests
.github/workflows/ci.yml       GitHub Actions: build and test on Java 17 and 21
index.html                     Homepage (host/join form with theme field)
lobby.html                     Lobby page (live connection + player list)
requirements.md                Functional and non-functional requirements
requirements-traceability.md   Requirement-to-test mapping
```

[Project requirements](requirements.md)

All state is in memory — games reset when the server restarts.

## Feature flags

Experimental features are disabled by default so incomplete work can be merged
without changing the normal game flow. The current flags are
`fakeartist.features.round-results=false` and
`fakeartist.features.kick-player=false` in
`src/main/resources/application.properties`.

To enable a flag for a local run without editing or committing configuration, pass
the property on the command line:

```bash
java -jar target/fake-artist-1.0.0.jar --fakeartist.features.round-results=true
```

The kick-player flag gates the host kick flow (FR-16), which is implemented
and tested but disabled by default. Enable it locally with:

```bash
java -jar target/fake-artist-1.0.0.jar --fakeartist.features.kick-player=true
```
