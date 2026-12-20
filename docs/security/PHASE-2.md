# Phase 2: partner features

Phase 2 closes the last three judge gaps (F-13 key management, F-14 response stops at the alert, MASVS-RESILIENCE-1 platform integrity). The parts that need a bank, NPCI or the 1930 helpline sit behind small interfaces with a working demo partner. The parts that need no partner are fully built.

| Feature | Status | Where |
|---|---|---|
| Bank / NPCI payment hold | Built behind `HoldPartner`. Demo partner in test builds; release builds say "call your bank" and never fake a hold | `Phase2.kt`, `Partners.kt` |
| Report to 1930 / cybercrime.gov.in | Built behind `ReportPartner`. The complaint packet is built and shareable in every build; demo partner "files" it in test builds | `Phase2.kt` (`Report1930`), `Partners.kt` |
| Phone integrity check | Fully built, on the phone, offline | `Phase2.kt` (`Integrity`), `Partners.kt` (`DeviceCheck`) |
| Guardian key lifecycle | Fully built | `Phase2.kt` (`KeyLife`), `Prefs.kt`, `Messenger.kt` |
| Google Play Integrity verdict | Needs a Google Cloud project, a server to check the token and a Play Store listing | Partner step |

## Golden-hour response

When the long call, the payment app and the bank OTP all fire (or the person taps **I paid a scammer** on *Evidence and 1930*), S.P.D opens one case:

1. Asks the bank to hold the payment: the exact amount and payee if the person typed them on the pause screen, otherwise all outgoing UPI payments for 2 hours.
2. Builds the 1930 complaint (category, victim, time, amount, payee, app, evidence-log hash) and files it.
3. Writes both results to the signed evidence log (`BANK_HOLD`, `REPORT_1930`).
4. Texts the guardians. Real build: "S.P.D ALERT: Asha may have been scammed. Help them call their bank now to stop the payment. Help them call 1930 now. Call Asha now." It names a hold or a 1930 report only after a real partner confirms it. Demo build: "…DEMO TEST only: no bank was contacted and no 1930 report was filed…".
5. Shows the case, with **Share 1930 report**, on *Evidence and 1930*.

The same trigger never opens two cases. A partner plugs in by implementing `HoldPartner.hold(case)` or `ReportPartner.file(case, packet)` and returning it from `Partners.hold()` / `Partners.report()`.

**Honesty rule:** demo partners run only in the demo build with demo mode on. The release build uses `NoHold` and `NoReport`, which never claim a hold or a filed report. The person and the guardians are told to call the bank and 1930, with the report ready to share.

## Phone integrity check

Runs every 6 hours, on the *Phone check* screen, and on the home screen.

| Signal | Result |
|---|---|
| `su` binary, root manager app (Magisk, SuperSU, KernelSU…) | Unsafe |
| App signing certificate differs from the release certificate (repackaged app) | Unsafe |
| Release app is debuggable or has a debugger attached | Unsafe |
| Unofficial Android build (test-keys), emulator, no secure key hardware | Warning |

On an unsafe phone, S.P.D switches to strict mode: only fingerprint-signed approvals from paired guardians count, for every amount, because a rooted phone can fake SMS. Guardians get one SMS the first time the phone turns unsafe.

The release certificate's SHA-256 is baked into the app by CI (`SPD_CERT_SHA256`), and the build fails if it does not match the certificate `apksigner` reports for both APKs, so a wrong value can never ship.

## Guardian key lifecycle

| Stage | What happens |
|---|---|
| Pair | In person by QR; both phones show the same safety code. A new key restarts the 24-hour wait |
| Renew | After 6 months the guardian list shows "Key renews in N d" |
| Expire | After 12 months the key stops counting until the guardian pairs again (logged as `KEY_EXPIRED`) |
| Lost phone | The guardian texts **LOST** from their SIM. The key is revoked at once (`KEY_REVOKED`); they pair the new phone in person. The person can also unpair with their PIN |

Revoking only removes trust, so LOST needs no code: the worst a spoofed LOST can do is make a guardian pair again, and large payments stay blocked meanwhile.

## Tests

`Phase2Test` (20 JVM tests) covers the rules. `AppFlowTest` adds 7 flow tests on a simulated phone: all three signals open a case with a hold and a report, release mode never claims a hold, LOST revokes only from the guardian's own number, keys expire after a year, a rooted phone alerts guardians once and needs signed approvals, and both screens show the results.
