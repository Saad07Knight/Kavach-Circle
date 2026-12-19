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

Backups: `backup-v3` is the version before the rename to S.P.D; `backup-v1` is the version before the 3D website; `backup-v2` is the version before the login page and new dashboards.

---

## 1. Get a download link for the APK (about 10 minutes, free)

This workspace couldn't build the APK itself, so GitHub builds it for you in the cloud.

1. Sign in at **github.com** (create a free account if needed).
2. Click **+ › New repository**. Name it `kavach-circle`, make it **Public**, and click **Create repository**.
3. On the new repo page, click **uploading an existing file**. Unzip this project on your laptop and drag **everything inside the `kavach-android` folder** into the page. Then click **Commit changes**.
   - **Check that the `.github` folder was uploaded.** Mac and Windows hide folders that start with a dot, so they often get skipped. If yours is missing: click **Add file › Create new file**, type `.github/workflows/build-apk.yml` as the name, paste in the contents of that file from the zip, and commit.
4. Open the **Actions** tab. A run called **Build S.P.D APK** starts by itself. Wait about 5 minutes for the green tick.
5. Your permanent download link is:

   ```
   https://github.com/YOUR-USERNAME/kavach-circle/releases/latest/download/SPD.apk
   ```

   Open it on both phones. Every new commit rebuilds the app at the same link.

**Using Android Studio instead:** choose File › Open, pick the `kavach-android` folder, let it sync, then use Build › Build APK(s).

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
3. Tap **Add a guardian**, then enter their name and number. They get an invite SMS and must reply **JOIN** with the 6-digit code in it. They start getting alerts 24 hours after being added (1 minute in demo mode). The SMS contains no link: S.P.D never sends links.
4. Tap **Set PINs**: choose a normal PIN and a different **duress PIN**.
5. Tap **Turn on protection**, then **Send a test SMS to my guardians**.

**Optional: on a guardian's phone**

Install the same APK, choose **I'm a guardian**, and enter the protected person's name and number. Their S.P.D SMS will then open full screen, call them automatically after 15 seconds, and offer Approve and Block buttons.

> **Xiaomi, Redmi, POCO, Vivo, Oppo, Realme or OnePlus phone?** Also turn on **Autostart** for S.P.D (Settings › Apps › S.P.D › Autostart). Without it, these phones block SMS replies and OTPs from reaching the app while it is closed.
>
> If Android says **"Restricted setting"** while you are granting a permission, go to Settings › Apps › S.P.D › ⋮ (top right) › **Allow restricted settings**, then try again. Android does this for apps installed from outside the Play Store.

---

## 4. Demo script for the judges (about 3 minutes)

**Demo mode** is on by default in the test (debug) build, and does not exist in a release build. In demo mode the pause screen appears after a **1-minute** call instead of 30, and a new guardian waits 1 minute instead of 24 hours.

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
- **Alerts are plain SMS so any phone can read them.** Approvals are accepted only from an active guardian's number, only with that guardian's 6-digit code for the request, and only while it is waiting (up to 30 minutes). SMS sender numbers can be spoofed, which the per-guardian code guards against; signed approvals from the guardian's phone are planned for Wave 2.
- **It runs on Android 8 and above. iPhone doesn't allow these signals.**
- **The signing key in `app/kavach-demo.keystore` is for the hackathon only.** Make a private key before any public release.
