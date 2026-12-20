# S.P.D: Android app

Team Power Rangers · HackRush 2026 · Cybersecurity track

S.P.D is a real Android app for the person you want to protect (for example, Mom). It watches for the pattern of a digital arrest scam: a long call, a payment app opened during that call, and a bank OTP arriving. When it sees the pattern, it puts a pause screen on top of Paytm, Google Pay, PhonePe and other payment apps, and texts her guardians.

**Guardians don't need the app.** You add each guardian by name and number. They get plain, readable SMS alerts on any phone, and can simply reply **YES** or **NO** by SMS to approve or block a payment (Hindi *haan* / *nahi* work too). Replies are accepted only from a saved guardian's number, and the guardian gets a confirmation SMS back. A guardian can also install the app to get full-screen alerts, automatic calls and one-tap approve/block.

**Also built in:**

- **Remote-access shield.** If AnyDesk, TeamViewer, RustDesk or another screen-control app is opened during any call, S.P.D shows a stop screen and texts the guardians at once.
- **One-tap SOS.** A red button on the home screen texts every guardian and phones the first one.

- **Account and PIN login.** The app opens with a create-account flow (name, number, role, PIN). After that it asks for the PIN each time it is opened, and locks again after 5 minutes away. The account lives only on the phone.
- **Two dashboards.** The protected person and the guardian each get their own home page, menu and profile. The guardian's page keeps a history of alerts.
- **Screen-share watch.** With notification access allowed, S.P.D notices when WhatsApp, Google Meet, Zoom, Telegram, Teams, Skype or Signal starts sharing the screen during a call, shows a stop screen and texts the guardians. It works from the wording of the app's ongoing call notification, so test it on your own phones.

The app's package id (`com.kavachcircle.app`), the repo name and the old `KavachCircle.apk` link are unchanged, so existing installs update in place; the new download name is `SPD.apk`.

Backups: each `backup-vN` branch keeps an earlier version, and none of them trigger a build.

| Branch | What it holds |
|---|---|
| `backup-v1` | Before the 3D website |
| `backup-v2` | Before the login page and new dashboards |
| `backup-v3` | Before the rename to S.P.D |
| `backup-v4` | Before the new S.P.D logo (app, website, live demo and video) |

---

## 1. Get the APK

The APK is built in the cloud by GitHub Actions, so you don't need Android Studio.

**Download link (always the newest build):**

```
https://github.com/Saad07Knight/Kavach-Circle/releases/latest/download/SPD.apk
```

The old `KavachCircle.apk` name at the same address still works and is the same file.

**How the build works** (`.github/workflows/build-apk.yml`, the **Build S.P.D APK** workflow):

1. Every push to `main` starts a run. You can also start one by hand from **Actions › Build S.P.D APK › Run workflow**. Pushes to other branches, including the `backup-v*` branches, don't build.
2. It restores the signing key from repository secrets, runs `gradle assembleRelease` with Java 17 and Gradle 8.9, and checks the APK's signature. A run takes about 5 minutes. If the signing secrets are missing, the run stops before publishing anything.
3. It replaces the GitHub release tagged `app` with the new `SPD.apk` and `KavachCircle.apk`, and marks it as the latest release, so the link above always points at the newest build. The APK is also attached to the run as the `SPD-apk` artifact.
4. Every build is signed with the same private release key (see [Release signing](#release-signing)), so each new APK installs over the last one without uninstalling. Builds from before the switch were signed with an old demo key: phones that have one must uninstall it once.

**Making your own copy:** fork the repo, open the fork's **Actions** tab and enable workflows, add your own signing secrets (see [Release signing](#release-signing)), then push to `main` or click **Run workflow**. Your link becomes `https://github.com/YOUR-USERNAME/Kavach-Circle/releases/latest/download/SPD.apk`.

**Building locally:** clone the repo and open the repo root in Android Studio (File › Open), let Gradle sync, then use Build › Build APK(s). From a terminal with Java 17 and Gradle 8.9 installed, run `gradle assembleDebug` in the repo root; the APK lands in `app/build/outputs/apk/debug/app-debug.apk`. Debug builds use your machine's own Android debug key.

**Repo layout:**

- `app/`: the Android app (Kotlin, min Android 8, package `com.kavachcircle.app`)
- `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`: the Gradle project at the repo root
- `.github/workflows/build-apk.yml`: the cloud build described above
- `index.html`: the project website; `app.html`: the in-browser live demo; `SPD_Demo.mp4`: the 2-minute video; `logo.png`: the logo (`.nojekyll` lets GitHub Pages serve these files as they are)

### Check the download

Every release lists the APK's SHA-256 in its notes and in `SHA256SUMS.txt`. Before installing, run `sha256sum SPD.apk` (Linux or Mac) or `certutil -hashfile SPD.apk SHA256` (Windows) and check it matches. All build steps are pinned to fixed commit hashes, and Dependabot proposes updates to them.

### Release signing

The workflow builds a signed **release** APK. The signing key is never committed; it lives in four repository secrets. Set them up once:

1. On your laptop (needs Java), create a key. Pick your own passwords and keep the file and passwords somewhere safe: if you lose them you can never ship an update to existing installs.

   ```
   keytool -genkeypair -v -keystore spd-release.keystore -alias spd \
     -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Turn the file into one line of text: `base64 -w0 spd-release.keystore` on Linux, `base64 -i spd-release.keystore` on Mac, or `[Convert]::ToBase64String([IO.File]::ReadAllBytes("spd-release.keystore"))` in Windows PowerShell.
3. In the repo, open **Settings › Secrets and variables › Actions › New repository secret** and add:
   - `SIGNING_KEYSTORE_BASE64`: the text from step 2
   - `SIGNING_STORE_PASSWORD`: the keystore password
   - `SIGNING_KEY_ALIAS`: `spd` (or the alias you chose)
   - `SIGNING_KEY_PASSWORD`: the key password (the same as the keystore password unless you set a different one)
4. Re-run **Build S.P.D APK** from the **Actions** tab. If a secret is missing, the run stops with an error and the download link is left as it was.

Never commit the `.keystore` file; `.gitignore` blocks it. To build a signed release on your own machine, set `SIGNING_STORE_FILE` (the keystore path) and the three other `SIGNING_*` variables, then run `gradle assembleRelease`.

---

## 2. Install on both phones

1. Open the download link on each phone and tap **Download**.
2. Open the file. Android asks you to **allow installing apps from this source**. Allow it once.
3. If Play Protect warns that the app is unknown, tap **More details › Install anyway**. This happens because the app isn't on the Play Store yet.

## 3. Set up

On first start, S.P.D shows one screen with an **Allow everything** button. It asks for all the normal permissions in one pop-up, then opens the few Settings screens Android only allows there (usage access, display over other apps, notification access, tamper alarm, battery) one after another. Switch S.P.D on in each and press Back.


**On the phone of the person to protect**

1. Choose **Protect me**, then enter your name and 10-digit mobile number.
2. Tap every **Allow** button. Each one opens the right Android screen:
   - **SMS**: spot bank OTPs and text the guardians
   - **Usage access**: see when Paytm, Google Pay or PhonePe opens
   - **Display over other apps**: show the pause screen on top of payment apps
   - **Phone**: call the family in one tap
   - **Tamper alarm** (device admin): guardians are warned before the app can be uninstalled
   - **Battery**: keep the app running in the background
3. Tap **Add a guardian**, then enter their name and number. They get an invite SMS and must reply **JOIN** with the 6-digit code in it. They start getting alerts 24 hours after being added (1 minute in demo mode). The SMS contains no link: S.P.D never sends links.
   - The reply must be a normal **SMS**, not a chat (RCS) or WhatsApp message: Android does not give chat messages to other apps. If they replied in chat, tap **Type the code they sent** on the Guardians screen. If the app was closed when the SMS came, it finds the reply in the SMS inbox the next time it opens (or tap **They replied? Check now**).
   - On Xiaomi, Oppo, Vivo, Realme and OnePlus phones, allow S.P.D to **auto-start** and set battery to **No restrictions**, or the phone may hold SMS back from it.
4. Tap **Set PINs**: choose a normal PIN and a different **duress PIN**.
5. Tap **Turn on protection**, then **Send a test SMS to my guardians**.

**Optional: on a guardian's phone**

Install the same APK, choose **I'm a guardian**, and enter the protected person's name and number. Their S.P.D SMS will then open full screen, call them automatically after 15 seconds, and offer Approve and Block buttons.

> **Xiaomi, Redmi, POCO, Vivo, Oppo, Realme or OnePlus phone?** Also turn on **Autostart** for S.P.D (Settings › Apps › S.P.D › Autostart). Without it, these phones block SMS replies and OTPs from reaching the app while it is closed.
>
> If Android says **"Restricted setting"** while you are granting a permission, go to Settings › Apps › S.P.D › ⋮ (top right) › **Allow restricted settings**, then try again. Android does this for apps installed from outside the Play Store.

---

## 4. Demo script for the judges (about 3 minutes)

**Demo mode is on by default** in the test (debug) build, and does not exist in a release build. You can see and change it from the **Demo mode** tile on the home screen, or in Settings. With demo mode on:

- the pause screen appears after a **1-minute** call instead of 30 minutes,
- "continue without approval" unlocks after **30 seconds** instead of 2 minutes (but stays locked once all three signals fire),
- a new guardian waits **1 minute** instead of 24 hours, after replying `JOIN` and their code.

0. Before the demo, add the guardian, have them reply `JOIN` and their code, and wait 1 minute.

1. From a third phone, video-call the protected phone on WhatsApp. Play the "CBI officer".
2. After 1 minute, the caller says "open Google Pay". When the protected phone opens Google Pay, **S.P.D's pause screen covers it**.
3. Tap **Ask my family to approve this payment**. The guardian gets an SMS with their own 6-digit code. They reply **NO** and the code, for example `NO 482193` (or tap Block in the guardian app). A reply without the code is refused. The pause screen comes to the front on the protected phone with *"Rahul replied NO. Do not pay."*
4. Send the protected phone an SMS such as `Your OTP is 482913 for UPI transfer`. Now all three signals are met, so the guardian gets a **S.P.D ALERT** SMS, and "Continue without approval" on the pause screen stays locked until a guardian replies YES. With the guardian app, it also opens full screen and calls the protected phone.
5. **Duress PIN:** tap **Turn off protection** and enter the duress PIN. The phone looks switched off, but the guardian gets an **URGENT** SMS.
6. **Screen share:** start a screen share to the caller. S.P.D's screens show as black to the caller.
7. **Tamper alarm:** go to Settings › Security › Device admin apps and untick S.P.D. The guardian gets an SMS straight away.

Turn **Demo mode** off for real use. Then the call threshold is 30 minutes, the pause before "continue without approval" is 2 minutes, and every new guardian becomes active only after 24 hours, with the existing guardians told by SMS.

### Security rules (Wave 1)

- **Guardians opt in.** A new guardian gets alerts only after replying `JOIN <code>`, and can reply `STOP` at any time.
- **24-hour wait for every new guardian,** the first one included, measured on a clock that changing the phone's date and time does not move (`MonoClock` in `Rules.kt`).
- **A different 6-digit code for each guardian** on every request. YES or NO counts only from that guardian's number with that guardian's code.
- **Removing a guardian or resetting the app needs a guardian's YES** by SMS. The PIN alone is enough only when no guardian is active yet.
- **No "continue anyway" after all three signals.** Only a guardian's YES unlocks the payment.
- **Pause screen is protected against fake overlays:** other apps' floating windows are hidden (Android 12+), taps through a covering window are dropped, and "Continue" ignores clicks that no finger made, which blocks malware with accessibility access. On Android 14+ the button is marked accessibility-sensitive, so only real assistive tools like TalkBack can use it.
- **SMS limits and retry:** at most 6 SMS to one number in 10 minutes and 60 a day, no duplicate within a minute, and two retries when the network reports a failure.
- **No links in any SMS,** so a copied S.P.D message is useless as a phishing template.
- **Wrong-PIN lockout** grows with each failure (30 s, 5 min, 30 min), covers every PIN prompt, and survives the app being killed.
- **Demo mode exists only in test builds.**

Unit tests for these rules are in `app/src/test/java/com/kavachcircle/app/SecurityRulesTest.kt`.

### Zero-trust core (Wave 2)

- **Pair in person by QR code.** On the guardian's phone, *Pair in person* makes a signing key in the phone's secure hardware, locked behind the guardian's fingerprint, and shows it as a QR code. The protected person scans it from *Guardians › Pair in person by QR* and enters their PIN. Both phones show the same 6-digit safety code. A key can only attach to a guardian who has already joined, and a replacement key restarts the 24-hour wait.
- **Fingerprint-signed approvals tied to the exact payment.** On the pause screen the person types the amount and who they are paying. The guardian app shows those, asks for the fingerprint and replies with a signed SMS (`SPD-SIG ...`, one SMS) that covers the request, the amount and the payee, so it can't be reused or faked by spoofing the sender.
- **2 of 3 for large payments.** From Rs 10,000, two guardians must approve with their fingerprint (or every guardian, if there are fewer). Smaller payments need one YES, and guardians without the app can still give it by SMS code (hybrid mode). Any NO blocks the payment.
- **YES counts only after a call.** A YES is held until the call log shows the guardian and the person talked for at least 20 seconds after the request. This needs the *Call log* permission; without it a YES never counts.
- **Encrypted storage.** Guardian names and numbers, the person's details, pending requests and all logs are sealed with AES-256-GCM under a key in Android's keystore.
- **Risk score over several hours.** Several calls, calling back, a payment app opened during or within 30 minutes of a long call, OTPs and screen sharing add points that fade by half every 2 hours. At 40 the pause screen opens over a payment app even without a 30-minute call; at 70 guardians get an SMS. The 3-signal rule still runs too.
- **Daily "all OK" SMS** to guardians while protection is on. The guardian app warns if none arrives for 26 hours.
- **Tamper-proof evidence log.** Calls, payment apps, pauses, alerts and every guardian's answer are written to a hash-chained log signed by a hardware key. *Evidence and 1930* checks it, calls 1930 and shares a report for the bank. It never stores what was said, messages or OTPs.

Tests: `ZeroTrustTest.kt`.

**Phase 2: partner features** (details in [docs/security/PHASE-2.md](docs/security/PHASE-2.md)):

- **Bank hold and 1930 report.** When all three signals fire, or the person taps *I paid a scammer*, S.P.D asks the bank to hold the payment, builds the 1930 complaint, logs both and texts the guardians. Bank, NPCI and 1930 sit behind small interfaces: the demo build uses a demo partner; the release build never fakes a hold and tells the person to call their bank and 1930, with the report ready to share.
- **Phone check.** Root, root apps, a modified (re-signed) app and debugging mark the phone unsafe. Then only fingerprint-signed approvals count, and guardians get one SMS.
- **Key lifecycle.** Guardian keys renew at 6 months and expire at 12. A guardian who loses their phone texts **LOST** to revoke its key at once, then pairs the new phone in person.

Tests: `Phase2Test.kt`, plus Phase 2 flows in `AppFlowTest.kt`.

**Supply chain:** every Gradle dependency is checked against a pinned SHA-256 (`gradle/verification-metadata.xml`), and every released APK carries a signed build attestation. Check one with `gh attestation verify SPD.apk --repo Saad07Knight/Kavach-Circle`. After bumping a dependency, run the *Unit tests* workflow by hand on that branch and commit the `verification-metadata` file it produces.

---

## How it works

| Signal | Android source | What is read |
|---|---|---|
| Call running | `AudioManager.getMode()` (`MODE_IN_CALL` / `MODE_IN_COMMUNICATION`) | Only whether a call is on |
| Payment app opened | `UsageStatsManager` foreground events, checked against 14 payment and bank apps | Only the app's package name |
| Bank OTP arrived | `SMS_RECEIVED` | Only whether the SMS looks like an OTP; the text is never stored |

Code map (`app/src/main/java/com/kavachcircle/app/`):

- `Engine.kt`: the rule engine and the payment-app list (add more bank apps here)
- `InterventionActivity.kt`: the pause screen shown over payment apps
- `AlertActivity.kt`: the guardian's full-screen alert, with auto-call
- `Messenger.kt`: the SMS alerts and YES/NO approval replies
- `Crypto.kt`: PIN hashing and one-time approval codes
- `Phase2.kt`: Phase 2 rules (bank hold, 1930 report, phone check, key lifecycle), no Android code, unit tested
- `Partners.kt`: the golden-hour response and the on-phone integrity check
- `ZeroTrust.kt`: Wave 2 rules (pairing, signatures, quorum, risk score, evidence log), no Android code, unit tested
- `Approvals.kt`: payment approvals on the protected phone, call-log check, evidence log
- `Keys.kt`: keystore keys and encrypted storage
- `GuardianSide.kt`: fingerprint signing, pairing QR and the check-in watch on the guardian phone
- `Services.kt`: background service, SMS receiver, boot receiver, tamper alarm
- `MainActivity.kt`: setup, permissions, guardians, PINs

## Known limits

- **The pause screen is a full screen of its own, not a floating overlay.** Many UPI apps hide floating overlays to block overlay attacks, but they can't stop another app's screen from opening on top.
- **The app can't stop a payment inside Google Pay.** It pauses the person, pulls the family in and asks for approval. A hard bank-side hold needs a bank or NPCI partner; the hold interface and a demo partner are built (Phase 2).
- **Alerts cost one SMS each** on the protected person's plan.
- **Alerts are plain SMS so any phone can read them.** Approvals are accepted only from an active guardian's number, only with that guardian's 6-digit code for the request, and only while it is waiting (up to 30 minutes). SMS sender numbers can be spoofed, which the per-guardian code guards against for small payments; large payments need fingerprint-signed approvals from paired guardian phones (Wave 2).
- **It runs on Android 8 and above. iPhone doesn't allow these signals.**
- **Release builds are signed with a private key kept in GitHub Actions secrets**, not in the repo. See [Release signing](#release-signing).
