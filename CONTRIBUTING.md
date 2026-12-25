# Contributing

1. Fork the repository and create a feature branch.
2. Keep pure policy/scoring logic decoupled from Android framework APIs (`PinyinHelper.java`, `AppFilterPolicy.java`, `SmartScoreEngine.java`, `CardRingRouter.java`, `AncsPolicy.java`) with matching JVM unit tests under `tests/`.
3. Run `make check` locally and verify all 5 Java test suites, sanitization, binary allowlist, and `inject_dex.py` checks pass.
4. Never commit local toolchain paths, real usage databases, keystores, or `out/` build artifacts.
