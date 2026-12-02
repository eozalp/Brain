# BRAIN — System Architecture, Database Schema & Security Specification

## 1. Five-Layer Modular Architecture (Portable Character & Cross-LLM Continuity)

```
+-------------------------------------------------------------------+
| Layer E: Interface & Host Service                                 |
| - Android Jetpack Compose M3 Control Center (14 Screens,          |
|   including Portable Character & Cross-LLM Continuity Center,     |
|   Interactive Canvas Knowledge Graph & Approval Queue)            |
| - McpServerService (ForegroundService dataSync)                   |
| - Future Desktop / CLI / Web Admin Clients                        |
+---------------------------------+---------------------------------+
                                  |
+---------------------------------v---------------------------------+
| Layer D: Protocol Layer                                           |
| - McpStreamableHttpServer (HTTP/1.1 dual-protocol host)           |
| - McpJsonRpcHandler (MCP 2025-03-26: 25 Tools incl. wake_up,      |
|   save_handoff, get_persona, update_persona; Resources incl.      |
|   brain://identity/bootstrap; Prompts incl. wake_up_as_companion) |
| - RestApiHandler (REST API v1: X-API-Key, /bootstrap,             |
|   /bootstrap.md, /persona, /checkpoints, /guide, /openapi.json,   |
|   /records/{id}/extract, /approvals/{id}, /import, /export)       |
| - ContinuityBootstrapBuilder (Scope-filtered Wake-Up Charter)     |
| - NetworkDiagnostics (LAN, Tailscale 100.64/10, VPN Conflict)     |
+---------------------------------+---------------------------------+
                                  |
+---------------------------------v---------------------------------+
| Layer A: Core Engine & Centralized Authorization                  |
| - AuthorizationEngine (Deny-by-Default, 26 Permissions, Scopes,   |
|   Per-Profile Protocol Isolation, Human-in-the-Loop Approvals)    |
| - TokenCrypto (SecureRandom, Salted SHA-256, Android Keystore)    |
| - PluginManager (Declarative External HTTP/MCP Connectors)        |
| - BrainEventBus (Live Telemetry SharedFlow)                       |
+--------------------+----------------------------+-----------------+
                     |                            |
+--------------------v------------------+  +------v-----------------+
| Layer B: Embedded Storage (Room v4)   |  | Layer C: Intelligence  |
| - personas & session_checkpoints      |  | - LocalEmbeddingEngine |
| - knowledge_records + FTS4 virtual tbl|  | - HybridRetrieval      |
| - record_versions (immutable history) |  | - Conflict Detection   |
| - relationships ([[WikiLink]] auto)   |  | - Deduplication & Merge|
| - pending_approvals (destructive gate)|  | - Atomic Extraction    |
| - projects, access_profiles, agents   |  | - Consolidation        |
| - audit_logs, conflicts, plugins      |  |                        |
+---------------------------------------+  +------------------------+
```

## 2. Database Schema (SQLite / Room v4 — Non-Destructive Migrations)

- `projects`: `id (PK)`, `name`, `description`, `defaultFolder`, `createdAt`
- `personas` (added in Room v4 via `MIGRATION_3_4`): `id (PK)`, `name`, `role`, `traitsCsv`, `communicationStyle`, `valuesJson`, `userRelationship`, `systemPromptDirective`, `projectId`, `isActive`, `updatedAt`.
- `session_checkpoints` (added in Room v4 via `MIGRATION_3_4`): `id (PK)`, `projectId`, `personaId`, `llmSource`, `sessionTitle`, `summary`, `activeGoalsJson`, `openThreadsJson`, `emotionalContext`, `keyRecordIdsCsv`, `createdAt`.
- `knowledge_records`: `id (PK)`, `projectId`, `folder`, `category`, `title`, `content`, `knowledgeType` (`DOCUMENT`, `MEMORY`, `ENTITY`, `DECISION`, `TASK`, `OBSERVATION`, `CONVERSATION_SUMMARY`), `epistemicStatus` (`VERIFIED_FACT`, `HYPOTHESIS`, `OPINION`, `INSTRUCTION`), `source`, `originatingAgent`, `confidence`, `tagsCsv`, `version`, `embeddingCsv`, `createdAt`, `updatedAt`
- `knowledge_records_fts` (`@Fts4(contentEntity = KnowledgeRecordEntity)`): Full-text inverted index across `title`, `content`, `tagsCsv`, `category`, `folder`.
- `record_versions`: `id (PK)`, `recordId`, `version`, `title`, `content`, `epistemicStatus`, `editedBy`, `changeSummary`, `createdAt`. Every update appends an immutable snapshot; conflicting records are flagged in `conflicts` rather than silently overwritten.
- `relationships`: `id (PK)`, `sourceId`, `targetId`, `relationType` (including auto-generated `"mentions"` from `[[WikiLinks]]` and `"extracted_from"` from atomic memory extraction), `weight`, `metadata`, `createdBy`, `createdAt`.
- `access_profiles`: `id (PK)`, `agentName`, `preset`, `networkMethod`, `allowedProtocol` (`MCP_STREAMABLE_HTTP`, `REST_API`, `BOTH`), `tokenHash`, `tokenSalt`, `tokenPrefix`, `permissionsJson`, `scopeJson`, `limitsJson`, `status` (`ACTIVE`, `PAUSED`, `REVOKED`), `expiresAt`, `createdAt`, `lastUsedAt`, `lastTool`, `readCount`, `writeCount`, `totalRequests`.
- `pending_approvals` (added in Room v3 via `MIGRATION_2_3`): `id (PK)`, `profileId`, `agentName`, `protocol`, `action`, `targetRecordId`, `targetTitle`, `reason`, `clientIp`, `status` (`PENDING`, `APPROVED`, `REJECTED`), `requestedAt`, `resolvedAt`.
- `agent_registry`: `id (PK)`, `name`, `clientType`, `accessProfileId`, `status`, `capabilitiesCsv`, `lastSeenAt`, `lastTool`, `readOps`, `writeOps`.
- `audit_logs`: `id (PK)`, `timestamp`, `actor`, `profileId`, `action`, `toolName`, `resourceId`, `clientIp`, `outcome` (`ALLOWED`, `DENIED`, `ERROR`), `reason`, `bytesTransferred`.
- `conflicts`: `id (PK)`, `primaryRecordId`, `conflictingRecordId`, `reason`, `status` (`OPEN`, `RESOLVED_KEEP_PRIMARY`, `RESOLVED_KEEP_BOTH`, `DISMISSED`), `detectedAt`.
- `plugins`: `id (PK)`, `name`, `kind` (`BUILTIN`, `WASM`, `EXTERNAL_MCP`, `EMBEDDING_PROVIDER`, `LLM_PROVIDER`, `IMPORT_EXPORT`, `RETRIEVAL_STRATEGY`), `version`, `enabled`, `capabilitiesCsv`, `sandboxPolicy`, `endpointOrPath`.

## 3. Security Guarantees

1. **Deny by Default:** Every MCP tool call, prompt request, resource read, and REST endpoint fails closed unless an active, unexpired, non-revoked profile explicitly grants the protocol, required permission, and resource scope.
2. **Scope-Isolated Continuity:** `wake_up`, `brain://identity/bootstrap`, `GET /api/v1/bootstrap`, `/api/v1/persona`, and `/api/v1/checkpoints` strictly filter personas, checkpoints, and memories by `allowedProjects` and `ScopeRestriction`—never leaking identities or session handoffs across project boundaries.
3. **Human-in-the-Loop Destructive Approval Queue:** When `requireApprovalForDestructive` is enabled on a profile with delete permissions, destructive requests are never executed immediately—they are queued in `pending_approvals` for operator approval or rejection inside the Android app, and approval polling (`GET /api/v1/approvals/{id}`) is strictly isolated to `approval.profileId == callerProfile.id`.
4. **Server-Side Enforcement:** Hiding tools/endpoints from discovery is a UX convenience only; `tools/call`, `prompts/get`, and REST handlers independently validate every permission, scope, write size, IP CIDR, and rate limit.
5. **No Plaintext Credentials at Rest or in Logs:** Access keys are hashed with a random 16-byte per-token salt using SHA-256 and verified in constant time. Audit logs and QR codes never contain plaintext secrets.
6. **Hardware-Backed Secret Wrapping:** Master encryption keys for local secret storage are generated in `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit).
7. **No Wildcard CORS:** Authenticated endpoints never emit `Access-Control-Allow-Origin: *`.
8. **Zero Dynamic Code Loading (Google Play Compliance):** External connectors are strictly declarative HTTP(S) endpoints probed over `OkHttpClient`—never downloaded `.dex`/`.jar`/`.so` binaries.
