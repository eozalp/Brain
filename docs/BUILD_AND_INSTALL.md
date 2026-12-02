# BRAIN — Build, Installation & MCP Client Configuration Guide

## 1. Building the Android APK

```bash
# Compile debug APK
gradle :app:assembleDebug

# Run full unit & Robolectric security/MCP/database test suite
gradle :app:testDebugUnitTest
```

Output APK location: `app/build/outputs/apk/debug/app-debug.apk`.

## 2. Hosting Modes & Network Setup

### Local Network (LAN)
1. Open **Server Management** in Brain.
2. Select **Local Network** bind mode (port `8765` default) and tap **Start Server**.
3. Use **Share MCP** to create an access profile restricted to your LAN CIDR (e.g., `192.168.1.0/24`).

### Tailscale (Private Tailnet — Recommended for Remote Access)
1. Install and sign into the official Tailscale Android app.
2. Ensure no competing Android VPN app is active (Android allows one active `VpnService`).
3. In Brain **Server Management**, verify the detected `100.x.y.z` Tailscale IPv4 address.
4. Restrict the access profile's Allowed IP Ranges to `100.64.0.0/10` (Tailscale CGNAT). No public port forwarding is required.

### Public Internet (HTTPS Reverse Proxy / Tunnel Only)
Never expose cleartext HTTP directly to the public internet. Terminate TLS 1.3 via Caddy, Nginx, or Cloudflare Tunnel forwarding to Brain's local/tailnet MCP endpoint, and enforce strict token expiration + rate limits.

## 3. Example MCP Client Configurations

### OpenCode (`opencode.json`)
```json
{
  "mcp": {
    "brain": {
      "type": "remote",
      "url": "http://100.64.x.y:8765/mcp",
      "headers": {
        "Authorization": "Bearer <ONE_TIME_BRAIN_TOKEN>"
      }
    }
  }
}
```

### Claude / Streamable HTTP Client (`mcp_servers.json`)
```json
{
  "mcpServers": {
    "brain": {
      "transport": "streamable-http",
      "url": "https://brain.example.com/mcp",
      "headers": {
        "Authorization": "Bearer <ONE_TIME_BRAIN_TOKEN>"
      }
    }
  }
}
```

### Gemini CLI (`settings.json`)
```json
{
  "mcpServers": {
    "brain": {
      "httpUrl": "http://192.168.1.42:8765/mcp",
      "headers": {
        "Authorization": "Bearer <ONE_TIME_BRAIN_TOKEN>"
      }
    }
  }
}
```

## 4. Cross-Platform Single-Executable Roadmap
- **Phase 1–5 (Implemented):** Pure-Kotlin 5-layer engine, Room FTS4 storage, centralized granular authorization, embedded MCP Streamable HTTP server (20 tools), hybrid local retrieval, Android foreground service, 12-screen dark-first M3 console, and automated security tests.
- **Phase 8 (Desktop & CLI):** Package `:brain-core` + `McpStdioTransport` + `McpStreamableHttpServer` into single-file executables for Linux, macOS, and Windows via GraalVM Native Image / Kotlin Native with SQLite FTS5 & WASM plugin isolation.
