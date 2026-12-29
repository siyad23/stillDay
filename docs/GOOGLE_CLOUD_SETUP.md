# Set up Google Drive backup (Google Cloud Console)

Stillday's Drive backup talks to Google directly from your phone. There is no Stillday server and no API key in the app. Google identifies the app by its **package name and signing certificate**, so you register both in a Google Cloud project once. Allow about 15 minutes.

You need:
- A Google account (the one whose Drive will hold the backup).
- The Stillday APK you actually install, or its SHA-1 fingerprint (below).
- On the phone: Google Play services and that Google account signed in.

Menu names below match the Google Cloud Console as of late 2026. Google sometimes renames them; the console's search bar (top centre) finds each page by name.

---

## Step 1: Create a project

1. Open <https://console.cloud.google.com/> and sign in.
2. Click the project picker at the top left, then **New project**.
3. Name it, for example `Stillday`. Leave *Organization* as *No organization* and click **Create**.
4. Make sure the new project is selected in the project picker before continuing. Every later step applies to the selected project.

> Keep everything for Stillday in this one project. Drive's private app folder belongs to the project, so the phone app and the Windows app can only see each other's backups if their clients are in the same project.

## Step 2: Enable the Google Drive API

1. Go to **APIs & Services → Library** (or search for "Google Drive API").
2. Open **Google Drive API** and click **Enable**.

If you skip this step, Stillday reports that the Drive API is not enabled.

## Step 3: Configure the consent screen (Google Auth Platform)

1. Go to **APIs & Services → OAuth consent screen**. It opens **Google Auth Platform**. Click **Get started** if asked.
2. **App information:** App name `Stillday`; user support email: your address. **Next**.
3. **Audience:** choose **External**. **Next**.
4. **Contact information:** your email address. **Next**.
5. Agree to the Google API Services User Data Policy and click **Create**.

### Add the Drive scope

1. In Google Auth Platform, open **Data Access**.
2. Click **Add or remove scopes**.
3. Find **Google Drive API, `.../auth/drive.appdata`** ("See, create, and delete its own configuration data in your Google Drive"). If it isn't listed, paste `https://www.googleapis.com/auth/drive.appdata` into **Manually add scopes**.
4. Tick it, click **Update**, then **Save**.

Stillday asks only for this scope. It reaches a hidden folder for the app's own files, not your other Drive files.

### Who may sign in

Open **Audience**. A new app starts in **Testing**:

1. Under **Test users**, click **Add users**, enter your Google account (and any other account you will use) and **Save**.
2. In Testing, Google may make you approve access again every 7 days. To avoid that, click **Publish app** to switch to **In production**. Publishing a personal app that only uses `drive.appdata` doesn't need Google's review. If the console says verification is required, stay in Testing and reconnect when asked.

## Step 4: Find the signing fingerprint (SHA-1)

Google only accepts sign-ins from an APK whose certificate you registered.

The Stillday releases published so far (1.0.23–1.0.30) are signed with this certificate:

```
SHA-1: 5D:AC:B5:5B:24:25:E5:28:57:8E:92:E7:4A:8C:35:EC:70:DE:86:47
```

To check an APK yourself, run this in PowerShell from the project folder, changing the APK path:

```powershell
$env:JAVA_HOME = (Get-ChildItem '.tools\jdk17' -Directory | Select-Object -First 1).FullName
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs 'C:\path\to\Stillday.apk'
```

Use the line `Signer #1 certificate SHA-1 digest`. Google wants it with colons in pairs and upper case, as shown above.

If you later sign releases with a different key, such as the permanent key in GitHub secrets (`A4:D1:01:2A:E9:F3:29:FE:BB:F2:F0:7F:D6:B7:1B:FA:33:A7:59:E5`), add another Android client for that fingerprint in Step 5 as well.

## Step 5: Create the Android OAuth client

1. In Google Auth Platform, open **Clients** and click **Create client**.
2. **Application type:** **Android**.
3. **Name:** for example `Stillday Android`.
4. **Package name:** `dev.stillday.app`
5. **SHA-1 certificate fingerprint:** the value from Step 4.
6. Click **Create**. You don't need to copy the client ID or download anything; the app is matched by package and fingerprint.

Changes can take **5 minutes or more** to apply.

## Step 6: Connect in Stillday

1. Open Stillday and go to **Settings → Google Drive automatic backup** (or the first-run screen).
2. Choose **Start a new Drive backup**. To restore a backup made earlier on another phone, choose **Restore from Google Drive** instead.
3. Pick your Google account and allow the access Google shows.
4. The status should read **All changes backed up**. Edit something; within a few seconds it should show waiting, then backed up again.

---

## Troubleshooting

| What Stillday or Google shows | Cause | Fix |
|---|---|---|
| "Google Drive authorization needs setup… package and signing SHA-1" (developer error 10) | The installed APK's package or certificate isn't registered in this project | Recheck Step 4 against the APK actually installed, and Step 5's package `dev.stillday.app`. Wait 5–10 minutes after changes. |
| "Access blocked: Stillday has not completed the Google verification process" / "app is being tested" | Your account isn't a test user | Step 3 → **Audience → Test users**, or publish the app. |
| "The Drive API is not enabled" | Step 2 was skipped, or was done in another project | Enable the Google Drive API in the **same** project as the client. |
| "Reconnect Google Drive" after about a week | The app is still in Testing | Reconnect, or publish the app (Step 3). |
| Account picker doesn't appear | No Google Play services or no Google account on the phone | Add the account in Android Settings → Accounts. Emulators need a "Google Play" system image. |
| Restore list is empty | The backup was created by a client in a **different** Cloud project, or with another Google account | Use the same project and account. Files saved manually to My Drive can still be imported with Settings → Import backup. |
| "Google Drive is busy" / rate limit | Temporary | Stillday retries automatically. |

## Step 7: Create the Desktop OAuth client (Windows app)

The Windows app signs in through your browser, which needs one more client in the **same project** as the Android client (otherwise the PC cannot see the phone's backups):

1. Google Auth Platform → **Clients** → **Create client**.
2. **Application type:** **Desktop app**. **Name:** `Stillday Windows`. Click **Create**.
3. Copy the **Client ID** and **Client secret** from the dialog (or download the JSON). Google states that a desktop app's client secret is not confidential, so it ships inside the app, but keep both out of the repository.
4. Give them to the Windows build as `stilldayDesktopClientId` / `stilldayDesktopClientSecret` in your user `~/.gradle/gradle.properties`, or as the `STILLDAY_DESKTOP_CLIENT_ID` / `STILLDAY_DESKTOP_CLIENT_SECRET` environment variables. See [WINDOWS.md](WINDOWS.md#google-drive-the-desktop-oauth-client).

No redirect URI is needed: desktop clients accept the `http://127.0.0.1:<port>` address the app listens on. The Drive scope and test users from Step 3 apply to this client too. Stillday also asks for `openid email` to show which account is connected; these basic scopes need no extra setup.

In the Windows app, open **Settings → Google Drive automatic backup** and choose **Restore from Google Drive** to continue with the phone's backup.

## Next: Google Sheets for Ops

The Ops tab syncs with Google Sheets through the same project and clients. It needs the Google Sheets API and one more scope; see [GOOGLE_SHEETS_SETUP.md](GOOGLE_SHEETS_SETUP.md).

## What Google sees

Stillday stores one JSON file per backup in your Drive's hidden app-data folder. It appears under Drive → Settings → **Manage apps** as Stillday's data, and counts towards your storage. Disconnecting in Stillday leaves the file. To delete it, use **Manage apps → Stillday → Delete hidden app data**.
