# AzureQL MCP compatibility

See the [version catalog](../gradle/libs.versions.toml) for Kotlin, MCP SDK and Ktor versions.
See [app configuration](../app/build.gradle.kts) for Android SDK levels.

## Current baseline

| Component | AzureQL baseline | Notes |
|---|---:|---|
| Server engine | CIO | Embedded Android foreground service |
| Transport | Stateless Streamable HTTP at `/mcp` | One protocol session per request |
| Network | Loopback by default; optional trusted-LAN binding | LAN mode is explicit and has no TLS yet |

MCP protocol types remain behind `McpServerEngine`; Compose screens and QingLong repositories do not depend on SDK transport types.

## Why stateless Streamable HTTP?

AzureQL persists its own Operations for confirmation, idempotency and result replay, so it does not require a resumable MCP server session. SDK 0.16.0 adds idle-session expiry and session-count limits to the stateful helper; AzureQL continues to use `mcpStatelessStreamableHttp` with one session per request.

The SDK closes the per-request stateless session and installs its own MCP JSON negotiation. AzureQL therefore does not add a second `ContentNegotiation` plugin or access the SDK's internal JSON instance.

The Ktor test client uses the SSE plugin to consume Streamable HTTP responses. The server does not expose a legacy SSE endpoint.

## Current AzureQL surface

- User-started `specialUse` foreground service with `START_NOT_STICKY`.
- Per-Agent 256-bit bearer Token; only its SHA-256 hash is persisted.
- Agent binding to the current QingLong account, scoped permissions, rate limits and bounded local audit.
- See the [tool specification](AZUREQL_MCP_TOOL_SPEC.md) for read scopes, owner-only Operation queries and controlled actions.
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
