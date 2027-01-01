<div align="center">

<img src="docs/images/header.png" alt="Virga — weather for your data" width="720">

# Virga

**Weather for your data.** A modern Android app that backs up and syncs your phone's
storage to any cloud (including the microSD root in the GitHub and F-Droid
versions), powered by
[rclone](https://rclone.org). One-way and two-way sync, scheduled in the background,
with your credentials encrypted on the device.

[![Build](https://github.com/lusky3/virga/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/lusky3/virga/actions/workflows/build.yml)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-1E6FD9.svg)](LICENSE)
[![Version](https://img.shields.io/badge/version-0.4.0%20·%20pre--release-FFB868.svg)](https://github.com/lusky3/virga/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84.svg?logo=android&logoColor=white)](https://github.com/lusky3/virga)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose%20·%20Material%203-7F52FF.svg?logo=kotlin&logoColor=white)](https://github.com/lusky3/virga)
[![Powered by rclone](https://img.shields.io/badge/powered%20by-rclone-3F87C2.svg?logo=rclone&logoColor=white)](https://rclone.org)
[![Website](https://img.shields.io/badge/website-lusky3.github.io%2Fvirga-1FA8A0.svg)](https://lusky3.github.io/virga/)

**Package:** `app.lusk.virga` · **License:** Apache 2.0 · **minSdk:** 26 (Android 8.0)

</div>

> Status: pre-release, built on rclone 1.76.1. The engine, data layer,
> background sync, and the full screen set are implemented and tested. See
> [Project status](#project-status) for what's done and what's still open.

## How it works

Virga ships a per-ABI rclone binary inside the APK (as `lib/<abi>/librclone.so`,
which Android extracts as an executable). On demand it launches rclone in
remote-control daemon mode bound to a random localhost port with random
per-session credentials, and drives all operations over rclone's authenticated
JSON RC API. rclone owns per-file delta detection; Virga owns task definitions,
scheduling, and run history (in an encrypted-config + Room setup).

```
WorkManager (periodic) ──► SyncWorker (foreground dataSync) ──► rclone RC daemon
                                   │                                  ▲
                                   └── progress ──► notification      └── localhost HTTP+JSON
```

## Architecture

Multi-module, Kotlin-only, Jetpack Compose + Material 3, Hilt DI, Room,
DataStore, WorkManager, Coroutines/Flow.

| Module | Responsibility |
|--------|----------------|
| `app` | Application, single Activity, Compose navigation, DI aggregation |
| `core:common` | Shared domain models, errors, dispatchers |
| `core:designsystem` | Theme (color, type, motion) and reusable Compose components |
| `core:database` | Room entities/DAOs (remotes, tasks, runs, conflicts) |
| `core:datastore` | App preferences (DataStore) |
| `core:rclone` | rclone binary mgmt, RC daemon lifecycle, RC API client, engine, encrypted config |
| `core:data` | Repositories tying the data sources together |
| `sync-worker` | WorkManager worker, foreground service, scheduler, boot receiver |
| `feature:sync` | Sync task list + editor, first-sync wizard, run details and logs, sync history, conflict resolution |
| `feature:stats` | Home tab and stats: lifetime transfer/run stats |
| `feature:remotes` | Remote management (OAuth + manual config + config import) |
| `feature:explorer` | File browser for remote contents |
| `feature:settings` | App settings |

Build-support modules sit alongside these: `rclone-build` cross-compiles the
native binary, and `benchmark` holds the Macrobenchmark + baseline-profile run.

The full design rationale lives in [`specs/virga-android/spec.md`](specs/virga-android/spec.md).

## Building

Prerequisites:

- JDK 21
- Android SDK (platform 36, build-tools 36) + NDK `27.2.12479018`
- Go 1.27.5+ (only needed if you don't have prebuilt rclone binaries in
  `core/rclone/src/main/jniLibs/`)

The `:app` module has three flavors, `github`, `fdroid` and `play`. Always use
flavor-qualified tasks; a bare `assembleDebug` is ambiguous.

```bash
# Debug APKs, the same command CI runs. The :rclone-build module
# cross-compiles librclone.so on demand if the binaries are missing; if they
# are already on disk the Exec task is a no-op.
./gradlew assembleGithubDebug assembleFdroidDebug assemblePlayDebug

# Force a rebuild of the rclone binaries:
rm -rf core/rclone/src/main/jniLibs && ./gradlew :rclone-build:buildRcloneBinaries

# Unit tests (all modules)
./gradlew test

# Lint: every library module plus the all-files (github/fdroid) and Play manifests
./gradlew lintDebug :app:lintGithubDebug :app:lintPlayDebug

# Screenshot tests (Roborazzi); regenerate baselines with
# ./gradlew recordRoborazziDebug :app:recordRoborazziGithubDebug
./gradlew verifyRoborazziDebug :app:verifyRoborazziGithubDebug

# Instrumented + end-to-end sync tests (require a running emulator/device)
./gradlew :app:connectedGithubDebugAndroidTest

# Release builds (signed only when the release keystore variables are set)
./gradlew assembleGithubRelease   # per-ABI APKs
./gradlew bundlePlayRelease       # Play app bundle
```

Debug APKs land in `app/build/outputs/apk/<flavor>/debug/` (one per ABI:
`arm64-v8a`, `armeabi-v7a`, `x86_64`). Release APKs go to
`app/build/outputs/apk/<flavor>/release/` and are unsigned unless a keystore is
configured. The Play bundle goes to `app/build/outputs/bundle/playRelease/`.
See the [Release workflow](#release) for the keystore-signing CI path.

### Flavors & distribution

| Flavor | Where | Storage access | Crash reporting | Update check |
|---|---|---|---|---|
| `github` | GitHub Releases (per-ABI APKs) | All files access, including the SD-card root | Sentry compiled in, off until you turn it on | Checks GitHub Releases |
| `fdroid` | F-Droid (per-ABI APKs) | All files access, including the SD-card root | None: Sentry is not compiled in | None |
| `play` | Google Play (AAB) | Folders you pick with Android's folder picker (SAF); no all-files access | Sentry compiled in, off until you turn it on | Google Play's in-app update prompt |

ABI splits produce per-ABI APKs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) for the
`github` and `fdroid` flavors. There is no universal APK, because each ABI's
`librclone.so` is about 100 MB. The Play build is an AAB, so Google delivers a
single matching ABI per device. The optional foreground-service watchdog is
not in the Play build.

## Storage permissions

rclone needs real filesystem paths, which `content://` SAF URIs cannot provide.

- **GitHub and F-Droid:** on Android 11 and later the app asks for
  `MANAGE_EXTERNAL_STORAGE` (All files access), which lets it sync any folder
  including the SD-card root. On Android 8 to 10 that setting doesn't exist, so
  the app asks for the older storage permission instead. With it, Upload
  mirrors on a real folder work. Move and Download mirrors are not available
  there, and a folder chosen with the folder picker supports copies only.
- **Google Play:** the manifest strips `MANAGE_EXTERNAL_STORAGE`. You choose
  folders with Android's folder picker, and Virga copies them through a staging
  area before and after rclone runs. Syncing the whole SD-card root needs the
  GitHub or F-Droid APK.

## OAuth / BYO credentials

Virga ships an in-app OAuth 2.0 + PKCE flow for **Google Drive, OneDrive, and
Dropbox**: tap a provider chip in the Add-remote dialog → Custom Tabs opens the
provider's sign-in page → the redirect comes back to `OAuthRedirectActivity` →
the code is exchanged for tokens and a remote is created via rclone's RC API.
State is validated, PKCE binds the code to a verifier kept in-process, and no
client secret ships in the APK.

The redirect URI differs by provider. Google's Android OAuth client only accepts
a reverse-DNS scheme derived from the client ID, so Google Drive uses that.
Microsoft and Dropbox accept an HTTPS redirect, so they use a verified Android
App Link (`autoVerify`, backed by `docs/well-known/assetlinks.json` served from
the site); the OS routes the callback straight back into the app with no
scheme-hijack window. An earlier build used a `virga://` custom scheme for these,
which the App Link replaced.

| Provider | Redirect URI |
|---|---|
| Google Drive | `com.googleusercontent.apps.<client-id-prefix>:/oauth2redirect` (auto-derived) |
| OneDrive | `https://lusk.app/virga/oauth/callback` |
| Dropbox | `https://lusk.app/virga/oauth/callback` |

### Registering your own client IDs

OAuth client IDs are public-by-design for PKCE mobile clients but they bind
the redirect to your specific developer account. They are **not** checked
into git. To provide your own:

1. Register a client with the provider:
   - **Google:** Cloud Console → APIs & Services → Credentials → Create
     credentials → **OAuth client ID** → **Android**. Package name:
     `app.lusk.virga` (or `app.lusk.virga.debug` for debug builds). SHA-1:
     `keytool -list -v -keystore <your.jks> -alias <alias>`. Under
     **Advanced settings**, **enable Custom URI scheme**. Enable the **Google
     Drive API** for the project, and add your test Google account under
     **OAuth consent screen → Test users**.
   - **Microsoft:** Azure Portal → App registrations → New registration →
     register `https://lusk.app/virga/oauth/callback` as a Web/SPA redirect.
     Point your own App Link domain there if you fork (update the manifest
     intent-filter host and host your own `assetlinks.json`).
   - **Dropbox:** developers.dropbox.com → My apps → Create app → Scoped
     access → Full Dropbox → add `https://lusk.app/virga/oauth/callback`.

2. Add the client IDs to `local.properties` (already gitignored):

   ```properties
   oauthClientId.gdrive=123-abc.apps.googleusercontent.com
   oauthClientId.onedrive=…
   oauthClientId.dropbox=…
   ```

   CI can use env vars instead: `VIRGA_OAUTH_CLIENT_ID_GDRIVE`,
   `VIRGA_OAUTH_CLIENT_ID_ONEDRIVE`, `VIRGA_OAUTH_CLIENT_ID_DROPBOX`.

3. Rebuild. The matching Google reverse-DNS redirect-URI scheme is wired into
   `OAuthRedirectActivity` via a manifest placeholder at build time.

### Alternatives if you don't want to register a client

- **Import an `rclone.conf`** authorized on desktop — Remotes screen →
  **Import**. Works for any backend, including pre-authorized OAuth remotes.
- **Manual config** for credential-based backends (S3, WebDAV, SFTP, …):
  Remotes → **+** → fill in type and `key=value` parameters.

## Release

Tagging a commit with `vX.Y.Z` (or running the `Release` workflow manually)
builds the per-ABI `github` release APKs (`arm64-v8a`, `armeabi-v7a`,
`x86_64`), signs them with a keystore stored in repo secrets, generates a
`SHA256SUMS.txt`, and creates a draft GitHub Release with auto-generated
notes, which is published by hand. It also builds the signed Play bundle (`bundlePlayRelease`) and keeps it as
a workflow artifact for upload to the Play Console; it isn't attached to the
release. The F-Droid build is made by F-Droid from the source. See [`.github/workflows/release.yml`](.github/workflows/release.yml).

The workflow reads these from the `production` environment. The keystore and
its passwords are secrets; the alias is non-sensitive, so it's an Actions
**variable** (`vars.RELEASE_KEY_ALIAS`), not a secret.

| Name | Type | Purpose |
|---|---|---|
| `RELEASE_KEYSTORE_BASE64` | secret | `base64 -w0 your.jks` |
| `RELEASE_KEYSTORE_PASSWORD` | secret | keystore password |
| `RELEASE_KEY_PASSWORD` | secret | key password |
| `RELEASE_KEY_ALIAS` | variable | key alias inside the store |
| `VIRGA_SENTRY_DSN` | secret | Sentry address baked into the `github` and `play` builds. Required: a release fails without it |
| `SENTRY_AUTH_TOKEN` | secret | Sentry token that uploads the R8 mapping so crash reports show real class and method names. Required: a release fails without it, and also if Sentry rejects it |
| `OAUTH_CLIENT_ID_{GDRIVE,ONEDRIVE,DROPBOX}` | secret | OAuth client IDs (optional; leave empty to use rclone's own sign-in for that provider). OneDrive also accepts `VIRGA_OAUTH_CLIENT_ID_ONEDRIVE`, which wins if both are set |

The two Sentry secrets are given only to the two build steps. The F-Droid build never uses
them: it has no Sentry code and an empty address even if they are set. Pull request, debug and
contributor builds need neither and send nothing. `SENTRY_ORG` and `SENTRY_PROJECT` default to
`lusktech` and `virga`.

A tag-triggered release **will not publish unsigned APKs**: after the build, a
gate fails the run if any `*-unsigned.apk` is present, so missing or wrong
keystore config breaks the release rather than shipping unsigned. Release tags
must match `vMAJOR.MINOR(.PATCH)(-suffix)?`; the workflow rejects anything else,
which also blocks shell injection via a crafted tag.

Per-release notes can be written ahead of time at `docs/release/<tag>.md`; if
present they become the GitHub Release body, with GitHub's list of pull requests
added below it.

The workflow creates the release as a **draft**. Install the signed APK from the
draft over the previous version, check that tasks and accounts survive, then
press Publish on GitHub. Re-running the workflow for the same tag updates the
draft (or the published release) instead of adding a second one. The in-app
update check reads `releases/latest`, which ignores drafts, so nobody is told
about a version until it is published.

## Project status

Implemented and verified:

- ✅ Multi-module scaffold → installable APKs (all ABIs)
- ✅ rclone cross-compile pipeline as a Gradle module (`:rclone-build`)
- ✅ Data layer: Room, DataStore, Keystore-encrypted rclone.conf
- ✅ RcloneEngine: daemon lifecycle, RC API client, sync/bisync/list/config
- ✅ Storage access (All files access on GitHub/F-Droid with volume enumeration; SAF staging on Play)
- ✅ Background sync: WorkManager + foreground `dataSync` worker + scheduler + boot receiver
- ✅ UI: Home stats tab, sync task list/editor, remotes (OAuth + manual +
  import + delete), file browser, sync history, conflict resolution, settings,
  onboarding — on a shared design system (`core:designsystem`)
- ✅ OAuth 2.0 + PKCE browser flow (Custom Tabs) for Google Drive, OneDrive, and
  Dropbox; Google via reverse-DNS scheme, the rest via a verified App Link —
  see [OAuth / BYO credentials](#oauth--byo-credentials)
- ✅ Opt-in crash reporting (Sentry in the GitHub and Play versions, off until the user enables it; tokens, credentials and local paths are removed)
- ✅ Unit tests across engine, RC client, OAuth, ViewModels, scheduler, etc.,
  plus Roborazzi screenshot tests
- ✅ Instrumented tests including an **end-to-end real-rclone sync** that
  proves the bundled binary, daemon, RC API, and sync engine all work on device
- ✅ R8-minified release build with a generated baseline profile; cold-start ~2 s
- ✅ CI: build + test + CodeQL on every PR; tag-driven signed release workflow
- ✅ Showcase site deployed to GitHub Pages from `gh-pages/` via Actions
- ✅ Three distribution flavors (`github`, `fdroid`, `play`), with the Play
  manifest stripped of all-files access and the F-Droid build free of Sentry

Outstanding:

- ⏳ First-party release OAuth clients: without them, add a Google Drive,
  OneDrive or Dropbox account through rclone sign-in, your own client IDs, or
  an `rclone.conf` import
- ⏳ Play Store / F-Droid listings (screenshots need refreshing)
- ⏳ Baseline-profile measurement on physical hardware for the real startup delta

See [`specs/virga-android/tasks.md`](specs/virga-android/tasks.md) for the full task breakdown.

## License

Apache 2.0 — see [LICENSE](LICENSE). Clean-room rewrite; no GPL code copied.
rclone is distributed under its own MIT license.
