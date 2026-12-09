# API Design Reflection — SDEV 3310

Repository: https://github.com/echodot69420/fake-artist-webgame

## 1. Client-Server Architecture Reflection (CLO 1)

### Components and how they communicate
The server is a single Spring Boot application. It serves the two HTML pages (`PageController`), exposes a JSON REST API (`GameController`: `POST /host`, `POST /connect`, `POST /quit`, `GET /game/{code}`, `GET /health`), and accepts WebSocket connections at `/ws/lobby` (`LobbyHandler`). The client is two static pages with no framework. `index.html` calls `POST /host` or `POST /connect` with `fetch`, stores the returned `code` and `player_id` in `sessionStorage`, and redirects to `/lobby`. `lobby.html` then opens `ws://<host>/ws/lobby?code=…&player_id=…`. All live traffic goes over that socket: heartbeats (`ping`/`pong`), `away`, `start`, `topic`, `quit` from the client, and `players`, `topic_prompt`, `topic_progress`, `player_popup`, `bye`, `error` from the server. Every message is a JSON object with a `type` field.

```mermaid
flowchart LR
    subgraph Browser
        IDX[index.html<br/>host / join form]
        LOB[lobby.html<br/>live lobby]
        SS[(sessionStorage<br/>code, player_id)]
    end
    subgraph "Spring Boot (one process)"
        GC[GameController<br/>REST]
        LH[LobbyHandler<br/>WebSocket]
        GS[GameService<br/>rules + validation]
        MAP[(ConcurrentHashMap<br/>code → Game)]
        ERR[RestErrorHandler /<br/>WebSocketErrorHandler]
    end
    IDX -- "POST /host, POST /connect" --> GC
    IDX --> SS --> LOB
    LOB -- "ws://…/ws/lobby?code&player_id" --> LH
    LOB -- "POST /quit (fallback)" --> GC
    GC --> GS --> MAP
    LH --> GC
    GC -. errors .-> ERR
    LH -. errors .-> ERR
```

### Swapping one side out
- Replacing the client (say a Godot or mobile client) needs no server changes. The contract is plain JSON over HTTP and WebSocket, the server checks every rule itself (host-only start, 3+ players, topic length), and the client only renders what it receives. A new client has to implement the same message types and keep the 5-second ping. That is easy if the author has the README tables, because the WebSocket protocol is documented there.
- Replacing the server (say Node + `ws`) is harder. The client depends on details that are not formally specified: the exact `type` strings, the snake_case field names (`player_id`, `is_host`, `game_exists`), the error body shape `{code, detail}`, the 15 s/120 s heartbeat timeouts, and that the WebSocket path sits on the same host as the page. A new server would have to copy all of that by reading the Java code. So my design makes swapping the client easy and swapping the server slightly more difficult, though if the api is followed properly, it should have no client impact.

### One place that is too tightly coupled
The lobby client branches on server error codes that exist only as Java enum names. `lobby.html` checks `msg.code === "INVALID_TOPIC"` to re-enable the topic input and `"TOPIC_WINDOW_CLOSED"` to show a status message. Renaming an `ErrorCode` constant in Java, which looks like a harmless refactor, would silently break the UI, and no shared schema or test would catch it.

## 2. Service Decomposition (CLO 2)

### How the backend is divided and why

| Layer / module | Class(es) | Responsibility |
|---|---|---|
| Transport (HTTP) | `GameController`, `PageController` | Map routes to service calls; serve pages |
| Transport (WebSocket) | `LobbyHandler`, `WebSocketConfiguration` | Socket lifecycle, message dispatch, broadcasts, heartbeat sweeper |
| Domain / rules | `GameService`, `Game`, `GamePlayer` | Create/join/leave, code generation, input cleaning, host hand-off |
| Request contracts | `ApiModels.java` (`HostRequest`, `ConnectRequest`, `QuitRequest`) | Bean Validation on incoming JSON |
| Cross-cutting errors | `errors/ErrorCode`, `ApiException`, `RestErrorHandler`, `WebSocketErrorHandler` | One error catalogue translated per transport |
| Config | `FeatureFlags`, `application.properties` | Flags for incomplete features |

I drew the boundaries by reason to change. Transport classes change when the protocol changes. `GameService` changes when game rules change. The error package changes when error vocabulary changes. The most deliberate boundary is the error package: domain code throws `ApiException(ErrorCode.GAME_FULL)` without knowing whether the caller is HTTP or WebSocket. `RestErrorHandler` turns it into a status code plus `{code, detail}`, and `WebSocketErrorHandler` turns it into an `{"type":"error", …}` frame and keeps the socket open. I split those two handlers out of one class in commit `80fcdf4` for exactly this reason.

### A responsibility that could live elsewhere
The start-game and topic rules (host-only start, 3-player minimum, topic window, choosing the fake artist, `submitTopic`) live in `LobbyHandler`, the WebSocket transport class, not in `GameService`. I think they should move. They are game rules, and they can't currently be unit-tested without mocking `WebSocketSession`s (`LobbyHandlerStartTest`, `LobbyHandlerTopicTest` both need `LobbyFixture`). If a REST `POST /game/{code}/start` were ever added, the rules would have to be duplicated. They ended up in the handler because they were written in the sprint when they were only reachable over the socket. The right refactor is for `GameService.startGame(...)` to return the new state and for `LobbyHandler` to only broadcast it. The tight coupling also shows in the circular dependency: `GameService` takes an `ObjectProvider<LobbyHandler>` to broadcast after `connect`/`quit`, and `LobbyHandler` calls back through `GameController`. An event (`ApplicationEventPublisher` → "players changed") would break that cycle.

## 3. State Management: Stateful vs. Stateless API Design (CLO 3)

### Stateless parts
The REST endpoints are stateless at the protocol level. There are no cookies and no server session (`HttpSession` is never used), and every request carries everything needed to identify its target. `POST /connect` carries `{username, code}`, `POST /quit` carries `{code, player_id}`, and `GET /game/{code}` carries the code in the path. Any request could in principle go to any server that can see the game store. On the client, the "session" is just `{code, player_id, username, theme}` in `sessionStorage`, which the client re-sends on every call and puts in the WebSocket query string.

### Where state is kept, and the tradeoff
The application is still stateful on the server, in two places:
1. Game state: a `ConcurrentHashMap<String, Game>` in `GameService`. Tradeoff: no database to install or run, and sub-millisecond reads. That fits games that last minutes and need no history. The cost: a restart wipes every game (documented in the README troubleshooting table), and the app can't run more than one instance behind a load balancer.
2. Connection state: `LobbyHandler` keeps `connections` (code → player_id → `WebSocketSession`), `lastSeen` timestamps, and an `away` flag per player. WebSockets are stateful by nature, so this can't be avoided. I chose to keep it because server push is what makes the lobby live without polling. The `away` flag is itself a tradeoff I added after testing. Browsers throttle timers in hidden tabs, so a stateless "missed 3 pings → kick" rule was kicking players who just switched tabs. A per-connection flag that relaxes the timeout to 120 s fixed that, at the cost of one more piece of server state.

## 4. REST API & Resource Design (CLO 4)

### Core resources and URL structure

| Resource | Identifier | URLs |
|---|---|---|
| Game | 4-char code from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` | `POST /host`, `GET /game/{code}` |
| Player (membership in a game) | 32-hex `player_id` (UUID without dashes) | `POST /connect`, `POST /quit` |
| Lobby channel | `code` + `player_id` | `GET /ws/lobby?code=…&player_id=…` (upgrade) |
| Service health | — | `GET /health` |

Field names are snake_case (`player_id`, `is_host`, `game_exists`) so the JSON matches what a JS or Python client expects without renaming. The code alphabet leaves out `I/O/0/1` because players read the code aloud across a room. I chose a human-friendly identifier over a UUID on purpose, since this identifier is part of the user experience.

### Resource I would redesign
Players. Joining and leaving a game are really "create a member of a game" and "delete that member," but they're modeled as verbs: `POST /connect` and `POST /quit` with the game code in the body. A resource-oriented design would be:

```
POST   /games                         -> 201 Created, Location: /games/ABCD
GET    /games/{code}
POST   /games/{code}/players          -> 201 Created, body includes player_id
DELETE /games/{code}/players/{player_id}
```

That makes the parent/child relationship visible in the URL, lets `DELETE` carry idempotency semantics, and also fixes inconsistent naming (`/host` vs. `/game/{code}`, singular vs. verb).

### How the design supports the client
The client needs three things: (1) create a game and become host, (2) join with a code, (3) see a live lobby and play a round. (1) and (2) are one request each, and each response returns the full game representation (`code`, `theme`, `players`, `started`). The client therefore never needs a follow-up `GET` before redirecting, and gets its own `player_id` from the list. (3) is served by the WebSocket. After every change the server pushes the whole `players` snapshot instead of diffs, so a client that reconnects or missed a message recovers simply by rendering the latest snapshot. `GET /game/{code}` exists for debugging and for clients that want to poll.

### Departures from REST conventions and why
- Verb endpoints (`/host`, `/connect`, `/quit`). These are RPC-style. They were the right first call because they map one-to-one to buttons in the UI and to the requirement IDs (FR-01 host, FR-02 join), which kept traceability simple. They are also what I would change first, as described above.
- The game flow runs over WebSocket, not REST. `start` and `topic` are WebSocket messages, not `POST /games/{code}/start`. Every player's screen has to change at the same moment, and the fake artist must get a different message from everyone else (`player_popup`). With REST each client would have to poll and the server would have to filter per caller. With a push channel the server sends each player only what that player may see, so the real topic never reaches the fake artist's browser.
- `GET /models` returns an empty OpenAI-style list. It isn't part of the game. It exists because local AI tooling that probes port 8000 (vLLM's default) was filling the log with 404s. It's a deliberate, documented compatibility endpoint.

## 5. HTTP Methods, CRUD & Response Design (CLO 5)

### CRUD → HTTP mapping

| Operation | Resource | Method + path | Success | Departure from typical |
|---|---|---|---|---|
| Create | Game | `POST /host` | `200 OK` + game | Should be `201 Created` + `Location` |
| Read | Game | `GET /game/{code}` | `200 OK` | — |
| Create | Player | `POST /connect` | `200 OK` + game | Should be `201` on a sub-resource |
| Delete | Player | `POST /quit` | `200 OK` + remaining players | Should be `DELETE /games/{code}/players/{id}`. It's `POST` with a JSON body because the endpoint was designed as an action ("quit") rather than as removing a resource. It's also a fallback: `lobby.html` first sends a `quit` WebSocket message, then calls `POST /quit` in case the socket is already gone |
| Update | Game state (start, topics) | WebSocket `start` / `topic` | broadcast | Not HTTP at all (see §4) |
| Delete | Game | implicit when the last player leaves | — | No explicit endpoint; a game with zero players has no meaning |

There is no `PUT`/`PATCH`. Nothing is edited after creation: the theme is fixed and usernames are fixed.

### How success and failure are categorized
Every failure goes through one catalogue, `errors/ErrorCode.java`. Each constant pairs a stable machine-readable code with an HTTP status and a human message. The categories are:

- Lookup failures (`GAME_NOT_FOUND`, `PLAYER_NOT_FOUND`) → `404`: the thing you referenced does not exist.
- Valid request, wrong game state (`GAME_FULL`, `GAME_STARTED`, `USERNAME_TAKEN`, `NOT_ENOUGH_PLAYERS`, `TOPIC_WINDOW_CLOSED`) → `409`: retrying later or with a different value may work.
- Input validation (`INVALID_USERNAME`, `INVALID_THEME`, `INVALID_CODE`, `INVALID_TOPIC`) → `422`: the JSON parsed, but a field breaks a rule. The client should fix that field.
- Malformed protocol (`MALFORMED_REQUEST`, `UNKNOWN_MESSAGE_TYPE`) → `400`: the body is not valid JSON, the content type is wrong, or the message type is unknown.
- Authorization by role (`NOT_HOST`, `FEATURE_DISABLED`) → `403`.
- Server faults (`INTERNAL` → `500`, `NO_CODES_AVAILABLE` → `503`). The `500` path deliberately never puts the exception message in the response (`RestErrorHandlerTest.unexpectedExceptionReturnsInternalWithoutLeakingMessage`).

The body is always `{"code": "...", "detail": "..."}` over HTTP and `{"type": "error", "code": "...", "detail": "..."}` over WebSocket. The client therefore uses the status class to decide whether something failed and the `code` to decide what to do. It never parses message text. The WebSocket error path also does not close the socket (`LobbyHandlerProtocolTest.connectionSurvivesAnError`), because a typo in a topic should not kick a player out of the game.

### An operation where getting this right changed client behavior
Topic submission. Once a player submits a topic, `lobby.html` disables the input and shows "waiting for others." If the server rejects the topic (blank, or more than 40 characters), the client needs to know that this specific failure is recoverable. Because the server sends `code: "INVALID_TOPIC"`, the client re-enables the input, shows the detail under the field, and focuses it so the player can fix it. `TOPIC_WINDOW_CLOSED` is handled differently: the status text updates but the input stays disabled, because resubmitting can't succeed. Before errors were unified (commit `80fcdf4`, FR-14), a rejected topic gave the client no structured signal it could branch on. Separating "your input was wrong (422-class)" from "the game moved on (409-class)" is what made the right UI behavior possible. The same applies on the homepage. `index.html` shows `data.detail` next to the form, so `USERNAME_TAKEN` (409) and `INVALID_USERNAME` (422) both appear as specific messages instead of a generic "couldn't join."

## 6. API Specification & Documentation (CLO 6)

### How the API is documented
The documentation is partly generated and partly maintained by hand. It lives in four places:
1. Generated OpenAPI spec + Swagger UI. `springdoc-openapi` reads the `@RestController` mappings and the Bean Validation annotations on the request records at startup and generates an OpenAPI 3 spec at `/v3/api-docs`, with interactive Swagger UI at `/docs`. Because it's built from the code, a new or renamed REST endpoint shows up automatically. `OpenApiDocsIT` fails the build if a documented endpoint disappears from the spec or `/docs` stops loading.
2. `README.md` (by hand), which has an HTTP API table (method, path, body, return), field rules (username 1–16 alphanumeric, theme 1–20, code alphabet), an error summary, and a full WebSocket message table for both directions, plus the heartbeat timeouts.
3. `errors/ErrorCode.java`, which is effectively the machine-readable error spec: every code, its HTTP status, and its default message in one enum.
4. `requirements.md` + `requirements-traceability.md`, which map each requirement (FR-01…FR-15, NFR-xx) to the tests that verify it.

### Excerpt I'm proud of: the error catalogue

```java
public enum ErrorCode {
  // lookup
  GAME_NOT_FOUND(HttpStatus.NOT_FOUND, "Game not found."),
  PLAYER_NOT_FOUND(HttpStatus.NOT_FOUND, "Player is not in this game."),
  // join
  GAME_FULL(HttpStatus.CONFLICT, "Game is full."),
  GAME_STARTED(HttpStatus.CONFLICT, "Game already started."),
  USERNAME_TAKEN(HttpStatus.CONFLICT, "That username is taken in this game."),
  // input validation
  INVALID_CODE(HttpStatus.UNPROCESSABLE_ENTITY, "Game code must be 4 characters."),
  INVALID_USERNAME(HttpStatus.UNPROCESSABLE_ENTITY, "Username must be 1-16 alphanumeric characters."),
  INVALID_TOPIC(HttpStatus.UNPROCESSABLE_ENTITY, "Topic must be 1-40 characters."),
  // authorization / game rules
  NOT_HOST(HttpStatus.FORBIDDEN, "Only the host can do that."),
  NOT_ENOUGH_PLAYERS(HttpStatus.CONFLICT, "Need 3+ players to start the game."),
  ...
```

Its value: it is the single source of truth for every failure either transport can produce. A client author can read one file and see every `code` they might receive, what status it comes with, and what it means. Because both `RestErrorHandler` and `WebSocketErrorHandler` read from it, HTTP and WebSocket errors can't drift apart. `ErrorCodeTest` guards it as well.

### Gaps between docs and actual behavior, and how to close them
- `/docs` used to not exist (closed). The README told readers to open interactive docs at `/docs`, but no OpenAPI library was installed, so that URL returned `404 RESOURCE_NOT_FOUND`. I closed this by adding `springdoc-openapi-starter-webmvc-ui`, setting `springdoc.swagger-ui.path=/docs`, and adding `OpenApiDocsIT`, which checks that `/v3/api-docs` lists `/host`, `/connect`, `/quit`, `/game/{code}` and `/health` and that `/docs` serves Swagger UI. The lesson: a doc claim with no test behind it will eventually go stale.
- The generated spec is thin on responses. The controller methods return `Map<String, Object>`, so the generated spec can only describe responses as a generic object. It doesn't list the fields of a game, and it doesn't list each endpoint's possible error codes (`409 USERNAME_TAKEN` and so on). Fix: return typed records (a `GameResponse` with `code`, `theme`, `players`, `started`) and add `@ApiResponse` annotations for each error status, so the generated spec covers what the README tables cover now.

## 7. Synchronous vs. Asynchronous API Design (CLO 7)

### One synchronous and one asynchronous endpoint
- Synchronous: `POST /connect`. The client can't do anything useful until it knows whether it got in and what its `player_id` is. The work is a validation and a map insert taking microseconds, so request/response is correct. The client awaits the result and either shows an error under the field or redirects.
- Asynchronous: topic submission over `/ws/lobby`. When a player sends `{"type":"topic"}`, nothing they're waiting for completes on their request. The round can only start once every player has submitted, and that can take seconds or minutes. The server answers right away with a `topic_progress` broadcast ("3 of 5 submitted"). When the last topic arrives, it pushes `player_popup` to each player separately. It's fire-and-forget from the client's side, with completion delivered later by server push.

### What would break if reversed
- If topic submission were a synchronous HTTP call that blocked until the round started, each player's request would hang until the slowest player typed. Requests would time out (browsers and proxies drop idle requests after about 30–120 s), and each blocked request would hold a server thread. Players who submitted early would see a frozen spinner instead of "waiting for 2 more."
- If join were asynchronous (accepted, result pushed later), the client would have no `player_id` to open the WebSocket with. It would need a separate channel just to learn whether it got in, and errors like `USERNAME_TAKEN` would arrive with no form to attach them to.

## 8. API Testing & Conformance (CLO 8)

### Strategy: unit vs. integration, and why
Tests are split by naming convention and build phase (see `requirements-traceability.md`):
- `*Test` (unit, Surefire, `mvn test`): `GameControllerTest`, `LobbyHandler{Connection,Protocol,Start,Topic,Kick,FeatureFlag}Test`, `ErrorCodeTest`, `RestErrorHandlerTest`, `WebSocketErrorHandlerTest`. These use plain JUnit with mocked `WebSocketSession`s and no Spring context, and run in milliseconds. They cover game rules and message dispatch, where I want fast feedback and exact control (for example, simulating a disconnect in the middle of topic collection).
- `*IT` (integration, Failsafe, `mvn verify`): `GameApiIT` and `GameApiErrorIT` run the real Spring context with MockMvc, so JSON binding, Bean Validation, `@RestControllerAdvice` and status codes are exercised exactly as a client sees them. `FeatureFlagsIT` checks property binding. `OpenApiDocsIT` checks the generated OpenAPI spec against the documented endpoints. `HostEndpointPerformanceIT` checks the response-time NFR. `HomePageIT` and `LobbyPageIT` drive the real pages in headless Chromium with Playwright.
- CI (`.github/workflows/ci.yml`) runs `mvn verify` on Java 17 and 21 for every push.

I use integration tests for the API contract because most contract bugs live in the framework glue (a missing `@Valid`, the wrong exception handler), which unit tests with mocks would skip.

### Verifying conformance to the documented contract
- Every documented rule has a boundary test. `GameApiErrorIT` tests the README's field rules at both edges: `usernameLength0IsRejected` / `usernameLength1IsAccepted` / `usernameLength16IsAccepted` / `usernameLength17IsRejected`, `themeLength20IsAccepted` / `themeLength21IsRejected`, `codeLength3/4/5`, `lowercaseCodeIsAccepted`, `tenthPlayerCanJoin` / `eleventhPlayerIsRejected`.
- Assertions are on the contract, not just "it returned something." The helper `expectError(result, status, code)` asserts both the HTTP status and the `code` field of the body, so a regression from `409 USERNAME_TAKEN` to a generic `400` fails the build.
- Requirement tags tie tests to the spec. Each test has `@Tag("FR-xx-yy")`, and `mvn verify -Dgroups=FR-02` runs exactly the tests for one requirement. The traceability matrix lists each requirement as Covered or Partial.

### A bug the tests caught, and a known gap
- Caught: `GameApiErrorIT.missingStaticResourceIsQuiet404` exists because the browser's automatic `/favicon.ico` request was hitting the catch-all `@ExceptionHandler(Exception.class)` and being logged at ERROR with a full stack trace as an `INTERNAL` 500. The fix was a dedicated `NoResourceFoundException` → `404 RESOURCE_NOT_FOUND` handler, and the test pins it.
- Known gap: `OpenApiDocsIT` only checks that the generated spec lists every documented REST endpoint. It doesn't validate response bodies against a schema, because the spec's response schemas are still generic (§6), and nothing machine-checks the WebSocket protocol against its README table. The traceability matrix also marks FR-01-02 (unique game code) as Partial: tests check the code's length but never that two games get different codes, or that `NO_CODES_AVAILABLE` fires when the code space runs out. The WebSocket protocol is tested at the handler level and through Playwright, but no integration test opens a real socket and checks the full message sequence.

## 9. Real-World Grounding & Lessons Learned

### A design decision connected to a production concern: security
`player_id` is effectively a bearer token. Whoever presents it is that player, on both `POST /quit` and the WebSocket. Two decisions follow:
- What I did right: all authorization is server-side (NFR-01/02). The client never decides who is host, whether the game can start, or who the fake artist is. The real topic is never sent to the fake artist's browser. `sendTopicResultsAndRoleToPlayers` sends each player their own message, so opening dev tools reveals nothing. The server binds to `127.0.0.1` by default, so it isn't exposed to the network unless the operator passes `--server.address=0.0.0.0`.
- What would be a real vulnerability in production: `GET /game/{code}` returns the full `players` list, including every player's `player_id`. Anyone who knows a 4-letter code can read the host's `player_id` and then call `POST /quit` to remove them, or open a WebSocket as them and start the game. In production I would return `player_id` only to its owner (in the `/connect` response), expose only `username`/`is_host` publicly, and treat the id as a secret.

### What I'd do differently rebuilding the API layer today
1. Write the contract first. Start with an OpenAPI spec for REST and an AsyncAPI spec for the socket, generate the docs from them, and test against them. That would have prevented the `/docs` gap (since fixed with springdoc) and the generic response schemas.
2. Resource-oriented URLs from the start (`/games/{code}/players/{id}` with `201`/`DELETE`), and a version prefix (`/api/v1`) so I can fix design mistakes without breaking existing clients.
3. Put all game rules in `GameService` and keep `LobbyHandler` a thin transport adapter, publishing state changes as events instead of the `GameService` ↔ `LobbyHandler` circular reference.
4. Tie requirements to tests from day one. I added the traceability tags late, which meant revisiting and renaming many earlier tests.
5. Hide `player_id`s from public reads.

### Use of AI tools
I used Claude (an AI assistant) for help with parts of the implementation and test scaffolding during the semester and to help write the README and traceability tables.  The above content can be defended without AI assistance.