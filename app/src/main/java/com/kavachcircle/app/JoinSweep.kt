package com.kavachcircle.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.util.Log

/**
 * Finds a guardian's JOIN reply in the SMS inbox.
 *
 * On real phones the live SMS broadcast does not always reach S.P.D: Xiaomi, Oppo, Vivo and Realme
 * phones drop it when the app is not allowed to auto-start or its process was cleared, and the app
 * may simply not have been running. The reply still lands in the phone's SMS inbox, so S.P.D looks
 * there whenever the app opens and every minute while protection runs.
 *
 * Only messages from numbers that were invited and have not joined yet are read, and only to look
 * for that guardian's own 6-digit invite code. Nothing is stored.
 */
object JoinSweep {
    /** Replies older than this are not looked at. Invites are re-sent, not waited on, after a week. */
    private const val LOOK_BACK_MS = 7L * 24 * 60 * 60 * 1000

    fun canRead(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** Guardians still waiting to reply, so callers can skip the inbox when nobody is. */
    fun anyWaiting(c: Context): Boolean =
        Prefs.role(c) == Prefs.ROLE_VICTIM && Prefs.guardians(c).any { !it.joined && it.joinCode.isNotEmpty() }

    /** Returns the names of guardians whose agreement was found. */
    fun run(c: Context): List<String> {
        if (!anyWaiting(c)) return emptyList()
        if (!canRead(c)) { Prefs.noteInboxCheck(c, 0, false); return emptyList() }
        val waiting = Prefs.guardians(c).filter { !it.joined && it.joinCode.isNotEmpty() }.associateBy { it.phone }
        val found = LinkedHashMap<String, String>() // phone -> name
        var fromThem = 0
        val noted = HashSet<String>()
        try {
            c.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf((System.currentTimeMillis() - LOOK_BACK_MS).toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cur ->
                var n = 0
                while (cur.moveToNext() && n++ < 500) {
                    val g = waiting[Phone.norm(cur.getString(0) ?: continue)] ?: continue
                    if (g.phone in found) continue
                    val body = cur.getString(1) ?: continue
                    fromThem++
                    // Newest first: show the newest message from each waiting guardian.
                    if (noted.add(g.phone)) Prefs.noteGuardianText(c, g.phone, body, cur.getLong(2))
                    if (GuardianCommand.containsCode(body, g.joinCode)) found[g.phone] = g.name
                }
            }
        } catch (e: Exception) {
            Log.w("Kavach", "SMS inbox not readable", e)
            Prefs.noteInboxCheck(c, 0, false)
            return emptyList()
        }
        Prefs.noteInboxCheck(c, fromThem, true)
        return found.filter { (phone, _) ->
            Messenger.acceptJoinCode(c, phone, waiting.getValue(phone).joinCode, "reply found in SMS inbox")
        }.values.toList()
    }
}
