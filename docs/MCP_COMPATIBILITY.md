# AzureQL MCP compatibility

Last reviewed: 2026-11-30

This document records the verified MCP dependency and transport baseline. AzureQL does not depend on unreleased SDK snapshots.

## Current baseline

| Component | AzureQL baseline | Notes |
|---|---:|---|
| Android | 12+ / API 31+ | Application minimum |
| compileSdk / targetSdk | 37 | Current application target |
| Kotlin | 2.4.21 | Project toolchain |
| MCP Kotlin SDK | 0.16.0 | Official release published 2026-10-27 |
| Ktor | 3.5.2 | Matches the SDK 0.16.0 dependency baseline |
| Server engine | CIO | Verified on Android and used instead of Netty native transports |
| Transport | Stateless Streamable HTTP at `/mcp` | One protocol session per request |
| Network | Loopback by default; optional trusted-LAN binding | LAN mode is explicit and has no TLS yet |

MCP protocol types remain behind `McpServerEngine`; Compose screens and QingLong repositories do not depend on SDK transport types.

## Why stateless Streamable HTTP?

AzureQL persists its own Operations for confirmation, idempotency and result replay, so it does not require a resumable MCP server session. SDK 0.16.0 adds idle-session expiry and session-count limits to the stateful helper; AzureQL continues to use `mcpStatelessStreamableHttp` with one session per request.

The SDK closes the per-request stateless session and installs its own MCP JSON negotiation. AzureQL therefore does not add a second `ContentNegotiation` plugin or access the SDK's internal JSON instance.

## SDK update status

- Both the production server and the test client use [SDK 0.16.0](https://github.com/modelcontextprotocol/kotlin-sdk/releases/tag/0.16.0).
- The SDK moves older deprecated APIs to compilation errors and removes the stateless helper overload with `eventStore`. AzureQL uses neither those APIs nor that overload.
- The deprecated legacy SSE transport is not used. The test client's Ktor `SSE` plugin supports Streamable HTTP responses and is still required.
- This upgrade does not adopt the experimental `server/discover` types or change AzureQL's application-level Operation model. Protocol-level Tasks and extension adoption remain separate work requiring client interoperability testing.

## Current AzureQL surface

- User-started `specialUse` foreground service with `START_NOT_STICKY`.
- Per-Agent 256-bit bearer Token; only its SHA-256 hash is persisted.
- Agent binding to the current QingLong account, scoped permissions, rate limits and bounded local audit.
- Ten bounded data-read tools, one owner-only Operation query and twelve controlled mutation/execution tools.
- Per-operation confirmation by default. An Agent with controlled access may separately enable silent approval after device authentication; all scopes, limits, serialization, idempotency, conflict checks and audit remain active.
- Loopback access by default. Trusted-LAN mode binds all interfaces but accepts only validated device interface hosts and matching origins.
- No arbitrary shell, arbitrary HTTP proxy, unmodelled delete operations, config writes, backup restore or QingLong credential access.

## Connection

The local endpoint is:

```text
http://127.0.0.1:18765/mcp
```

Every request must include `Authorization: Bearer <Agent Token>`. Direct browser GET requests are rejected before tool handling; authenticated GET returns `405` because the endpoint accepts JSON-RPC POST only.

For desktop testing, a local port forward may be used:

```bash
adb forward tcp:18765 tcp:18765
```

Trusted-LAN mode exposes the same path on the IPv4/IPv6 addresses shown by the app. It uses cleartext HTTP bearer authentication and must not be exposed to public or untrusted networks.

## SDK 0.16.0 upgrade validation (2026-11-30)

- [x] Existing server and client adapter calls compile without API changes.
- [x] `:core:mcp:testDebugUnitTest` (39 tests) and `:feature:mcp:testDebugUnitTest` (1 test), with no failures or skipped tests.
- [x] Official 0.16.0 client authentication, initialize, `tools/list`, tool invocation and server shutdown through JVM loopback integration tests.
- [x] `:app:assembleDebug`, producing `app/build/outputs/apk/debug/AzureQL-2.3.7-debug.apk`.
- [x] All 311 Debug unit tests, with no failures, errors or skipped tests.
- [x] Full-project `lintDebug`, with no lint errors across all 15 module reports.
- [x] Backup, log and settings Compose Android test-source compilation.
- [ ] Repeat physical-device acceptance for 0.16.0.

The 2.3.8 release workflow runs the R8 Release build, production signing and APK signature verification in GitHub Actions. Its results and signed APK are available from the [v2.3.8 release](https://github.com/Infinifar/AzureQL/releases/tag/v2.3.8).

## Historical validation ledger (SDK 0.15.0)

These results predate the 0.16.0 upgrade. See the upgrade validation above for checks performed against the new SDK.

- [x] `:core:mcp:testDebugUnitTest` and `:feature:mcp:testDebugUnitTest`
- [x] Android manifest/resource merge, all Debug unit tests and `lintDebug`
- [x] Compose Android test-source compilation and R8 Release assembly
- [x] Android 16 foreground-service start/stop and notification flow
- [x] Official SDK client authentication, initialize, `tools/list` and tool calls through a local port forward
- [x] Read and controlled-tool device acceptance, approval/denial, idempotent replay and secret redaction
- [x] Trusted-LAN reachability with authentication still enforced
- [x] Origin rejection, concurrency/rate limits, path traversal, UTF-8 limits and account-isolation automation
- [ ] Physical-device account switch using the previous Agent Token and approved Operation
- [ ] Physical-device ten-minute Operation expiry wait
- [ ] TLS or an equivalent secure tunnel for LAN transport

The remaining device checks do not block the existing loopback MCP feature. The Tasks extension and secure LAN transport remain separate future work.
