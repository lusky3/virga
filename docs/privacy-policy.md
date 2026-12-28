# Virga Privacy Policy

_Last updated: 2026-12-28_

Virga is an open-source file-sync utility. It is designed so that your data and
credentials stay on your device and go only to the cloud providers **you**
configure.

## What Virga accesses

- **Files you choose to sync.** Virga reads and writes the local folders and
  remote destinations you configure in a sync task. It does not scan or upload
  anything you have not configured.
- **Storage permission.** In the GitHub and F-Droid versions,
  `MANAGE_EXTERNAL_STORAGE` (or the legacy read permission on older Android) is
  used solely to let rclone read/write the folders you select, including
  SD-card storage. The Google Play version does not request it; it reaches only
  the folders you pick with the system folder picker.
- **Network.** Used only to transfer your files to/from the cloud providers you
  configure, and for the OAuth sign-in you initiate.

## What Virga stores

- **Remote credentials / OAuth tokens** are stored in an `rclone.conf` that is
  **encrypted at rest** using an Android Keystore-backed key, and excluded from
  cloud backup.
- **Task definitions and run history** (paths, schedules, transfer counts,
  errors) are stored locally in an app database and in per-run log files.
- **Android backup.** The app allows Android backup and device transfer, with
  exclusions. The encrypted `rclone.conf`, the app database, the settings
  store and the run logs are excluded, so your credentials, sync tasks and
  history are not copied to cloud backup. Other files in the app's private
  storage may be included.

## Crash reporting (optional, off by default)

The GitHub and Google Play versions include the Sentry crash-reporting library.
It is **off by default**. It starts only if you turn it on, either on the
"Help improve Virga" page during setup or later in Settings. Tapping Skip during
setup means no. You can turn it off again at any time in Settings.

When it is on, a crash report contains the app version, Android version, the
error message and the stack trace. Virga removes tokens, passwords, credential
values and local file paths from the report before it is sent, and does not
send your IP address or device identifiers on purpose. Error messages can still
contain other text, such as the name of a cloud account or folder, so Virga does
not promise that such names are removed. No file contents are sent.
Reports are processed by Sentry (sentry.io).

The F-Droid version does not contain the crash-reporting library and never sends
reports.

## Update check (GitHub version only)

The GitHub version checks for a newer release by requesting
`https://api.github.com/repos/lusky3/virga/releases/latest`. GitHub receives
the request, including your IP address, and handles it under
[GitHub's privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement).
The Google Play and F-Droid versions do not make this request; they are updated
through their stores.

## What Virga does NOT do

- No analytics, ads, or tracking SDKs. The only telemetry is the optional,
  off-by-default crash reporting described above.
- No transmission of your files or credentials to the developer or any server
  other than the cloud providers you configure.
- No account or sign-up with the developer.

## Data sharing

Virga shares your files only with the cloud providers you explicitly configure,
governed by **their** privacy policies. The developer receives your data only
if you turn on crash reporting, and then only what is described above.

## OAuth scopes

When you connect a cloud provider, Virga requests only the scopes it needs to
sync files for the destinations you configure:

| Provider | Scope | Purpose |
|---|---|---|
| Google Drive | `https://www.googleapis.com/auth/drive` | Read, write, and delete files you select for sync. Required for two-way sync to work. |
| OneDrive | `Files.ReadWrite.All`, `offline_access` | Read/write files; refresh token for unattended sync. |
| Dropbox | `files.content.write`, `files.content.read`, `files.metadata.read` | Read/write files in your Dropbox. |

The OAuth tokens returned by the provider are stored locally and only ever sent
back to that provider's servers. They are never sent to the developer or to any
third party.

## Your control

You can delete remotes, tasks, and history in-app at any time. Uninstalling the
app removes all locally stored data, including the encrypted config.

## Contact

File issues or questions on the project's repository.
