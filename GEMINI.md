# Workspace Rules (PixelPlayer AI DJ Fork)

## Token & Quota Guardrails
- **Never run terminal, Gradle, ADB, or build commands** unless explicitly asked. I run builds and tests locally.
- **Zero repo scanning:** Do NOT list, search, or crawl the codebase. Read ONLY `BUILD_STATE.md` plus the exact file paths named in my prompt. Ask before opening more than 5 files or reading large files in full.
- **One-pass edits, compact output:** Do not restate the plan, explain basic Kotlin, or add unsolicited refactors. Reply ONLY with:
  1. Created/modified file paths
  2. Any required Gradle dependency, Hilt binding, or Manifest hook
- **No tool bloat:** Avoid redundant file re-reads inside the same turn.

## Architecture Constraints
- Place all custom code in an isolated `dj/` package (`analyzer/`, `reorder/`, `mixer/`, `ai/`, `ui/`).
- Use a **separate Room database (`DjDatabase`)** keyed by MediaStore track ID/URI. Never modify PixelPlayer's upstream Room tables or migrations.
- Touch existing PixelPlayer files ONLY for thin integration hooks (DI wiring, player callbacks, UI entry points). Never refactor working upstream code.
- Write fast pure-JVM unit tests (JUnit/Coroutines) for logic layers; avoid heavy Robolectric tests unless requested.

## State Handoff
- After completing a task, update `BUILD_STATE.md` (keep total file under 80 lines) with new file paths, class names, and key public method signatures so the next fresh chat needs zero exploration.
