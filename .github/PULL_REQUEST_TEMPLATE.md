## Summary
<!-- Briefly explain what this PR changes and why. -->

## Related Issues
<!-- Closes #123 -->

## Privacy & Values Check ([VALUES.md](VALUES.md))
- [ ] Adds **zero** telemetry, analytics, ads, Firebase/FCM, or mandatory central servers
- [ ] Preserves end-to-end encryption (`libsignal` PQXDH / RFC 9605 SFrame / AES-256-GCM) and Safety Number verification
- [ ] Contains **zero** backdoors, key escrow, or silent downgrade paths

## Verification Checklist
- [ ] `cargo test --manifest-path rust/Cargo.toml --workspace` passes
- [ ] `cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings` passes with 0 warnings
- [ ] `./android/gradlew -p android testDebugUnitTest lintDebug assembleDebug` passes
- [ ] `./scripts/verify-16kb-alignment.sh` passes (if native `.so` changed)
- [ ] Updated docs (`README.md`, `docs/PROTOCOL.md`, `docs/HOW_IT_WORKS.md`, `docs/THREAT_MODEL.md`, `GuidesScreen.kt`) where applicable
