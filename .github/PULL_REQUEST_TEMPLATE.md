## Summary
<!-- Briefly describe what this PR changes and why. -->

## Type of Change
- [ ] Bug fix
- [ ] Performance improvement
- [ ] Mod compatibility fix
- [ ] Documentation / CI / tooling

## Verification
- [ ] `bash build.sh` succeeded cleanly
- [ ] `bash tests/run_unit_tests.sh` passed (`JavaParallelBackend` & `Panama-CPU-AVX2`)
- [ ] `bash tests/run_mixin_audit.sh` passed (if touching 1.16.5 mixins)
- [ ] `./gradlew build runGameTestServer` passed for each touched port
- [ ] Tested on a live server (if touching mixins, threading, or chunk/explosion hooks)

## Notes
<!-- Mention any config changes, compatibility notes, or benchmark numbers. -->
