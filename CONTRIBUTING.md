# Contributing to Liquid Launcher

Thank you for your interest in contributing to **Liquid Launcher**!

## Design & Engineering Principles

1. **Frameless Clear Glass & D-pad First:** Keep surfaces frameless and translucent (`Clear Glass`), avoid cluttering the Home or Music Stage UI, and ensure every interactive element works cleanly with a standard Android TV remote D-pad (no pointer-only targets or focus traps).
2. **60fps & Low-RAM Discipline:** Avoid per-frame allocations or JNI calls inside `onDraw` / animation loops, use idle-expiring bounded worker pools (`allowCoreThreadTimeOut(true)`), and register all caches with `MemoryTrimmer`.
3. **Honest Lyrics & Privacy:**
   - Highlight karaoke word/segment timing **only** when real timestamps exist.
   - Never scrape bulk offline lyrics or read private storage, cookies, or login tokens of third-party apps.
   - All network calls must enforce HTTPS, explicit host allowlists, timeouts, SSRF guards (where user/app URIs are fetched), and strict payload caps.
   - Any new backup store or LAN transfer route must preserve the explicit allowlist and secret-key denylist in `LauncherBackupPolicy` / `LanCompanionProtocol`.
4. **Native JNI Safety:** Keep `native/` free of external crate dependencies, preserve `-Wall -Wextra -Werror` on C shims, maintain 16 KB ELF page alignment, keep JNI exports aligned with `native/build.ps1` assertions, and keep dynamic `NEEDED` libraries restricted to Android NDK system libs.

## Security Hygiene (Mandatory)

Before opening a Pull Request, run the offline hygiene check and verify your diff contains **none** of the following:
- `.env` files, `.keystore` / `.jks` / `.pem` files, passwords, tokens, cookies, or certificate hashes.
- Hardcoded local filesystem paths or private LAN IP addresses.
- Compiled binaries (`.apk`, `.jar`, `.dex`, `.so`, `.class`, `.idsig`) or decompiled third-party base APK directories (`work/`).

```powershell
python scripts/check-maintenance.py --offline
```

## Development Workflow

1. Fork the repository and create a focused branch (`git checkout -b feat/your-change`).
2. Fetch and SHA-256 verify pinned Maven libraries:
   ```powershell
   .\scripts\fetch-libs.ps1
   ```
3. Compile overlay + bridge and run pure-JVM host tests (no Android TV required):
   ```powershell
   .\build.ps1 -CompileOnly
   .\bridge\build.ps1
   .\validation\run-checks.ps1 -HostOnly
   ```
4. If you have an Android TV test device, run all 43 default ART verification suites (and add pure-JVM or ART assertions for your change under `validation/`):
   ```powershell
   .\validation\run-checks.ps1 -Tv <your-tv-ip:5555>
   ```
5. Re-run `python scripts/check-maintenance.py --offline`, then open a Pull Request describing the motivation, architectural impact, and verification results.
