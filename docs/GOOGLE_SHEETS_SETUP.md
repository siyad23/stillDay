# Set up Google Sheets sync (Ops)

The **Ops** tab keeps your tracking spreadsheets, such as scholarships, jobs and competitions, in Stillday. It syncs in both directions:

- An edit in the spreadsheet shows up in Stillday at the next check, about every 30 seconds while the app is open.
- An edit in Stillday is written to the spreadsheet about 2 seconds after you stop typing.
- The rows are also part of Stillday's own data, so they're in your Drive backup and sync between phone and PC like everything else.

Like Drive backup, this talks to Google directly from your device. There is no Stillday server. It reuses the Google Cloud project from [GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md), so set that up first. After that, allow about 10 minutes.

---

## Step 1: Enable the Google Sheets API

1. Open <https://console.cloud.google.com/> and select the **Stillday** project in the project picker. Use the **same** project as your Drive backup clients.
2. Go to **APIs & Services → Library**, search for **Google Sheets API**, open it and click **Enable**.

If you skip this step, Stillday reports: *"The Google Sheets API is off in your Google Cloud project."*

## Step 2: Add the Sheets scope to the consent screen

1. Go to **Google Auth Platform → Data Access** and click **Add or remove scopes**.
2. Find **Google Sheets API, `.../auth/spreadsheets`** ("See, edit, create, and delete all your Google Sheets spreadsheets"). If it isn't listed, paste `https://www.googleapis.com/auth/spreadsheets` into **Manually add scopes**.
3. Tick it, click **Update**, then **Save**.

### What this scope means

Google can't limit this permission to particular spreadsheets: it covers every spreadsheet your account can edit. Stillday only opens the spreadsheets you link in the app, and only from your own devices. Still, Google treats the scope as **sensitive**, which changes three things for a personal app:

- **Warning on sign-in.** Google shows *"Google hasn't verified this app"*. Because you made the app yourself, click **Advanced → Go to Stillday (unsafe)** and continue. Verification is only needed for apps used by other people. A personal app with up to 100 users can stay unverified.
- **Who can sign in.** While the app is in **Testing**, only the accounts under **Audience → Test users** can sign in. Make sure your own account is listed.
- **Reconnecting.** In Testing, Google ends the Sheets permission after 7 days. Stillday then shows *"Connect Google Sheets again"* in Ops. If you published the app (In production) for Drive, adding this scope may ask you to verify it. You can return to Testing and reconnect weekly, or keep it published and accept the "unverified" warning, which Google allows for personal use under the 100-user limit.

Drive backup is not affected. It still uses only `drive.appdata`, and Stillday asks for the Sheets permission separately, the first time you connect Ops.

## Step 3: Clients: nothing to add

The **Android** client (Step 5 of the Drive guide) and the **Desktop** client (Step 7) already cover the Sheets API, because scopes belong to the project, not to a client. A new Windows build needs no new client ID or secret.

## Step 4: Prepare each spreadsheet

Do this once per spreadsheet, in Google Sheets in a browser.

1. **Edit access.** The account you'll connect needs to be able to **edit** the spreadsheet. If it isn't yours, ask the owner to share it with that account as **Editor**. "Anyone with the link can view" is not enough to sync, because Stillday writes back.
2. **Freeze the header row on each table tab.** Select the tab, then **View → Freeze → 1 row**. Stillday syncs a tab only if:
   - row 1 is frozen and holds the column headers;
   - the tab isn't hidden.

   Dashboard or summary tabs without a frozen row are skipped, and left untouched.
3. **Keep the dropdowns.** Columns with a dropdown (data validation, "Dropdown" chips) become choice lists in Stillday. Stillday reads the choices from row 2's validation, so apply a dropdown to the whole column, not just a few cells.
4. **Formula columns are read-only.** Stillday shows them but never writes over them. Edit their inputs instead.
5. **Dates can be exact or approximate.** Exact dates in any common style work (`2027-01-08`, `08-Jan-2027`, `Jan 8, 2027`, or a date cell). So do approximate ones: `September 2027`, `Sep–Nov 2027`, `Fall 2027`, `Early 2027`, `Mid-January 2027`, `Q3 2027`, `2027`.
   - Approximate dates sort by when they could start. `Fall 2027` sits with September 2027.
   - Only exact deadlines get reminders and calendar entries.
   - Text such as `Not stated` or `Rolling` is shown as written, under "No date yet".

## Step 5: Connect and link in Stillday

1. Open **Settings → Ops · Google Sheets** (on the phone or the PC) and choose **Connect Google Sheets**.
2. Pick your Google account and allow access. On Windows the browser opens. Accept the "unverified app" warning from Step 2 if Google shows it.
3. Under **Link a spreadsheet**, paste the spreadsheet's link (the `https://docs.google.com/spreadsheets/d/…` address from your browser) and choose **Link spreadsheet**.
4. Repeat for each spreadsheet. The Ops tab fills in after the first sync.

Linking is shared through your Stillday data, so the PC and phone show the same spreadsheets. Each device has its own Google sign-in, though: connect Google Sheets once on every device that should talk to Google. A device that isn't connected still shows the Ops rows and your edits there. Those edits reach the sheet when a connected device syncs them.

### The "Stillday ID" column

On the first sync, Stillday adds a column named **Stillday ID** at the right of each synced tab, and fills in one short ID per row. It's how Stillday recognises a row after you sort, insert or move rows.

- **Don't delete or edit that column.** You can hide it (right-click the column → **Hide column**) or narrow it.
- **Sort the whole sheet,** not a selected range: use **Data → Sort sheet**, or a filter view. Sorting only some columns separates rows from their IDs. Stillday notices this and pauses (see below) instead of mixing rows up.
- **New rows** added in the sheet get an ID at the next sync.
- **Rows copied** with their ID get a new ID, so they don't clash.

---

## How changes meet

Stillday compares three copies of each spreadsheet: the sheet now, the app now and the state at the last sync. It moves each cell that changed on one side to the other side.

| Situation | What happens |
|---|---|
| A cell changed in the sheet | Stillday takes it. |
| A cell changed in Stillday | Stillday writes it to the sheet. |
| The same cell changed on both sides before a sync | **The sheet wins.** Ops lists the conflict, with Stillday's value, so you can re-enter it if needed. |
| A row deleted on one side and edited on the other | The edit wins and the row stays. |
| A row added on either side | It is added on the other side. Rows added in Stillday go to the bottom of the sheet. |
| A new column, or renamed headers, in the sheet | Stillday picks up the new structure at the next sync. |

### When sync pauses

Stillday stops and asks instead of guessing when a change looks like a mistake:

- **Many rows disappeared from the sheet.** More than 5 rows, and more than a third of a tab, are gone, for example after a bad sort, a filter-copy or a wrong paste.
- **Stillday would delete many rows** from the sheet.
- **Rows seem to have moved without their Stillday ID.** This happens when only part of the sheet was sorted.

Ops then shows the message with two choices:
- **Use the sheet as it is.** The sheet is right: Stillday deletes the missing rows too. After a partial sort, each Stillday ID keeps whatever row it now sits next to.
- **Put the rows back.** Stillday is right: it adds the missing rows back at the bottom of the sheet.

Nothing is changed on either side until you choose. If the cause was an accidental sort or paste, the simplest fix is to undo it in Google Sheets (**Edit → Undo**, or **File → Version history**). Stillday resumes by itself at the next check once the sheet looks normal again.

## Troubleshooting

| What Stillday or Google shows | Cause | Fix |
|---|---|---|
| "The Google Sheets API is off in your Google Cloud project" | Step 1 was skipped, or was done in another project | Enable **Google Sheets API** in the **same** project as the OAuth clients. Wait a few minutes. |
| "Stillday needs permission to edit your spreadsheets" | The Sheets box was unticked on Google's consent page, or Step 2 is missing | Check Step 2, then **Connect Google Sheets** again and leave the permission ticked. |
| "This Google account can't edit that spreadsheet" | The connected account has view access or none | Share the spreadsheet with that account as **Editor** (Step 4), or connect the account that owns it. |
| "That spreadsheet wasn't found" | Wrong link, or the spreadsheet was deleted or moved to trash | Copy the link again from the browser's address bar. |
| "Freeze row 1…" when linking | No tab has a frozen header row | Step 4.2. |
| "Access blocked: Stillday has not completed the Google verification process" | Your account isn't a test user | **Google Auth Platform → Audience → Test users → Add users.** |
| "Google hasn't verified this app" | Expected, because the Sheets scope is sensitive | **Advanced → Go to Stillday (unsafe)**. It's your own app. |
| "Connect Google Sheets again" about once a week | The app is in Testing | Reconnect, or see "Reconnecting" in Step 2. |
| Developer error 10 on Android | The installed APK's package or SHA-1 isn't registered | Same fix as for Drive: Steps 4–5 of [GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md). |
| A tab doesn't appear in Ops | Its row 1 isn't frozen, or the tab is hidden | Freeze row 1 and unhide it. It appears at the next sync. |
| "Google Sheets is busy" | Google's per-minute limit, or a temporary outage | Stillday retries by itself. |
| "The spreadsheet is too large for Ops" | Over about 16 MB of cell text | Move old rows to another spreadsheet. |

## Unlinking

**Settings → Ops · Google Sheets → Unlink** removes the spreadsheet's rows from Stillday and stops syncing it. The spreadsheet itself, including the Stillday ID column, is left as it is. You can delete that column if you don't plan to link the spreadsheet again.

**Disconnect Google Sheets** (in the Google Sheets card) signs this device out of Sheets. The Ops rows stay in Stillday, and Drive backup stays connected. To revoke the permission completely, open <https://myaccount.google.com/permissions>, choose Stillday and remove access.
