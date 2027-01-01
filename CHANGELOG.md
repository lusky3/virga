# Changelog

All notable changes to this project are documented here. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- Crash reports now work in the GitHub and Google Play versions if you turn them on. Earlier
  versions had the option but could not send anything. Reports show real class and method names.
  Reporting is still off until you turn it on, and nothing else about what is sent has changed.
  Thread dumps in a report get the same clean-up of paths as the stack trace.
- Two-way sync no longer overwrites newer cloud files after you clear your sync history. In every
  version up to 0.4.0, tapping Clear history (or 30 days without a successful run of that task)
  made the next run of a two-way task rebuild its starting point with the phone winning: a file
  that was newer in the cloud was replaced by the older copy on your phone, and a file you had
  deleted in the cloud came back, with no error shown. Whether a two-way task has its starting
  point is now decided from the files rclone keeps for it, which history does not touch, and
  existing two-way tasks keep theirs when you update. When a rebuild really is needed (first run,
  a changed folder or account, or missing files), the newer copy of each file is kept instead of the
  phone's. The only thing a rebuild cannot know is what you deleted since the last sync, so such
  files can come back once. Deleting an account now also drops its two-way starting points, so a new
  account with the same name starts from a clean rebuild.
- A sync no longer depends on notifications being allowed: if you have turned them off, the sync
  still runs and finishes, and simply shows no notification. The progress notification also says
  "1 file" instead of "1 files".

## [0.4.0] - 2026-12-30

### Privacy

- Crash reporting is now off by default in every version, including the GitHub one. Tapping Skip
  during setup always means no, and the choice you make survives rotating the screen. A "yes"
  saved by an earlier version is ignored, so you start at off and can turn it on in Settings.
- The privacy policy link in About works again, and the policy now matches what each version does.
- Run logs and crash reports now hide more kinds of credentials (rclone `pass`, keys, SAS
  URLs, connection strings, Authorization headers), and crash reports also hide local paths,
  including ones that contain spaces. The app no longer claims that account and folder names are removed from crash reports.

### Security

- Another app can no longer slip Virga's own private files (such as saved sign-in keys) into a share. Sharing to Virga now accepts only files from other apps, lists their names before you tap Upload, and says how many items were left out. A share with no file, such as plain text, now explains that there is nothing to upload instead of closing. If an upload fails, the share screen now stays open and says so instead of closing after a moment.
- With App Lock on, the share screen, the widget setup screen and the "Sync all" shortcut now ask you to unlock before showing your accounts or tasks or starting a sync. With App Lock off they work as before.
- A share from another app that contains an empty item no longer crashes Virga, or a sync that is running. An unreadable share is treated as empty and explained.
- Sign-in tokens written as a `{...}` block (with or without spaces) are now hidden in full in run logs and crash reports, instead of only the first word.
- Crash reports now contain only what the privacy policy lists: the app version, the Android version, the error message and the stack trace. The install ID, device model, language, time zone and the trail of recent screens are no longer sent, and Virga no longer sends session pings.

### Changed

- The bundled rclone is updated from 1.74.2 to 1.76.1, which includes security fixes in rclone and in Go's networking libraries.

### Fixed

- An account that has lost its sign-in (for example a Google Drive account made by 0.1.0, or one you signed out of) no longer shows rclone's raw "empty token found" text in the file browser. It now says "Virga needs you to sign in to "Name" again. Your tasks and settings are kept." with a "Sign in again" button that opens the sign-in right away. The account menu now always offers "Re-authenticate" (and "Sign out") for Google Drive, OneDrive and Dropbox accounts, Test connection and the file browser mark the account as needing sign-in when that is the reason they failed, and signing in again keeps the account's other settings instead of rebuilding it. No message tells you to delete and re-add an account any more.
- Virga no longer crashes on launch when updating from 0.1.0. Saved tasks, remotes and history
  are kept. 0.3.1 has this crash.
- A Mirror from a very large folder no longer fails at the "does the source have files" check after one minute; that check now waits up to 30 minutes, and still stops if you cancel.
- A one-off sync that is waiting to retry after an error now says so, and choosing Run or Sync now starts it right away instead of waiting up to 5 hours (it may still wait for a network connection). A sync that is transferring is never interrupted by this.
- The Preview warning for a Download mirror now says files are deleted on your phone, not on the cloud side.
- A sync started by a folder change, a Wi-Fi or charging trigger, the widget, the Quick Settings tile, the "Sync all" shortcut or the notification's Retry now follows the task's own settings. A task set to Wi-Fi only no longer uploads over mobile data, and a task set to charging only waits for a charger. Automatic triggers also wait out quiet hours and start when they end, keeping all their retries for network errors. A sync that has to wait shows as "Waiting" on its task and can be cancelled there. "Sync now" and "Sync all" inside the app ask first when a task's settings aren't met, and one yes runs it once without changing the task.
- Accessibility: in light mode the green-blue "running" text and the status icons on the Home header now have enough contrast to read. TalkBack can open a sync task from the list. In the file browser, selecting a folder with TalkBack selects it instead of opening it, and each row says whether it is selected. Unlabeled buttons, the on/off switch on each task, the hour and minute buttons and several settings switches now have clear names, and bottom sheets respect "remove animations". The sort menu marks the chosen order with a check mark.
- Setup on the Google Play version no longer shows a "Storage access not yet granted" page for
  all-files access it never asks for, and the battery page now explains the settings list that
  version really opens.
- On every permission page in setup the button says what it does (for example "Open battery
  settings"), and a "Continue without" button lets you move on without granting.
- A scheduled day-and-time backup that is due but waiting for Wi-Fi, charging or storage is no longer cancelled when you open the app, the phone restarts or you cancel another run; it still runs once the conditions are met. Cancelling a run of an interval schedule no longer restarts it the next time the app opens or the phone restarts. Changing a running task to a day-and-time schedule or to manual-only no longer leaves the old schedule firing or stops the running sync, and a day-and-time run that starts a moment early still queues the next one.
- Adding Google Drive, OneDrive, and Dropbox accounts now works without built-in
  OAuth client IDs (including on F-Droid builds) by routing to rclone sign-in
  with optional custom client credentials, and custom OAuth keys can be entered
  from the provider picker even when built-in keys exist.
- The standalone Add Cloud Account screen no longer closes immediately when
  existing accounts finish loading, and now shows sign-in errors, field prompts,
  and a cancel option while signing in.
- Turning the phone sideways no longer closes the Add/Edit Cloud Account sheet or loses what you
  typed. Unsaved text is kept in memory while the sheet is open; saving writes the changed fields to the app's account settings.
- Editing an existing account no longer pre-fills fields marked sensitive.
- Two-way sync tasks no longer fail when "Max deletes before abort" is set above 100. That limit only applies to mirror tasks, as the field already says.
- The first-sync wizard no longer offers Two-way for a folder picked with Android's folder picker. Two-way is greyed out with a short explanation, and choosing such a folder after picking Two-way switches the direction to Upload, instead of saving a task that then refused to run.
- A Mirror sync no longer empties its destination when the source is empty or can't be read, including a cloud folder that holds only empty folders: it needs at least one file to sync, at any depth and after the task's filters, size and age rules, before it deletes anything, and otherwise stops and says why. Mirrors also stop after 100 deleted files unless you set another "Max deletes before abort", and the message says which setting to raise. A mirror that fails to delete because of permissions, the network or a sign-in problem now shows that real cause and can retry. Mirror and Move on a real folder now check all-files access first. On Android 8 to 10, syncing no longer crashes while checking it, Upload mirrors on a real folder run with the storage permission, and Move and Download mirrors ask you to choose the folder again instead of asking for an all-files permission that doesn't exist there. A folder that stops being readable during the copy, or a cancel while downloaded files are written back, no longer crashes the app, leaves the run showing as running, or leaves temporary copies behind. The names of files that couldn't be copied are kept even if the sync then fails to start, and one unreadable local file no longer asks you to sign in again.
- Large files on slow storage are no longer skipped while copying a folder picked on Play builds: the 30-second limit now applies to a read that stops making progress, not to the whole file. A read that never returns no longer hangs the run. Files that couldn't be copied are listed as failed and the run shows "completed with errors", or fails if nothing could be copied. Cancelling or crashing during that copy no longer leaves the run as running, and leftover temporary copies are removed when the app starts.
- Scheduled day-and-time syncs no longer stop for good after a failed run, and a cancelled or edited schedule no longer leaves extra runs behind. Cancelling a run (from the notification, the task list or the summary) now keeps the schedule, "Cancel all" cancels the running syncs instead of starting new ones, and schedules lost under earlier versions are restored when the app starts.
- Picking a local folder in the task editor or first-sync wizard no longer crashes on Android 8 to 10 (API 26 to 29).
- Searching or filtering sync tasks to zero matches now keeps the search bar and filters visible and offers a Clear filters button.
- Clearing sync history now asks for confirmation and warns that all history will be permanently removed.
- One-way conflict notices can now be dismissed, and resolving conflicts (including in bulk) never moves or deletes files for one-way notices.
- Tapping Save in the task editor now highlights missing or invalid fields and expands the Advanced section when an advanced field has an error.
- Open-source licenses on the About screen now display on top of the page instead of behind it.
- A backup that fails before copying anything (server unreachable, sign-in
  rejected, missing remote or source folder) is now reported as failed and retried
  where it makes sense, instead of showing "Sync complete" with 0 files. A run
  that finished with errors no longer clears a remote's "sign in again" flag, and
  a sign-in error during such a run sets it.

## [0.3.1] - 2026-06-27

### Added

- Three distribution builds — GitHub, Google Play, and F-Droid. The F-Droid
  build excludes Sentry at compile time, so it ships with no telemetry.
- First-launch crash-reporting consent, off by default (and absent entirely from
  the F-Droid build).

### Changed

- Backups now survive a flaky or failing local source — for example, an SD card
  that goes read-only on I/O errors — instead of hanging and aborting the whole
  run. A stalled copy/backup records partial success and keeps the files that
  already transferred (mirror and move still hard-fail), the wedged file is named
  in the error, and a stall is never retried.
- SAF staging enforces a per-file read timeout and deletes partial output, so a
  truncated file can't be uploaded.
- A pre-sync source health probe sample-reads the source and fails fast when it
  is unresponsive, rather than stalling mid-run.

### Security

- 0.3.0 security-audit follow-ups: the F-Droid build clears inherited OAuth and
  Sentry baked secrets, debug-signing environment identifiers were renamed, and a
  Play-manifest CI guard was added.

## [0.3.0] - 2026-06-21

### Added

- On-device browser OAuth for backends without a bundled sign-in (e.g. Box).
- Browse and pick the destination folder from an in-app remote folder picker in
  the first-sync wizard, including creating a new folder inline.
- On-demand connectivity test for a remote from its card menu.
- Google Play AAB (app bundle) release path.

### Changed

- Importing a config now warns before it replaces your remotes.
- Old per-run sync logs are pruned automatically instead of growing without bound.
- Distinct per-ABI `versionCode`s; the ~300 MB universal APK was dropped, and ABI
  splits are gated off for the Play bundle.

### Fixed

- Google Drive sign-in: the OAuth redirect activity is declared in the app
  manifest so the redirect routes correctly.
- First-sync summary action buttons wrap instead of squeezing the Verify button;
  remote-form quota spinner, name-field gating, and deferred field errors.

### Security

- Excluded the encrypted `virga.db` from cloud backup and device-to-device
  transfer.
- Validate the dedupe mode and strip NUL bytes from share names.
- Bundled the rclone MIT license text.

## [0.2.0] - 2026-06-14

### Added

- Configure any rclone provider by hand — Box, Dropbox, OneDrive, Google Drive,
  pCloud, and more — signing in with OAuth or bringing your own credentials.
- Daemon-mediated OAuth for providers without a bundled sign-in.
- Crypt and wrapper remotes (union, alias, and others).
- Import and export of the rclone config.
- A standalone About screen.

### Changed

- Backups continue past unreadable files and report an error summary instead of
  stopping at the first failure.

## [0.1.0] - 2026-06-04

First pre-release. Everything below is what the 0.1.0 build ships; since there's
no prior version, it's all new.

### App

- Backs up and syncs phone storage to cloud storage through a bundled rclone
  engine. Pick a local source, a remote destination, and a direction: upload,
  download, or two-way bisync.
- Sync tasks carry a schedule (15 min up to daily, or manual-only), Wi-Fi-only
  and requires-charging constraints, separate Wi-Fi/metered bandwidth caps, and
  include/exclude filter globs.
- Background execution runs in a foreground `dataSync` WorkManager worker with a
  progress notification; a boot receiver re-registers schedules after reboot, and
  an opt-in persistent watchdog keeps long syncs alive on aggressive OEMs.
- Two storage paths depending on flavor: the `foss` build takes
  `MANAGE_EXTERNAL_STORAGE` for direct filesystem access (SD card and storage
  root), while the `play` build stages through SAF so it works under
  scoped storage.
- Screens: a Home tab with lifetime transfer/run stats, the sync task list and
  editor, remote management, a remote file browser, sync history, bisync
  conflict resolution, settings, and a four-step onboarding pager. A Glance
  home-screen widget and a Quick Settings tile surface sync status outside the
  app.

### Remotes and OAuth

- In-app OAuth 2.0 + PKCE for Google Drive, OneDrive, and Dropbox via Custom
  Tabs, with `state` validation and the verifier kept in-process, so no client
  secret ships in the APK. Google Drive uses the reverse-DNS redirect its Android
  OAuth client requires; OneDrive and Dropbox use a verified HTTPS App Link
  (`https://lusk.app/virga/oauth/callback`, backed by a hosted
  `assetlinks.json`).
- For anything else, import an existing `rclone.conf` or configure a remote by
  hand (S3, WebDAV, SFTP, and the rest of rclone's backends). Config export is
  available too.

### Engine and data

- rclone v1.74.2, cross-compiled 16 KB-page-aligned for `arm64-v8a`,
  `armeabi-v7a`, and `x86_64`, shipped in-APK as `librclone.so` and run as a
  remote-control daemon. The daemon binds to loopback only, on a random port,
  authenticated with a per-session bcrypt htpasswd credential.
- `RcloneEngine` drives the daemon over its JSON RC API: daemon lifecycle,
  `listRemotes` / `createRemote` / `deleteRemote` / `listDir` / `sync` /
  `bisync`, with sync progress polled back as a `Flow`.
- The `rclone.conf` (OAuth tokens, credentials) is encrypted at rest with an
  Android Keystore-backed key and decrypted only for the running daemon.
- Room stores remotes, sync tasks, run history, and bisync conflicts; DataStore
  holds preferences. Conflict detection pairs rclone's `.conflict1`/`.conflict2`
  files and offers keep-first / keep-second / keep-both.

### Privacy

- No analytics or trackers. Crash reporting is opt-in (Sentry), off until the
  user turns it on, and redacts file paths, remote names, and tokens.

### Build, CI, and distribution

- Multi-module Kotlin + Jetpack Compose (Material 3 Expressive) + Navigation 3 +
  Hilt + Coroutines/Flow, on a shared `core:designsystem`.
- `foss` and `play` flavors; ABI splits plus a universal APK; R8-minified,
  baseline-profiled, signed release builds.
- CI runs build, unit + Roborazzi screenshot tests, lint, and CodeQL on every
  PR, with coverage (Kover → Codecov + SonarCloud) and secret/dependency scans
  (GitGuardian, Snyk, Semgrep, Socket). Tagging `vX.Y.Z` builds, signs, and
  publishes the FOSS APKs with checksums.
- Showcase site at <https://lusky3.github.io/virga/>, deployed from `gh-pages/`
  on `main` via Actions.

[Unreleased]: https://github.com/lusky3/virga/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/lusky3/virga/compare/v0.3.1...v0.4.0
[0.3.1]: https://github.com/lusky3/virga/compare/v0.3.0...v0.3.1
[0.3.0]: https://github.com/lusky3/virga/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/lusky3/virga/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/lusky3/virga/releases/tag/v0.1.0
