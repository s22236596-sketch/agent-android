# AGENT

Offline Android assistant (Kotlin, Jetpack Compose, LiteRT-LM). GitHub Actions builds the APK and runs unit + emulator smoke tests (`Actions → Build APK → artifact AGENT-debug-apk`).

## Included
- **Persistent chats** with live background generation service, ongoing status notification, answer-ready/error alerts, and approval Allow/Deny notification actions.
- **Local LiteRT-LM models**: catalog downloads with SHA-256 verification & progress bar, `.litertlm` import with live progress bar, per-model Load / Unload / Delete (with confirmation), GPU with CPU fallback, and configurable **context window (4K / 8K / 16K / 32K)** with automatic 4K fallback.
- **Thinking & Effort levels** (`Low`, `Medium`, `Max`) with reactive quick-toggle chips in the composer synced with Settings.
- **Multimodal & Smart Project ZIP**: photo, camera, video frames, audio, PDF, DOCX, text, and **smart Project ZIP** indexing (skips `node_modules/`, `build/`, `.git/`, lock/minified files, query-aware ranking, plus offline `zip_list`, `zip_search`, and `zip_read` tools).
- **Voice notes** with live waveform recording bar (bounded shutdown, thread-safe PCM).
- **Web & Image Search** with **ChatGPT-style Sources strip** (website favicon + 1-word short name, up to 3 chips + `+N more` bottom sheet with full titles/snippets/links) and SSRF hardening.
- **Full MCP 2025 Streamable HTTP** client: Tools, Resources, Prompts, Ping, custom headers, session DELETE cleanup, `mcp_status` inspection tool, interactive **Try Tool** inspector, 1-tap presets (GitHub Remote MCP, DeepWiki, Context7), and **OAuth 2.1 + PKCE browser sign-in** (RFC 9728 / 8414 / 7591 / 8707 via `agent://oauth/callback`).
- **GitHub plugin** (12 tools: repos, code search, branches, read file/dir, issues/PRs, comments, commits, Actions runs, create issue & comment with approval) + searchable Repo Browser with Copy & Send to chat + 1-tap bridge to official GitHub Remote MCP.
- **Polished UI/UX & Permissions**: animated screen transitions, menu card with live badges, Add/Tools bottom sheet, pulsing status dots, thinking wave, interactive permission & battery-optimization controls, and diagnostics log with secret redaction.

## Not included
Online AI providers, legacy `.doc` files, on-device code execution, audio track of videos.
