# Local drawer exchange v1

The launcher owns every decision. Choose an offline review, select one to twenty **undecided** entries and inspect **Review export** before using Android's document picker. The file has anonymous category hints, an opaque 80-bit handle per entry, two session-specific random tokens and permitted destinations. It omits packages, labels, profile IDs, screenshots, folder contents and conversation history. Each token names one exact in-memory review. New edits, revocation, expiration, app exit or a successful response invalidate it. The 600-second deadline begins at export preparation, measured with Android elapsed time including sleep. A destination selected from the system picker may itself sync files. Choose local storage for a private review.

The reference client reads one UTF-8 request and prints one response.

```sh
python3 tools/layout/planner.py < drawer.json > proposal.json
```

Example for a synthetic client such as Babel

```json
{"v":1,"scope":"drawer","session":"1234567890abcdef1234","revision":"00001111222233334444","ttlSeconds":600,"allowed":["School","Work"],"items":[{"ref":"11112222333344445555","hints":["Education"]}]}
```

Expected proposal

```json
{"v":1,"scope":"drawer","session":"1234567890abcdef1234","revision":"00001111222233334444","complete":true,"add":[["11112222333344445555","School"]]}
```

Use the exact response field order and ASCII spelling shown. Whitespace between tokens is allowed. No extensions, comments, escapes, tool arguments, credentials, prior approvals or executable values. The maximum is 16,384 bytes and three nested containers. Each pair must reference a distinct selected app and one offered purpose. Omission means abstention. An empty array proposes no additions. Moves, replacement, folder deletion, app launch, Home, theme and system actions are unavailable through this format. Any malformed entry rejects the whole response. Import returns to editable review. Local Apply rechecks current eligibility, state and the resulting diff. The client cannot approve or write.

| Invalid variation | Rejection |
| --- | --- |
| Change v to 2, repeat v or set complete to false | invalid_envelope |
| Use a different session or revision | wrong_session |
| Supply a made-up handle | unknown_ref |
| Repeat a handle or use an unoffered category | forbidden_or_duplicate |
| Add delete or approved after the array | invalid_tail |
| Truncate inside a pair | invalid_operation |
| Truncate after a valid operation | incomplete or invalid_tail |
| Import after 10 minutes or after consumption | expired_or_replayed |
| Change review before answering | stale_review or session revoked |
| Exceed file limit | oversize |

The separate style format is an ordered object of visual tokens. It contains no app or device handles. The six lowercase hex digits represent an opaque RGB accent. The boolean selects a black drawer when true and preserves the previous background when false. Label scale is an integer from 90 through 125 percent. Import shows the actual differences against the destination launcher's current preferences. No grid is imported.

```json
{"v":1,"accent":"d63847","blackDrawer":true,"labels":115}
```

## OpenPhoneUse assessment

Inspected [OpenPhoneUse 780cbe5](https://github.com/joungminsung/OpenPhoneUse/tree/780cbe5c8c06676b7501a4420532a08862a144ce/app/src/main/java/com/phoneuse). The client discovers tools through `mcp/McpClient.kt` (initialize and tools/list) and `McpRegistry.kt` (server-qualified tool names). `connectors/Connectors.kt` exposes per-run specs and checks matching names. Its callMcp parses declared risk, gates actions where required, then sends tools/call. A response becomes Returned or Failed. Returned would only acknowledge that a proposal was produced. It could never establish launcher approval. isAllowedUrl requires HTTPS without embedded credentials. The file management surface in `agent/FileModule.kt` does not implement this structured JSON planner.

A direct integration would need an authorized, paired HTTPS MCP endpoint and an explicit local transfer path. Neither is enabled. The tested route is Python file exchange on synthetic data. No OpenPhoneUse code, assets, remote server, account, AccessibilityService or external agent process were added. No live OpenPhoneUse or Babel execution is claimed.

### Reproducible client check

With the public checkout at the pin above and the host planner checks built, run the following from the launcher checkout.

```sh
tools/layout/check.sh build/layout-checks
tools/layout/openphone.sh ../scratch/openphone build/layout-checks
```

The test loads the three original files McpClient.kt, HttpCalls.kt and SseParser.kt from the pinned Git tree into the ignored build directory. It substitutes the English translation helper and the tool-list limit. It uses the local Gradle cache with OkHttp 4.12, Okio 3.6.0, coroutines 1.11.0 and serialization 1.13.0. An in-memory OkHttp interceptor answers initialize, notifications/initialized, tools/list and tools/call. DNS resolution fails the test. Only an anonymous synthetic snapshot is available to the Python planner. The returned text passes through the real request-scoped parser. The test checks that a School change awaits review, the source stays untouched, and replay fails.

This proves client message compatibility for one declared tool with offline transport. It does not exercise account pairing, a real service, device-to-device data transfer, connector approval UI or a live agent. No code from the external checkout is compiled into the launcher.
