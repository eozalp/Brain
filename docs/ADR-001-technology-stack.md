# ADR-001: Technology Stack, Android Background Hosting, MCP Transport & Cross-Platform Core

**Status:** Accepted  
**Date:** 2026-12-02  
**Project:** BRAIN — AI-Powered Knowledge Infrastructure

---

## 1. Technology Stack Comparison

We evaluated four primary candidates for the portable BRAIN core engine alongside the native Android Jetpack Compose interface:

| Criterion | Rust Core + UniFFI + Kotlin UI | Go Core + gomobile + Kotlin UI | Kotlin Multiplatform (KMP) + Native/JVM Core | C++20 Core + JNI + Kotlin UI |
|---|---|---|---|---|
| **Reliability & Memory Safety** | Highest (compile-time borrow checker, zero GC pauses) | High (GC pauses minimal, safe memory) | High (JVM/Native managed memory) | Low-Medium (manual memory hazards, CVE risk in parsers) |
| **Memory Consumption** | Lowest (~8–18 MB RSS) | Low (~15–30 MB RSS) | Medium on JVM (~35–60 MB), Low on Kotlin/Native (~15–25 MB) | Lowest (~6–15 MB) |
| **Startup Speed** | Instant (<15 ms) | Instant (<20 ms) | Fast on Android ART / GraalVM Native Image (<40 ms) | Instant (<10 ms) |
| **Android Build & Maintenance** | Complex NDK/Cargo cross-compilation matrix (4 ABIs) | Awkward `gomobile` bindings, limited generics | **Seamless native Android integration**, single toolchain | High JNI boilerplate & debugging friction |
| **Single Self-Contained Desktop Binary** | Native single binary (`musl`/static) | Native single binary | Kotlin/Native or GraalVM Native Image single binary | Native single binary |
| **Embedded DB + FTS + Vector** | `rusqlite` (SQLite + FTS5 + `sqlite-vec`) | `modernc.org/sqlite` or CGO SQLite | Room SQLite (Android) / SQLite3 + FTS4/5 (KMP/JVM) | SQLite C amalgamation |
| **WASM Plugin Sandboxing** | First-class (`wasmtime` / `wasmi`) | Good (`wazero` — pure Go, zero CGO) | `chicory` (pure JVM WASM runtime, zero native deps) | `wasm3` / `WAMR` |
| **Security Posture** | Memory-safe, auditable crypto crates | Memory-safe stdlib TLS/crypto | Android Keystore hardware-backed AES-GCM + JCA | Requires strict fuzzing & sanitizers |
| **MCP Protocol Compatibility** | Official `rmcp` / custom Streamable HTTP + stdio | `mcp-go` / custom HTTP + stdio | Official Kotlin MCP SDK (`io.modelcontextprotocol`) & zero-dependency Coroutines Streamable HTTP | Community SDKs only |

### Selected Decision (Phased Architecture)
- **Android Application & Mobile Control Center (Phase 1–5):** **Kotlin + Jetpack Compose + Material 3 + Room SQLite (FTS4) + Android Keystore + Coroutines Embedded MCP Streamable HTTP Server**.
  - Keeps core engine interfaces (`CoreEngine`, `AuthorizationEngine`, `StoragePort`, `IntelligencePort`, `ProtocolAdapter`, `PluginRuntime`) strictly decoupled from Android framework classes (`android.*`) so business logic, authorization, hybrid retrieval, and JSON-RPC 2.0 protocol handling compile as pure Kotlin and run on JVM/Desktop/CLI without modification.
- **Cross-Platform Desktop/Server Single-Binary Target (Phase 8 Roadmap):**
  - **Primary Path:** Extract the pure Kotlin core (`:brain-core`) and package via **GraalVM Native Image** (or Kotlin/Native) + **Chicory** (pure-JVM WASM sandbox) for single-file executables on Linux (`x86_64`, `arm64`), macOS (`arm64`, `x86_64`), and Windows (`x86_64`), sharing 100% of authorization and storage semantics with Android.
  - **Alternative High-Density Rust Path:** Because all five layers communicate over strict domain DTOs and SQLite schema contracts, a Rust `brain-core` (SQLite + `sqlite-vec` + `wasmtime`) can swap beneath the Android UI via UniFFI if sub-15MB daemon footprints or heavy local ONNX/HNSW vector indexes are later required—without changing the SQLite database format, MCP protocol contract, or permission matrix.

---

## 2. Android Background Hosting Limitations & Mitigations

Hosting a persistent MCP server on Android faces strict OS lifecycle constraints:
1. **Android 14+ Foreground Service Types:** Background sockets are throttled or killed unless hosted inside an explicit `ForegroundService`. We declare `android:foregroundServiceType="dataSync"` (`FOREGROUND_SERVICE_DATA_SYNC`) with a persistent user-visible notification displaying bind address, port, active sessions, and a one-tap Stop action.
2. **Doze Mode & App Standby Buckets:** Deep Doze suspends CPU and network access after prolonged idle screen-off periods.
   - **Mitigation:** Surface live `PowerManager.isIgnoringBatteryOptimizations(packageName)` diagnostics in Server Management with clear user guidance to exempt Brain when operating as a dedicated LAN/Tailscale host. Never silently abuse wake locks; only hold active socket coroutines while the foreground service is explicitly started by the user.
3. **Android 14+ `dataSync` 6-Hour Rolling Quota:** Android 15 introduces a 6-hour rolling runtime quota for `dataSync` foreground services when backgrounded.
   - **Mitigation:** Implement `onTimeout(startId, fgsType)` graceful shutdown with checkpointed Room WAL flush, clean socket drain, audit log entry, and instant recovery on next user/WorkManager interaction.
4. **Android VPN Slot Conflict (Tailscale):** Android allows only **one active `VpnService` per device**. Running Tailscale alongside another VPN (e.g., WireGuard/Mullvad) tears down the Tailscale tunnel.
   - **Mitigation:** Inspect `NetworkCapabilities.TRANSPORT_VPN` and enumerate active `NetworkInterface` addresses in `100.64.0.0/10` (RFC 6598 CGNAT used by Tailscale). Detect and warn when another VPN interface is active or when the Tailscale interface (`tun0`) lacks a `100.x.y.z` address.

---

## 3. MCP Transport Compatibility Evaluation

We align strictly with the **Model Context Protocol Specification (2025-03-26)**:
- **Streamable HTTP (`POST /mcp`, `GET /mcp`):** Primary transport for Android LAN, Tailscale, and HTTPS reverse-proxy access. Replaces the deprecated dual-endpoint HTTP+SSE (`2024-11-05`) transport.
  - Single `/mcp` endpoint accepting JSON-RPC 2.0 messages (`initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`, `resources/list`).
  - Supports `MCP-Protocol-Version: 2025-03-26` and `Mcp-Session-Id` headers.
  - Every HTTP request (including `initialize` and `tools/list`) requires a valid `Authorization: Bearer <token>` header validated on the server side.
- **stdio Transport:** Supported on desktop/CLI distributions (`brain serve --stdio --profile <id>`) where parent processes (OpenCode, Claude Desktop) spawn the binary directly. Not applicable to Android mobile sandboxed IPC, so Android exposes Streamable HTTP while keeping the JSON-RPC dispatcher transport-agnostic.

---

## 4. Granular Authorization Architecture

Security is enforced by **one centralized `AuthorizationEngine`** invoked by every protocol adapter before any storage or administrative action:
- **Deny by Default:** Unauthenticated, paused, expired, or revoked tokens are rejected with HTTP `401`/`403` before JSON-RPC tool dispatch.
- **Zero-Trust Token Storage:** Tokens are 256-bit cryptographically random secrets (`brn_live_<base64url>`). Only `SHA-256(salt || token)` and an 8-character non-secret prefix are stored in SQLite. Comparison uses constant-time `MessageDigest.isEqual`. Plaintext tokens are revealed **once** at creation/rotation and **never** written to logs, database, or QR codes.
- **24-Permission Matrix:** Split across Knowledge (12), Agent (6), and Administration (6) capabilities, plus 6 presets (`Read Only`, `Research Agent`, `Memory Writer`, `Development Agent`, `Full Access`, `Custom`).
- **Scope Isolation:** Every read/search/write/delete operation is filtered and verified against the profile's `ScopeRestriction` (allowed projects, folders, categories, tags, knowledge types, and agent identity). Agents cannot self-escalate or request tokens.
- **Operational Controls:** Per-profile sliding-window rate limits (req/min), total request cap, max retrieval item cap, max write byte size, IPv4 CIDR allowlists (e.g., `192.168.0.0/16`, `100.64.0.0/10`, `127.0.0.1/32`), and optional destructive-operation approval lock.

---

## 5. Cross-Platform Core Design

All five layers are separated by pure-Kotlin boundaries:
1. `core` — Domain models, `AuthorizationEngine`, `TokenCrypto`, `BrainEventBus`
2. `storage` — Room SQLite + FTS4 + transactions + checksummed JSON backup/restore
3. `intelligence` — Pluggable `EmbeddingProvider`, local n-gram vector engine, `HybridRetrievalEngine`, deduplication & conflict detection
4. `protocol` — Transport-agnostic `McpJsonRpcHandler` (20 MCP tools) + `McpStreamableHttpServer` + `NetworkDiagnostics`
5. `ui` / `service` — Android `McpServerService` + 12-screen Jetpack Compose Material 3 control center
