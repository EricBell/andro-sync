# Syncing-Gallery — Android Gallery (Local‑First, WebDAV‑backed)

**Goal:** A native Android gallery app (Kotlin + Jetpack Compose) that keeps full local copies of photos/videos on each device and syncs changes with a home NAS accessed via WebDAV.

---

## Table of Contents
1. [Project Structure](#project-structure)
2. [Prerequisites](#prerequisites)
3. [Quick NAS WebDAV sanity check](#quick-nas-webdav-sanity-check)
4. [Running the app locally](#running-the-app-locally)
5. [Using this project with Claude Code](#using-this-project-with-claude-code)
6. [Milestones & Development Flow](#milestones--development-flow)

---

## Project Structure
```
Syncing-Gallery/
├─ CLAUDE.md          ← Architectural guardrails, package layout, sync rules, milestones.
├─ README.md          ← This file.
├─ spec.md            ← Original spec (not used by Claude but kept for reference).
├─ app/
│   └─ src/...
└─ ...
```
- `CLAUDE.md` contains the strict rules, directory layout, database contract, sync algorithm, and milestones that Claude Code must follow.
- All source lives under `app/src/main/java/com/localgallery/...` as described in `CLAUDE.md`.

---

## Prerequisites
| Item | Why you need it |
|------|-----------------|
| **Android Studio** (latest stable, e.g., 2024.2+) | To open the project, build APKs, and run on a device/emulator. |
| **Physical Android device** (phone or tablet) **or** an emulator with Play Store/GAPPS optional | The app uses scoped‑storage APIs that work best on a real device. |
| **Home NAS with WebDAV enabled** (QNAP, Synology, etc.) | Central sync hub. The default HTTPS port is **5006**. |
| **Network access** (same LAN, optionally Internet with port‑forwarding) | To reach the NAS from the phone. |
| **Git** (optional) | To version‑control your work. |

---

## Quick NAS WebDAV Sanity Check
Before diving into code, verify that your NAS WebDAV endpoint is reachable from your development machine (or the phone you’ll use).

1. **Find your NAS IP** (e.g., `192.168.1.249`).
2. **Test raw TCP** (from a terminal on your dev machine):
   ```bash
   nc -zv 192.168.1.249 5006
   ```
   - **Open** → service listening.
   - **Closed** → firewall or NAS not serving WebDAV on that port.
3. **Test HTTP via curl** (replace `tacobe:foodfood` with a valid QNAP user):
   ```bash
   curl -s -o /dev/null -w "%{http_code}" -u tacobe:foodfood https://192.168.1.249:5006/webdav/
   ```
   - **200** → service up, credentials accepted.
   - **401** → correct user/password but auth required.
   - **000** → connectivity problem (check IP, firewall, ping).
4. **Browser test** (optional): open `https://192.168.1.249:5006/webdav/` in a browser. You should see an XML directory listing or a 401 page.

If you get `000` or a timeout, troubleshoot:
- Verify the NAS IP (`ping 192.168.1.249`).
- Ensure the NAS WebDAV service is **Enabled** in QNAP Control Panel → Network & File Services → WebDAV.
- Check your router/firewall isn’t blocking port 5006.
- If you’re outside the LAN, forward port 5006 to the NAS’s internal IP.

> **Tip:** Keep the URL handy; you’ll paste it into the app’s “Settings → NAS Configuration” screen during Milestone 2.

---

## Running the App Locally
1. **Clone / open the repo**
   ```bash
   git clone <repo-url>
   cd Syncing-Gallery
   ```
   Or open the `Syncing-Gallery` folder directly in Android Studio (`File → Open`).

2. **Sync Gradle files** – Android Studio will automatically resolve dependencies the first time you build.

3. **Connect a device** or start an emulator:
   ```bash
   # List attached devices
   adb devices
   # Or launch an emulator:
   emulator -avd <avd-name> -netdelay none -netfast
   ```

4. **Build & install debug APK**
   ```bash
   ./gradlew assembleDebug   # creates app/build/outputs/debug/app-debug.apk
   ./gradlew installDebug     # installs on the connected device
   ```

5. **First launch** – The app will ask for permissions (storage, network). Grant them.

6. **Configure NAS** (Milestone 2):
   - Open **Settings** in the app.
   - Enter your NAS URL, e.g., `https://192.168.1.249:5006/webdav`.
   - Enter the username/password you use for QNAP WebDAV.
   - Press **Test Connection** – you should see a success toast if the sanity checks above passed.
   - Optionally toggle **MANAGE_EXTERNAL_STORAGE** if you want deletes/moves to work without repeated OS prompts.

7. **Initial sync** – On app start (or pull‑to‑refresh) the app will:
   - Check NAS reachability.
   - Scan local media store.
   - Download the remote manifest.
   - Apply the delta‑sync algorithm described in `CLAUDE.md`.

---

## Using This Project with Claude Code
Claude Code (the coding agent you’re interacting with) should **always read `CLAUDE.md` first** before touching any source files. The file contains:

- **Package layout** – where each logical layer lives.
- **Strict architectural guardrails** – e.g., identity by content hash, tombstone deletions, safety fuse.
- **Milestones** – a sequential list of what to implement and when to stop for review.
- **Testing rules** – unit‑test requirements for Milestone 3+.

### Recommended Workflow
1. **Tell Claude Code to start at Milestone 1** (or any specific milestone you choose). Example prompt:
   ```
   "Read CLAUDE.md and implement Milestone 1 only. When done, run ./gradlew assembleDebug and wait for my review."
   ```
2. **Claude Code should not jump ahead** – after finishing a milestone, it must:
   - Run the build (`./gradlew assembleDebug`).
   - Run the associated unit tests (`./gradlew testDebugUnitTest`).
   - Summarize changes and ask for the next milestone.
3. **Keep the NAS URL handy** – Claude Code may need to test the “Test Connection” button (Milestone 2). Provide the real URL (e.g., `https://192.168.1.249:5006/webdav`) in the prompt so it can verify connectivity.
4. **Respect the safety fuse** – any deletion plan that would exceed *10 files* or *10 % of the library* must pause and emit `SyncState.AwaitingDeleteConfirmation`. Claude Code must honour this.
5. **Unit‑test expectations** – for Milestone 3+, Claude Code must write JUnit tests in `app/src/test/` covering the nine test cases listed in `CLAUDE.md` under "Testing Rules".

### Quick cheat‑sheet for Claude Code
| Action | Prompt example |
|--------|----------------|
| **Start fresh** | “Read `CLAUDE.md`. Implement Milestone 1 only. When finished, run `./gradlew assembleDebug` and stop.” |
| **Move to next milestone** | “Now implement Milestone 2. Add the NAS Settings screen and `WebDavNasClient`. Test the connection with `https://192.168.1.249:5006/webdav`.” |
| **Add sync engine** | “Implement `SyncEngine` per the algorithm in `CLAUDE.md`. Write the nine unit tests under `app/src/test/` and run them.” |
| **UI actions (delete/move)** | “Add Delete and Move‑to‑Folder UI actions respecting the safety fuse. Ensure offline edits queue correctly.” |
| **Polish** | “Add Sync Status pill/banner and a read‑only Sync Log screen in Settings.” |

---

## Milestones & Development Flow (summary)

| Milestone | Core Deliverable |
|-----------|------------------|
| **1** | Project skeleton, local gallery UI, `MediaStoreSource`, `GalleryDatabase`, `Hasher`, `GalleryRepository`. Pull‑to‑refresh stub. |
| **2** | Settings screen, NAS credentials storage, `WebDavNasClient` (checkConnection, get/put/move/trash), “Test Connection” button. |
| **3** | `SyncEngine` with delta reconciliation, deletion safety fuse, pull‑to‑refresh & app‑open triggers, unit tests (9 cases). |
| **4** | UI Delete & Move actions, offline edit queue, flushing when NAS reachable. |
| **5** | Sync Status banner, Sync Log screen, final polish, edge‑case handling. |

After each milestone, **run the build and tests**, then **ask for review** before proceeding. This keeps diffs small and verifiable.

---

## Need Help?
- If you hit a `000` curl result, double‑check the NAS IP and firewall (see the “Quick NAS WebDAV sanity check” section).
- For any error messages from the app, consult the **Sync Log** in Settings or the Android Studio Logcat.
- Feel free to ask for clarification on any rule in `CLAUDE.md` or for a deeper dive into a specific module.

Happy syncing! 🚀