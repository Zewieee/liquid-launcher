## Summary
Briefly explain what this Pull Request changes and why.

## Verification
- [ ] `python scripts/check-maintenance.py --offline` passes with `0 leaks, 0 forbidden binaries`
- [ ] `.\build.ps1 -CompileOnly` and pure-JVM host tests (`Fix155HostTest`–`Fix158HostTest`) succeed cleanly
- [ ] On-device ART suites (`.\validation\run-checks.ps1`) pass (or explain why N/A)
- [ ] No new unjustified permissions, hard-coded local paths, LAN IPs, secrets, keystores, or binaries committed
- [ ] D-pad focus and 60fps rendering verified (for UI changes)
