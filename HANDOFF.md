# Syncing-Gallery: handoff

Written 2026-12-23, after PR #17 (Check NAS) was merged. `master` is at `cdf470f`. Read `CLAUDE.md` first: it holds the architecture rules, the data contract and the milestone plan. This file records what has happened since, what is verified, and what comes next.

## What the app is

A native Android gallery (Kotlin, Compose, Material 3) for one person's phone and tablet. Both devices keep full local copies in `MediaStore`. A home QNAP NAS, reached over WebDAV, is the hub. Sync is two-way, identifies photos by content hash, never hard-deletes, and soft-deletes on the NAS by moving files to `.trash/`. The app is called **Syncing-Gallery**; the application id is still `com.localgallery`.

## Working agreements (from the owner)

- **Issue first.** For any new feature or fix, write a GitHub issue from the requirements, wait for approval, and only then implement. Put open questions and a recommendation in the issue. Replies like "approved, use your recommendations" accept them.
- **One milestone at a time.** After a milestone: build, run unit tests, summarise, stop for review.
- **Commit, push, merge only when asked.** The usual flow is: "commit, push, open the PR", then "merge", then "switch to master and delete the branch" (local and remote). Commit messages end with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`; PR bodies end with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- **Privacy.** Never put the owner's email, NAS credentials or certificate contact details in issues, logs or external requests. The owner types NAS credentials into the app's Settings screen; never ask for them.
- `.vscode/` is untracked and belongs to the owner: never commit it. `mockup/images/` and `mockup/images.js` are gitignored personal data.

## Status

| # | What | State |
|---|------|-------|
| 1 | Static HTML mockup | merged |
| 3 | Milestone 1: local gallery UI | merged |
| 5, 6 | Limited-access banner; rename to Syncing-Gallery | merged |
| 8 | Milestone 2: NAS settings and WebDAV client | merged, verified on the real phone and NAS |
| 10 | Milestone 3: sync engine, manifest, deletion safety fuse | merged |
| 11 | Sync only selected folders | merged, verified on the real phone and NAS (files landed) |
| 14 | Keep syncing when the phone locks; resume interrupted syncs | merged, emulator-verified; **not yet confirmed on the phone** |
| 16 | Check NAS (re-upload files missing from the NAS) | merged, emulator-verified; **not yet tried on the real NAS** |

No issues are open. Next in the plan: **Milestone 4** (Delete and Move-to-Folder in the viewer, multi-select in the gallery, offline edits queued and flushed). No issue has been drafted yet. Then Milestone 5 (status banner, sync log screen).

## How to build and test

```bash
export JAVA_HOME=/usr/lib/jvm/zulu-21-amd64      # required
./gradlew assembleDebug testDebugUnitTest         # 184 tests, all passing at handoff
./gradlew installDebug                            # add ANDROID_SERIAL=<id> when two devices are attached
./gradlew --stop                                  # run after builds; memory is tight (about 7.8 GB)
```

Stack: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, compileSdk and targetSdk 37, minSdk 29. Tests are JUnit4 with `kotlinx-coroutines-test` and MockWebServer3. Test names cannot contain `:` (Android rejects it).

## How sync works now

All sync logic is in `sync/`. UI never touches Room, MediaStore or OkHttp.

- **`SyncScope`**: the folders the user ticked in Menu > Folders to sync. A folder includes its subfolders. Nothing selected means nothing syncs and no network call is made. Files outside the scope are never uploaded, moved or deleted; moving a file out of a synced folder is not treated as a delete.
- **`Reconciler`** (pure): decides per content hash what to do: upload, download, mark synced, move either way, delete either way, tombstone. Last-write-wins on `updatedAtMillis`.
- **`DeleteFuse`**: more than 10 deletes, or more than 10% of the selected library, holds the whole delete batch and shows a confirmation dialog. The rest of the sync still runs.
- **`SyncEngine`**: one run at a time. Steps: reachability, local scan, manifest, plan, fuse, execute (state saved after every action), commit manifest (re-read, merge, write, verify). The first sync against a NAS never deletes (`lastSyncMillis == null`).
- **`SyncController`**: owns state; triggers are app start (throttled to once a minute), pull-to-refresh, and `SyncWorker`. A connection lost mid-run is `Interrupted`, shown as "Sync paused after X of Y. It will continue when your phone is on Wi-Fi", and a Wi-Fi-only `SyncWorker` finishes it.
- **Foreground service** (`SyncForegroundService`, `SyncNotifications`): a "Syncing photos" notification with progress plus CPU and Wi-Fi locks, so locking the screen does not stop a sync. The first sync asks for notification permission once.
- **Check NAS** (`verifyNas` in the engine, Menu card): lists the NAS (`NasClient.listFiles`, `NasListing` parser), re-uploads files that are gone from the NAS but still on the phone, reports files missing everywhere, and counts unknown NAS files. It never deletes or trashes anything.
- **NAS layout**: media at `{base}/{relativePath}{displayName}`; trash at `.trash/...`; index at `.gallery_index/manifest.json`. The app trusts the manifest, which is why files removed from the NAS by hand are not noticed by a normal sync; use Check NAS, or delete `.gallery_index` on the NAS to force a full re-upload.

## Things that will bite you

- **Android 17 local-network permission.** Apps targeting 37 are silently blocked from local addresses without `ACCESS_LOCAL_NETWORK` (connections just hang and look like a timeout). It is declared and requested at runtime on the first Test connection.
- **Emulator networking.** The emulator app cannot reach the host at `10.0.2.2`. Use `adb -s emulator-5554 reverse tcp:8080 tcp:8080`, a `localhost` URL, and `adb shell pm grant com.localgallery android.permission.ACCESS_LOCAL_NETWORK`. Target devices explicitly (`adb -s ...`) when a phone and the emulator are both attached.
- **Emulator test setup (not in the repo).** Earlier sessions used a small file-backed Python WebDAV server and scripted taps. The server lived in a session scratchpad and is gone; recreate one if needed. Prefer `uiautomator dump` to find tap coordinates instead of guessing; blind taps landed on the wrong screens several times. Start the emulator and server with `setsid nohup ... & disown`, record the real pids (`ss -ltnp`, `pgrep`), and stop only those.
- **Full-library upload.** Before folder selection, sync meant uploading the whole library. Now it is limited to ticked folders. A large folder's first upload is slow; keep an eye on it.
- **Small libraries and the fuse.** With under about 100 selected items, a single delete can exceed 10%, so the fuse trips often. This is intended.
- **Skipped items.** Downloads into folders Android does not allow for media, and same-name different-content clashes, are skipped and logged, never overwritten.
- **Identity.** A photo's id is a fast hash (size plus first and last 64 KB). The full SHA-256 is stored in the manifest and verified on download and on re-adoption. `CLAUDE.md` asks for a full hash check before every upload or delete; uploads currently re-check the fast hash and record the full one, not compare against a stored one.
- **Not built yet.** No UI for deleting or moving photos (Milestone 4), so a sync never starts a delete from the phone side on its own except for files the user deleted outside the app. No sync log screen or status banner (Milestone 5; the in-memory `SyncLog` exists).

## What is verified, and where

- **Real phone and real QNAP NAS (owner-confirmed):** NAS settings and certificate pinning, test connection, folder selection, uploading a folder.
- **Emulator against a stand-in WebDAV server:** first sync, downloads of files added by "another device", local and remote moves, deletes through the fuse dialog and Android's own delete prompt, locking the screen mid-sync, a dropped connection mid-sync and resuming, Check NAS restoring a deleted folder.
- **Not yet done:** a long locked-screen sync on the phone (Samsung power management may need the app set to Unrestricted battery use); Check NAS on the real QNAP (its folder listings may differ from the test servers); the tablet layout; the worker resuming by itself without a manual refresh.

## Suggested next steps

1. Owner tests the current `master` build on the phone: a bigger folder with the screen locked, then Check NAS on a small folder. Install with `ANDROID_SERIAL=<phone id> ./gradlew installDebug`.
2. Draft the Milestone 4 issue for approval: delete (tombstone) and move-to-folder in the viewer, multi-select in the gallery, offline queueing. Decide how the 10-delete fuse should treat many deletes the user chose on purpose in multi-select.
3. Milestone 5: sync status pill, sync log screen, and fold in the small messages that exist today (Paused, Check NAS result).
