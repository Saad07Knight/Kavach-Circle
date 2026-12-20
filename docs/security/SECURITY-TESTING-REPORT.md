# S.P.D security-testing report

| | |
|---|---|
| App | S.P.D (Scam Protection & Detection), package `com.kavachcircle.app`, version `1.0-hackrush` |
| Code reviewed | `main` at commit `323aa32` |
| APK tested | `SPD.apk` from the `app` release, SHA-256 `6977dc50ea0d1f168c7c79c17aac72ad2cfa687a65d1a4421d3e3af177cc18a4` |
| Date | 19 December 2026 |
| Standard | OWASP MASVS v2.1 (control groups STORAGE, CRYPTO, AUTH, NETWORK, PLATFORM, CODE, RESILIENCE, PRIVACY) |
| Threat model | [THREAT-MODEL.md](THREAT-MODEL.md) |

## 1. Summary

We reviewed all nine Kotlin source files, the manifest, the Gradle build and the GitHub Actions workflow by hand, ran three static tools, and inspected the APK that users actually download. We found **20 issues: 3 critical, 7 high, 7 medium and 3 low.**

The three critical issues are all about trust in the APK and in guardian replies:

1. **The shared APK is debuggable, and its signing key and password are in the public repo (F-02).** Anyone can build a look-alike S.P.D that Android installs *as an update* over the real one, and anyone with the unlocked phone and a laptop can read and change the app's data with `adb run-as`.
2. **A guardian's YES is accepted without the one-time code (F-16).** The code is optional in `Messenger.onVictimSms`, and SMS sender numbers can be spoofed, so a forged "YES" from a guardian's number releases the pause.
3. **Demo mode is on by default and has no PIN (F-01).** In demo mode, new guardians become active at once, and the pause screen's wait drops from 120 s to 30 s.

The app already does several things well: no internet permission and no server (so no network attack surface), `allowBackup="false"`, `FLAG_SECURE` on every screen, salted PIN hashes, a duress PIN, a tamper SMS when device admin is switched off, and only non-exported internal activities.

**Status labels** used below: **Built** = on `main` today. **Wave 1** = quick code fix in the next update (being done in a separate branch). **Phase 2** = not built yet: Wave 2 zero-trust core, or Wave 3 with bank, NPCI and 1930 partners.

## 2. Method and tools

| Activity | Tool | Result |
|---|---|---|
| Manual code review | All of `app/src/main`, `app/build.gradle.kts`, `.github/workflows/build-apk.yml` | Findings F-01 to F-20 |
| Static analysis, community rules | Semgrep 1.190.0 with the `semgrep/semgrep-rules` packs for Kotlin, Java/Android, generic secrets, GitHub Actions and CI (258 rules) | 6 findings: 5 unpinned actions (F-11), 1 exported activity (`MainActivity`, the launcher: expected, not an issue) |
| Static analysis, S.P.D rules | Semgrep with [`security/semgrep/spd-rules.yml`](../../security/semgrep/spd-rules.yml) (8 rules we wrote, one per finding) | 21 findings across F-01, F-02, F-03, F-04, F-05, F-08, F-09, F-15 |
| Secret scan | Gitleaks 8.21.2 over all 15 commits | 0 findings. Gitleaks does not flag the committed keystore or its password, so F-02 came from manual review and the S.P.D rules |
| APK inspection | androguard 4 on the released `SPD.apk`, plus `keytool` on `app/kavach-demo.keystore` | `debuggable=true`; signed (v2 only) by `CN=Kavach Circle Demo`, cert SHA-256 `26:21:F0:83:…:98:C7`, the same cert as the committed keystore |
| PIN brute-force check | Python, 10,000 salted SHA-256 guesses | Recovered a 4-digit PIN in 4.7 ms |

Raw outputs are in [`security/results/`](../../security/results/). Re-run everything with `security/run-scans.sh path/to/SPD.apk`.

**Not done yet:** Android Lint (this environment had no Android SDK), dynamic testing on a real phone (Frida, overlay and accessibility attacks), MobSF, and dependency CVE scanning. Unit tests for the scam rule, guardian replies and the duress PIN are being added on a separate branch and are not on `main` yet. Section 6 lists the manual tests to run on a phone.

## 3. Findings

Severity is our rating for this app's users: **Critical** means a remote or easy attack defeats the core protection; **High** means a realistic attacker defeats a defence; **Medium** weakens it; **Low** is hardening.

| ID | Finding | Severity | Evidence | Attacker (threat model) | MASVS | Fix | Status |
|---|---|---|---|---|---|---|---|
| F-01 | Demo mode on by default, toggled without a PIN | Critical | `Prefs.kt:41` default `true`; `MainActivity.kt:668` switch | Coached victim, abusive relative | CODE-4, AUTH-3 | Demo only when `BuildConfig.DEBUG` | Wave 1 |
| F-02 | Debuggable APK signed with a key whose password is public | Critical | APK `debuggable=true`; `app/build.gradle.kts:21-25,36`; `app/kavach-demo.keystore` committed | Look-alike publisher, abusive relative | RESILIENCE-2, RESILIENCE-4, STORAGE-2, CODE-1 | New private release key in a GitHub secret; build `assembleRelease`; never commit keystores | Wave 1 |
| F-03 | "Guardian added" SMS contains an APK download link | High | `Messenger.kt:15,53` | Look-alike publisher (phishing template) | PLATFORM-3, PRIVACY-3 | Remove links from SMS; tell guardians to search the website or store | Wave 1 |
| F-04 | All security timers follow the phone's clock | High | `Prefs.kt:68,76,120,127`; `InterventionActivity.kt:71,148`; `Engine.kt:64,85,100` | Abusive relative, coached victim | RESILIENCE-2, AUTH-3 | `SystemClock.elapsedRealtime()` for durations; wait timers that survive reboot via guardian-confirmed time | Wave 1 |
| F-05 | Pause screen has no tap-through or overlay protection | High | `InterventionActivity.kt:67` (only `FLAG_SECURE`) | Malware | PLATFORM-3 | `filterTouchesWhenObscured`, `setHideOverlayWindows(true)` (API 31+), `accessibilityDataSensitive` (API 34+) | Wave 1 (overlay), Phase 2 (accessibility) |
| F-06 | Fixed public rules are easy to stay under | High | `Prefs.kt:43` 30 min; `Engine.kt:108` call resets after a 20 s gap; nothing checks payments right after a call | Scammer | (design) | No "continue" once all signals fire; later a risk score across calls over several hours | Wave 1, Phase 2 |
| F-07 | No evidence trail for the bank or 1930 | Medium | Victim phone keeps no log; guardian keeps last 20 alerts (`Prefs.kt:143`) | Scammer (after the fact) | PRIVACY-4 | Append-only, hash-chained event log with export | Phase 2 |
| F-08 | SMS has no rate limit, retry or delivery check | Medium | `Messenger.kt:26-27` (null sent/delivered intents); `toGuardians` called from the 3 s loop | Fault, abuse | PLATFORM-1 | Sent/delivered `PendingIntent`s, retry with backoff, per-hour cap | Wave 1 |
| F-09 | Guardian numbers, PIN hashes and approval codes stored in plain SharedPreferences | Medium | `Prefs.kt:24` | Abusive relative, thief | STORAGE-1 | Keystore-backed encrypted storage | Phase 2 |
| F-10 | Guardians are added without their consent | Medium | `MainActivity.kt` `addGuardianDialog` sends "ADDED" and activates | Hacked guardian, privacy | PRIVACY-3, PRIVACY-4 | Guardian replies JOIN before they become active | Wave 1 |
| F-11 | Build pipeline not pinned; releases have no checksum or signature | Medium | `build-apk.yml:15,17,22,34` (tags, not SHAs); no Gradle wrapper or dependency verification; release deleted and recreated each build | Look-alike publisher, supply chain | CODE-3 | Pin actions to commit SHAs; add `gradle/wrapper` and `verification-metadata.xml`; publish SHA-256 and a build attestation | Wave 1 (pins), Phase 2 (attestation) |
| F-12 | No automated security tests in CI | Medium | No `src/test` on `main`; Lint has `abortOnError = false` | All | CODE (process) | Merge the unit-test branch; run `security/run-scans.sh` in CI | Wave 1 |
| F-13 | No key lifecycle | Low today, High after Phase 2 | No keys exist yet: trust is a phone number | Hacked guardian | CRYPTO-2 | Rotation, revocation and recovery when a guardian loses their phone | Phase 2 |
| F-14 | Response stops at the SMS alert | Medium | No integration beyond SMS | Scammer | (design) | Report to 1930 / cybercrime.gov.in and the bank within the first hour | Phase 2 |
| F-15 | 4-digit PIN with one round of SHA-256; PIN dialogs not rate-limited | High | `Crypto.kt:20`; `MainActivity.kt:972` `askPin` has no lockout; lock-screen lockout resets if the app is killed | Abusive relative | AUTH-2, CRYPTO-1 | 6-digit PIN behind a Keystore key, persistent lockout on every prompt | Wave 1 (lockout), Phase 2 (Keystore) |
| F-16 | Guardian YES accepted without the code; code is 4 digits | Critical | `Messenger.kt:84` only rejects a *wrong* code, not a missing one; `Crypto.kt:17` | Hacked or spoofed guardian | AUTH-1, AUTH-3 | Required 6-digit code, different per guardian; later signed approvals | Wave 1, Phase 2 |
| F-17 | "Forgot PIN?" resets the app without any PIN | High | `MainActivity.kt:477` | Coached victim, abusive relative | AUTH-3 | Guardian approval before reset | Wave 1 |
| F-18 | First guardian trusted on first use; any guardian removed with only the victim's PIN | High | `Prefs.kt:65-73` | Abusive relative, coached victim | AUTH-3 | 24 h wait for every guardian; guardian approval to remove | Wave 1 |
| F-19 | Guardian app trusts any SMS that appears to come from the victim's number | Low | `Messenger.kt:95` | SMS spoofer (alert fatigue, fake approval prompts) | CODE-4 | Pairing key and message authentication | Phase 2 |
| F-20 | Workflow has `contents: write` and overwrites the release each build | Low | `build-apk.yml:8-9,43-44` | Supply chain | CODE-3 | Least-privilege token per job; versioned releases | Wave 1 |

### Fix status after Wave 1 (PR 6, merged) and Wave 2 (PR 7)

| ID | Now |
|---|---|
| F-01, F-03, F-04, F-08, F-10, F-16, F-17, F-18 | Fixed in Wave 1 |
| F-02 | Fixed in code (release build, private key from secrets); the APK workflow needs the signing secrets set before it can publish |
| F-05 | Fixed: overlay and tap-through protection (Wave 1); `accessibilityDataSensitive` on Android 14+ |
| F-06 | Fixed: no "continue" after all three signals (Wave 1); risk score over 6 hours catches short calls, call-backs and paying after a call (Wave 2) |
| F-07 | Fixed in Wave 2: hash-chained evidence log signed by a hardware key, shareable report, "Call 1930" button |
| F-09 | Fixed in Wave 2: sensitive values sealed with AES-256-GCM under an Android keystore key |
| F-11 | Partly fixed in Wave 2: every workflow step pinned to a commit hash, Dependabot keeps the pins current, each release publishes `SHA256SUMS.txt` and the hash in its notes. Gradle dependency verification and a build attestation stay Phase 2 |
| F-12 | Fixed: unit tests run in CI on every pull request (138 tests), and the S.P.D Semgrep rules run in CI (`security-scan.yml`, report only) |
| F-13 | Partly fixed in Wave 2: guardian keys can be replaced (restarts the 24 h wait) or revoked with the PIN when a phone is lost. Full lifecycle with partners stays Phase 2 |
| F-14 | Partly fixed in Wave 2: "Call 1930" and the evidence report; automatic reporting needs partners (Phase 2) |
| F-15 | Lockout fixed in Wave 1; keystore-backed PIN stays Phase 2 |
| F-19 | Partly fixed in Wave 2: payment approvals are signed; other guardian-side alerts are still plain SMS |
| F-20 | Open: the APK workflow still overwrites one release (kept so the download link stays the same) |

### Notes on the critical findings

**F-02, debuggable and publicly signed APK.** The judge's note said the APK is signed with Android's public test key. It is actually signed with the project's own demo key, but that key and its password (`kavachdemo`) are committed to this public repo, which has the same effect: anyone can sign a modified APK with the same certificate. Because the certificate matches, Android accepts it as an **update** that keeps the real app's data and permissions. Separately, `debuggable=true` lets anyone with the unlocked phone and USB debugging run `adb shell run-as com.kavachcircle.app` to read `shared_prefs/kavach.xml` (guardian list, PIN hashes, approval state) and to write it, for example to set `apState` to "YES" or add a guardian with `activeAt=0`.

**F-16, approval without the code.** `onVictimSms` accepts `YES` with no code at all from any number that matches a saved guardian's last 10 digits. Spoofing a sender number is possible through some international SMS gateways, and a SIM-swapped or stolen guardian phone can reply directly. The code is also only 4 digits.

**F-01, demo mode.** `Prefs.demo()` returns `true` until someone switches it off, and the switch in Settings has no PIN. A coached victim can be talked into turning demo mode on, which removes the 24-hour guardian wait (`newGuardianDelayMs` returns 0) and shortens the pause.

## 4. Judge's 14 points, checked against the code

| # | Point | Verdict | Where |
|---|---|---|---|
| 1 | No written threat model | Confirmed. Now added: [THREAT-MODEL.md](THREAT-MODEL.md) | — |
| 2 | Shared APK is a debug build | Confirmed (`debuggable=true`). Signed with the committed demo key rather than Android's test key; same effect | F-02 |
| 3 | SMS with APK link teaches unsafe installs | Confirmed | F-03 |
| 4 | Clock forward skips the 24 h wait | Confirmed; also affects approval expiry and the pause timer | F-04 |
| 5 | Pause screen open to overlays and accessibility clicks | Confirmed | F-05 |
| 6 | Public rules let scammers adapt | Confirmed, including the 20 s call-gap reset | F-06 |
| 7 | No evidence trail | Confirmed | F-07 |
| 8 | No SMS sending limit | Confirmed | F-08 |
| 9 | Family numbers stored unencrypted | Confirmed. `allowBackup=false` blocks `adb backup`, but the debuggable build exposes the data anyway | F-09 |
| 10 | Guardians added without consent (DPDP Act 2023) | Confirmed. The Act excludes data an individual processes for personal or domestic purposes, which may cover an on-device family app, but opt-in is still the right default and will be needed once a server or partner is involved | F-10 |
| 11 | No supply-chain checks | Confirmed by Semgrep (5 unpinned actions) and review | F-11, F-20 |
| 12 | No proof of security testing | Was true; this report, the Semgrep rules and the scan script now exist. Unit tests are on a branch, not on `main` | F-12 |
| 13 | No key management | Confirmed; there are no keys yet. Becomes important with Phase 2 signed approvals | F-13 |
| 14 | Response stops at the alert | Confirmed | F-14 |

We also found six issues not on the judge's list: F-15, F-16, F-17, F-18, F-19 and F-20.

## 5. OWASP MASVS v2.1 mapping

| Control | What it asks | S.P.D today | Gap and plan |
|---|---|---|---|
| MASVS-STORAGE-1 | Store sensitive data securely | **Partial.** App-private SharedPreferences, `MODE_PRIVATE` | Not encrypted (F-09). Phase 2 |
| MASVS-STORAGE-2 | Prevent leakage of sensitive data | **Partial.** `allowBackup=false`, `FLAG_SECURE`, OTP text never stored | Debuggable build leaks all data (F-02). Wave 1 |
| MASVS-CRYPTO-1 | Use strong, current cryptography | **Partial.** `SecureRandom`, salted SHA-256 | Fast hash on a 4-digit PIN (F-15); 4-digit approval code (F-16). Wave 1, Phase 2 |
| MASVS-CRYPTO-2 | Manage keys properly | **Fail.** Signing key public; no runtime keys | F-02 Wave 1; F-13 Phase 2 |
| MASVS-AUTH-1 | Secure authentication and authorization | **Fail.** Guardian identity is the SMS sender number; code optional | F-16. Wave 1 (code), Phase 2 (signed approvals, QR pairing) |
| MASVS-AUTH-2 | Secure local authentication | **Partial.** PIN, duress PIN, 5-min relock | No lockout on PIN dialogs; weak PIN storage (F-15) |
| MASVS-AUTH-3 | Extra authentication for sensitive operations | **Partial.** PIN to turn off or remove guardians; tamper SMS | Demo toggle, "Forgot PIN" reset and guardian removal need no guardian approval (F-01, F-17, F-18). Wave 1 |
| MASVS-NETWORK-1 | Secure all network traffic | **N/A (pass).** No `INTERNET` permission. SMS is the only channel | SMS itself is unauthenticated: covered under AUTH-1 |
| MASVS-NETWORK-2 | Identity pinning | **N/A** | Applies in Phase 2 if a server is added |
| MASVS-PLATFORM-1 | Use IPC securely | **Pass, with a note.** Internal activities not exported; SMS receiver needs `BROADCAST_SMS`; notification listener needs its bind permission | SMS sending has no limits or delivery checks (F-08) |
| MASVS-PLATFORM-2 | Use WebViews securely | **N/A.** No WebView | — |
| MASVS-PLATFORM-3 | Use the UI securely | **Partial.** `FLAG_SECURE` everywhere; pause is a full activity | No tapjacking protection (F-05); APK link in SMS (F-03) |
| MASVS-CODE-1 | Require an up-to-date platform | **Partial.** `targetSdk 34`, `minSdk 26` | Release is a debug build (F-02) |
| MASVS-CODE-2 | Mechanism to enforce updates | **Fail.** Sideloaded APK, no update check | Phase 2 (Play Store) |
| MASVS-CODE-3 | Only components without known vulnerabilities | **Partial.** Two pinned AndroidX libraries | No dependency scan or verification; actions unpinned (F-11) |
| MASVS-CODE-4 | Validate untrusted input | **Partial.** Reply regex, guardian number check | Missing code accepted (F-16); guardian side trusts sender (F-19); demo default (F-01) |
| MASVS-RESILIENCE-1 | Check platform integrity | **Fail.** No root or integrity check | Phase 2 (Play Integrity) |
| MASVS-RESILIENCE-2 | Anti-tampering | **Fail.** Public signing key; clock-based timers | F-02, F-04. Wave 1 |
| MASVS-RESILIENCE-3 | Anti-static analysis | **Fail.** Debug build, no R8 shrinking on the shared APK | Release build enables R8 (`isMinifyEnabled = true`). Wave 1 |
| MASVS-RESILIENCE-4 | Anti-dynamic analysis | **Fail.** `debuggable=true` | Wave 1 |
| MASVS-PRIVACY-1 | Minimize access to sensitive data | **Pass, with a note.** OTP SMS only pattern-checked, never stored; notification listener reads only ongoing call notifications | Broad permissions (SMS, usage access, overlay) are needed for the feature; document why in the app |
| MASVS-PRIVACY-2 | Prevent identification of the user | **Pass.** No server, no analytics, no IDs leave the phone | — |
| MASVS-PRIVACY-3 | Be transparent about data collection | **Partial.** Permission screens explain each one | Guardians aren't told what is stored about them or asked to agree (F-10) |
| MASVS-PRIVACY-4 | Give users control over their data | **Partial.** Reset erases all data | No guardian opt-out by SMS, no evidence export (F-07, F-10) |

**Score today, across 24 controls:** 6 pass or not applicable, 11 partial, 7 fail. Wave 1 should move 5 of the 7 failing controls up (CRYPTO-2, AUTH-1, RESILIENCE-2, -3 and -4). CODE-2 and RESILIENCE-1 stay failing until Phase 2.

## 6. Retest plan for Wave 1

Run these on a phone after the Wave 1 changes land, and record the results in this file.

| Test | Steps | Pass when |
|---|---|---|
| T-01 Release build | Run `security/run-scans.sh SPD.apk` | `debuggable` is absent or false; signer is not `Kavach Circle Demo`; `semgrep-spd.txt` has no F-02 hit |
| T-02 `run-as` blocked | `adb shell run-as com.kavachcircle.app ls shared_prefs` | "package not debuggable" |
| T-03 Clock forward | Add a second guardian, set the phone's date forward 2 days, wait for the next alert | New guardian does not receive alerts until 24 real hours pass |
| T-04 YES without code | From a guardian number, reply `YES` with no code to a pending request | Rejected, with a reply asking for the code |
| T-05 Wrong guardian's code | Guardian A replies with guardian B's code | Rejected |
| T-06 Demo mode | Install the release build and open Settings | No demo switch; 30-min threshold and 24 h wait apply |
| T-07 Tapjacking | Use a test app that draws a transparent `TYPE_APPLICATION_OVERLAY` over the pause screen and taps "Continue" | Tap is ignored; overlay hidden on Android 12+ |
| T-08 All three signals | Long call + payment app + OTP SMS | No "Continue without approval" button |
| T-09 SMS limit | Trigger 20 alerts in a minute | At most the configured cap is sent; failed sends retried |
| T-10 Reset and removal | Tap "Forgot PIN?" and try to remove a guardian | Both wait for a guardian's approval |
| T-11 JOIN opt-in | Add a guardian who does not reply | Guardian stays inactive and gets no alerts |
| T-12 No APK link | Add a guardian and read the SMS | No URL ending in `.apk` |
| T-13 PIN lockout | Enter 5 wrong PINs in the "turn off protection" dialog, then kill and reopen the app | Lockout still applies |

## 7. Supply chain notes

- Gradle plugins and AndroidX libraries use fixed versions, which is good. There is no Gradle wrapper in the repo, and no `gradle/verification-metadata.xml`, so downloaded artifacts aren't checked against known hashes.
- `actions/checkout@v4`, `actions/setup-java@v4`, `gradle/actions/setup-gradle@v4` and `actions/upload-artifact@v4` use moving tags. Pin each to a full commit SHA.
- The workflow deletes and recreates the `app` release on every push, so there is no history of what was shipped. Publish versioned releases with a `SHA256SUMS` file and a GitHub build provenance attestation (`actions/attest-build-provenance`).
- Store the release keystore as a GitHub Actions secret and remove `app/kavach-demo.keystore` from the repo. Since the old key is public, treat it as compromised and keep it only for the demo build.

## Phase 2 update

| Finding | Status |
|---|---|
| F-13 | Fixed in Phase 2: keys renew at 6 months, expire at 12, and a guardian revokes a lost phone's key by texting LOST. See `docs/security/PHASE-2.md` |
| F-14 | Fixed in code in Phase 2: bank hold and 1930 report open automatically when all three signals fire, or from *I paid a scammer*. Live bank, NPCI and 1930 links need partners; demo partners stand in, and release builds never fake a result |
| MASVS-RESILIENCE-1 | Pass for on-phone checks in Phase 2: root, root apps, re-signed app, debugging and key hardware; an unsafe phone accepts only signed approvals. Google Play Integrity needs a Play listing and a server |
| F-11 | Fixed: `gradle/verification-metadata.xml` pins the SHA-256 of all 353 build and test dependencies, so a swapped artifact fails the build. Each published APK gets a signed SLSA build-provenance attestation (`gh attestation verify SPD.apk --repo Saad07Knight/Kavach-Circle`). To refresh checksums after a dependency bump, run *Unit tests* by hand on that branch and commit the `verification-metadata` artifact |

