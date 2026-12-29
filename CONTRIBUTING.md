# Contributing to Virga

Thanks for your interest! Virga is a Kotlin/Compose Android app that syncs local
storage to cloud providers via rclone.

## Getting set up

1. Install JDK 21 and the Android SDK (platform 36, build-tools 36). NDK
   `27.2.12479018` and Go 1.27.5+ are only needed to build the rclone binaries.
2. Build: `./gradlew assembleGithubDebug assembleFdroidDebug assemblePlayDebug`
   (the three versions, as CI builds them). Always use flavor-qualified tasks; a
   bare `assembleDebug` is ambiguous. The `:rclone-build` module cross-compiles
   `librclone.so` on demand when it's absent and skips when the binaries
   already exist.

## Ground rules

- **Kotlin only.** No new Java sources.
- **Match the module boundaries.** UI in `feature:*`, data in `core:*`, no
  Room/rclone types leaking through public APIs where a domain model fits.
- **Keep files under ~500 lines.**
- **Tests for logic.** ViewModels, repositories, and the rclone engine should
  have unit tests (`./gradlew test`). Use MockK + Turbine +
  Truth, JUnit 5.
- **Run lint** before opening a PR:
  `./gradlew lintDebug :app:lintGithubDebug :app:lintPlayDebug`. Screenshot
  tests run with `./gradlew verifyRoborazziDebug :app:verifyRoborazziGithubDebug`;
  regenerate baselines with
  `./gradlew recordRoborazziDebug :app:recordRoborazziGithubDebug`.
- **No secrets** in commits. OAuth *client IDs* are public by design but stay
  out of git — set them in `local.properties` (`oauthClientId.*`) or via
  `VIRGA_OAUTH_CLIENT_ID_*` env vars, from where they reach BuildConfig. Client
  *secrets*, keystores, and tokens never get committed.

## Commit / PR

- Keep changes focused; one logical change per PR.
- Describe what and why. Link the issue it addresses, if there is one.
- CI must pass (build of all three versions, unit tests, lint, the Play manifest check and screenshot tests).

## rclone version bumps

The pinned version (currently v1.76.1) lives in `scripts/rclone-versions.env`,
which the Gradle build, `scripts/build-rclone.sh` and every workflow read. Bump
`RCLONE_VERSION` and `RCLONE_COMMIT` together, rebuild, and run the full test
suite before releasing.
