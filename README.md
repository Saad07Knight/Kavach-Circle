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
2. It runs `gradle assembleDebug` with Java 17 and Gradle 8.9. A run takes about 5 minutes.
3. It replaces the GitHub release tagged `app` with the new `SPD.apk` and `KavachCircle.apk`, and marks it as the latest release, so the link above always points at the newest build. The APK is also attached to the run as the `SPD-apk` artifact.
4. Every build is signed with the demo key in `app/kavach-demo.keystore`, so each new APK installs over the last one without uninstalling.

**Making your own copy:** fork the repo, open the fork's **Actions** tab and enable workflows, then push to `main` or click **Run workflow**. Your link becomes `https://github.com/YOUR-USERNAME/Kavach-Circle/releases/latest/download/SPD.apk`.

**Building locally:** clone the repo and open the repo root in Android Studio (File › Open), let Gradle sync, then use Build › Build APK(s). From a terminal with Java 17 and Gradle 8.9 installed, run `gradle assembleDebug` in the repo root; the APK lands in `app/build/outputs/apk/debug/app-debug.apk`.

**Repo layout:**

- `app/`: the Android app (Kotlin, min Android 8, package `com.kavachcircle.app`)
- `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`: the Gradle project at the repo root
- `.github/workflows/build-apk.yml`: the cloud build described above
- `index.html`: the project website; `app.html`: the in-browser live demo; `SPD_Demo.mp4`: the 2-minute video; `logo.png`: the logo (`.nojekyll` lets GitHub Pages serve these files as they are)

---

## 2. Install on both phones

1. Open the download link on each phone and tap **Download**.
2. Open the file. Android asks you to **allow installing apps from this source**. Allow it once.
3. If Play Protect warns that the app is unknown, tap **More details › Install anyway**. This happens because the app isn't on the Play Store yet.

## 3. Set up

**On the phone of the person to protect**

1. Choose **Protect me**, then enter your name and 10-digit mobile number.
2. Tap every **Allow** button. Each one opens the right Android screen:
   - **SMS**: spot bank OTPs and text the guardians
   - **Usage access**: see when Paytm, Google Pay or PhonePe opens
   - **Display over other apps**: show the pause screen on top of payment apps
   - **Phone**: call the family in one tap
   - **Tamper alarm** (device admin): guardians are warned before the app can be uninstalled
   - **Battery**: keep the app running in the background
3. Tap **Add a guardian**, then enter their name and number. They get a welcome SMS.
4. Tap **Set PINs**: choose a normal PIN and a different **duress PIN**.
5. Tap **Turn on protection**, then **Send a test SMS to my guardians**.

**Optional: on a guardian's phone**

Install the same APK, choose **I'm a guardian**, and enter the protected person's name and number. Their S.P.D SMS will then open full screen, call them automatically after 15 seconds, and offer Approve and Block buttons.

> **Xiaomi, Redmi, POCO, Vivo, Oppo, Realme or OnePlus phone?** Also turn on **Autostart** for S.P.D (Settings › Apps › S.P.D › Autostart). Without it, these phones block SMS replies and OTPs from reaching the app while it is closed.
>
> If Android says **"Restricted setting"** while you are granting a permission, go to Settings › Apps › S.P.D › ⋮ (top right) › **Allow restricted settings**, then try again. Android does this for apps installed from outside the Play Store.

---

## 4. Demo script for the judges (about 3 minutes)

**Demo mode is on by default** on a fresh install, so the app is ready for this demo straight away. You can see and change it from the **Demo mode** tile on the home screen, or in Settings. With demo mode on:

- the pause screen appears after a **1-minute** call instead of 30 minutes,
- "continue without approval" unlocks after **30 seconds** instead of 2 minutes,
- every guardian you add is active at once, with no 24-hour wait.

1. From a third phone, video-call the protected phone on WhatsApp. Play the "CBI officer".
2. After 1 minute, the caller says "open Google Pay". When the protected phone opens Google Pay, **S.P.D's pause screen covers it**.
3. Tap **Ask my family to approve this payment**. The guardian gets an SMS with a code. They reply **NO** (or tap Block in the guardian app). The pause screen comes to the front on the protected phone with *"Rahul replied NO. Do not pay."*
4. Send the protected phone an SMS such as `Your OTP is 482913 for UPI transfer`. Now all three signals are met, so the guardian gets a **S.P.D ALERT** SMS. With the guardian app, it also opens full screen and calls the protected phone.
5. **Duress PIN:** tap **Turn off protection** and enter the duress PIN. The phone looks switched off, but the guardian gets an **URGENT** SMS.
6. **Screen share:** start a screen share to the caller. S.P.D's screens show as black to the caller.
7. **Tamper alarm:** go to Settings › Security › Device admin apps and untick S.P.D. The guardian gets an SMS straight away.

Turn **Demo mode** off for real use. Then the call threshold is 30 minutes, the pause before "continue without approval" is 2 minutes, and any guardian added after the first becomes active only after 24 hours, with the existing guardians told by SMS.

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
- `Services.kt`: background service, SMS receiver, boot receiver, tamper alarm
- `MainActivity.kt`: setup, permissions, guardians, PINs

## Known limits

- **The pause screen is a full screen of its own, not a floating overlay.** Many UPI apps hide floating overlays to block overlay attacks, but they can't stop another app's screen from opening on top.
- **The app can't stop a payment inside Google Pay.** It pauses the person, pulls the family in and asks for approval. A hard bank-side hold needs a bank API (Phase 2 of the roadmap).
- **Alerts cost one SMS each** on the protected person's plan.
- **Alerts are plain SMS so any phone can read them.** Approvals are accepted only from a saved guardian's number, only while a request is waiting (up to 30 minutes), and a reply carrying an old request's code is rejected.
- **It runs on Android 8 and above. iPhone doesn't allow these signals.**
- **The signing key in `app/kavach-demo.keystore` is for the hackathon only.** Make a private key before any public release.
