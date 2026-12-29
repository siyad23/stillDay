# Stillday for Windows

The Windows app runs the same planner screens as the phone in a phone-shaped window. It lives in the `desktop` module (Compose for Desktop) and shares `domain`, `core` and `ui` with Android.

What it adds on the PC:
- **Window:** opens at 412×892, resizes only within a phone-like shape (about 9:19.5, at least 360×720), never maximizes or goes full screen, and remembers its size and place.
- **Tray:** closing the window keeps Stillday in the tray so reminders and sync continue. Tray menu: *Open Stillday*, *Quit*. Starting Stillday again brings the running window forward (one instance per user).
- **Start with Windows:** Settings → *This PC*. Adds `Stillday` under `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`, which starts the installed app hidden in the tray (`--background`). Only available in the installed app.
- **Reminders:** Windows notifications from the same reminder rules as the phone, shown while Stillday runs. Clicking one opens its screen. Categories are set per PC (Settings → Reminders → *Notification categories*).
- **Google Drive:** sign-in through your browser; syncs about 2 s after a change and checks Drive every 10 s while running.
- **Same-Wi-Fi sync with the phone:** Settings → *Sync with your phone*. Edits reach the other device within about a second (see below).
- **Automatic updates:** Settings → *App updates*. Checks GitHub Releases daily, verifies the installer, installs it and reopens Stillday.
- Phone-only: widgets, the Fajr wake alarm, location detection.

Data lives in `%APPDATA%\Stillday` (planner records `planner.json`, settings, Drive connection, encrypted Drive sign-in, paired phones, safety copies, window position). Uninstalling keeps it; delete the folder to start over. The app itself installs to `%LOCALAPPDATA%\Stillday`, which uninstalling and upgrading remove completely. So downloaded updates go beside it, to `%LOCALAPPDATA%\Stillday Updates`, and are deleted at the next start. The last update's Windows Installer log stays there as `install.log`.

## Build and run

From the project folder in Git Bash:

```bash
export JAVA_HOME="$(ls -d .tools/jdk17/*/ | head -1)" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
./gradlew :desktop:test          # desktop unit tests
./gradlew :desktop:run           # start the app from source
STILLDAY_DATA_DIR="$TEMP/stillday-test" ./gradlew :desktop:run   # use a throwaway data folder
```

`--quit` stops a running Stillday (`Stillday.exe --quit`), which is handy before reinstalling.

## Package an MSI

```bash
./gradlew :desktop:packageMsi
```

The installer appears in `desktop/build/compose/binaries/main/msi/Stillday-<version>.msi`. The Compose plugin downloads WiX on first use. The MSI installs per user (no administrator prompt) with a Start menu entry and a desktop shortcut.

- **Version:** taken from `versionName` in `app/build.gradle.kts`, the same single source `scripts/release-version.py` checks. The Drive version code comes from `versionCode` there too.
- **Upgrades:** the MSI's UpgradeCode is fixed in `desktop/build.gradle.kts`; never change it, or Windows treats a new MSI as a different app. Install a newer MSI over the old one; data in `%APPDATA%\Stillday` stays.
- The MSI is not code-signed, so SmartScreen warns on first install (*More info → Run anyway*).
- **Icon:** `desktop/src/main/resources/stillday.ico` and `stillday.png` are drawn from the Android launcher art by `python scripts/make-desktop-icon.py desktop/src/main/resources`.

## Same-Wi-Fi sync with the phone

**Pairing (once):** on the PC open Settings → *Sync with your phone* → *Pair a phone*. On the phone open Settings → *Sync with your PC* → *Scan code* (Google Play services' scanner; no camera permission). Without Play services, choose *Type code* and enter the 52-character code shown under the QR code. Allow Stillday on **private networks** when Windows Firewall asks. Unpair from either side.

**How it works:**
- The PC listens on TCP port 48731 (any free port if that one is taken) and announces itself on the local network as `Stillday-<device id>` (`_stillday._tcp`, mDNS). The announcement contains only a random id.
- The phone connects while Stillday is open on it. Both sides prove they hold the pairing key (HMAC challenge-response); every message is then encrypted with AES-256-GCM using per-connection keys (HKDF). Pairing keys are stored with DPAPI on the PC and the Android Keystore on the phone.
- The PC serves its planner to the phone the way Google Drive does: its fingerprint is the revision and a write succeeds only if nothing changed since it was read. The phone runs the same sync engine and record-by-record merge it uses for Drive, with a separate common copy for the PC. The PC pushes every change; the phone sends its edits 300 ms after typing pauses.
- First pairing merges both planners: records on only one device are kept, records on both are merged field by field (later edit wins).
- Drive keeps working alongside: when the phone is away from home Wi-Fi, or Stillday is closed on it, changes travel through Drive instead.

**When it doesn't connect:** both devices must be on the same network, and some university, office and public Wi-Fi networks block devices from seeing each other. Sync then continues through Google Drive; a phone hotspot that the PC joins also works. Check that Windows Firewall allows Stillday on private networks and that the network is set to *Private*, not *Public*.

**Device check (developers):** `LanSyncDeviceTest` (Android) pairs with `LanPhoneHarnessTest` (desktop) running on the PC; the emulator reaches the PC at 10.0.2.2. Start the harness with `STILLDAY_LAN_HARNESS=<folder> ./gradlew :desktop:test --tests '*LanPhoneHarnessTest'`, then run the device test with `-e lanCode "$(cat <folder>/code.txt)"`.

## Updates and releases

The Windows app updates from the same GitHub release as the Android app. Pushing a `v*` tag runs `.github/workflows/release.yml`: the Android job creates the draft release, then the `windows` job (on `windows-2025`) runs `:desktop:test`, builds the MSI with the tag's version and attaches `Stillday-windows.msi`, `update-windows.json` (version, size, SHA-256) and `SHA256SUMS-windows.txt`. Publish the draft only after both jobs finish.

The app finds `update-windows.json` in the latest published release, accepts assets only from this repository over HTTPS, checks the size against GitHub's metadata, then checks the downloaded MSI's size and SHA-256 again right before running it. It quits, runs `msiexec /i … /passive /norestart` (progress bar, no questions) and opens Stillday again, also if the install was cancelled. Updating works only in the installed app, not from `:desktop:run`.

To give the published app Google Drive, add the repository secrets `STILLDAY_DESKTOP_CLIENT_ID` and `STILLDAY_DESKTOP_CLIENT_SECRET` (optional; without them the app says Drive isn't set up).

## Google Drive: the Desktop OAuth client

Drive on Windows needs a **Desktop app** OAuth client in the **same Google Cloud project** as the Android client, because Drive's hidden app folder belongs to the project: a client from another project cannot see the phone's backups. Create it as described in [GOOGLE_CLOUD_SETUP.md, Step 7](GOOGLE_CLOUD_SETUP.md#step-7-create-the-desktop-oauth-client-windows-app).

Then give the build its ID and secret. Never commit them. Either put them in your user-wide `~/.gradle/gradle.properties` (not the project's):

```properties
stilldayDesktopClientId=1234567890-abc.apps.googleusercontent.com
stilldayDesktopClientSecret=GOCSPX-...
```

or set environment variables before building (for CI, use repository secrets):

```bash
export STILLDAY_DESKTOP_CLIENT_ID=1234567890-abc.apps.googleusercontent.com
export STILLDAY_DESKTOP_CLIENT_SECRET=GOCSPX-...
```

They are compiled into a generated `DesktopBuildConfig`. Google states that a desktop app's client secret is not confidential, so shipping it in the app is expected; it still stays out of the repository. A build without them works fully offline and its Drive section says Drive is not set up.

How sign-in works: Stillday opens Google's consent page in your default browser and listens once on `http://127.0.0.1:<random port>/` for the answer (PKCE S256 and a random state protect it). It asks for `drive.appdata` plus `openid email` (to show which account is connected). The refresh token is stored in `%APPDATA%\Stillday\drive-tokens.bin`, encrypted with Windows DPAPI, so only your Windows account on this PC can use it. *Disconnect Drive* deletes it.

Sync follows the same rules as the phone: the same link, last-synced copy, record-level merge and, when a merge is not possible, the same *Choose which copy to keep* dialog. Safety copies go to `%APPDATA%\Stillday\backup-safety-copies`.
