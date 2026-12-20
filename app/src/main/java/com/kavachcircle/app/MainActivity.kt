package com.kavachcircle.app

import android.Manifest
import android.animation.Animator
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.widget.ImageView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One activity, several pages:
 *   welcome -> signup -> signup2 (PIN)      first run: create the account on this phone
 *   login                                   PIN lock every time the app is opened
 *   home + sub-pages                        a different dashboard for the protected person and for a guardian
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val LOCK_AFTER_MS = 5 * 60 * 1000L
        @androidx.annotation.VisibleForTesting internal var unlocked = false
        private var lastActive = 0L
        private val AUTH_PAGES = setOf("welcome", "signup", "signup2", "login")
        private val SMS_PERMS = listOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS)
        /** The all-permissions screen is offered once per app start while something is missing. */
        private var setupOffered = false
    }

    private lateinit var scroll: ScrollView
    private lateinit var root: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val anims = ArrayList<Animator>()
    private var page = "home"
    private var animate = false
    private var index = 0

    // live widgets on the protected person's home page
    private var live: TextView? = null
    private var chips: List<TextView> = emptyList()

    // login page state
    private var pin = ""
    private var dots: List<View> = emptyList()
    private var loginMsg: TextView? = null

    // signup state
    private var suRole = Prefs.ROLE_VICTIM

    private val permReq = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { build(false) }

    // "Allow everything": one pop-up for all runtime permissions, then each Settings screen in turn.
    private var walking = false
    private var resumed = false
    private val askedSpecial = HashSet<String>()
    private val allReq = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        walking = true
        nextSpecial()
    }

    /** The guardian whose QR code is being scanned for in-person pairing. */
    private var pairingPhone = ""
    private val scanQr = registerForActivityResult(ScanContract()) { r -> r.contents?.let { onPairingScanned(it) } }

    /**
     * Redraws the page when a guardian joins, leaves or is changed, or an alert arrives, which happen in the
     * SMS receiver while this screen may be open. Held in a field because Android keeps these listeners weakly.
     */
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in Prefs.LIVE_KEYS && page in setOf("home", "guardians", "evidence", "pair", "check")) handler.post { build(false) }
    }

    private val liveLoop = object : Runnable {
        override fun run() {
            live?.text = liveText()
            updateChips()
            handler.postDelayed(this, 2000)
        }
    }

    /** [runtime] lists the Android permissions asked in a pop-up; empty means a Settings screen (special access). */
    private data class Perm(val label: String, val granted: () -> Boolean, val request: () -> Unit, val runtime: List<String> = emptyList())

    private fun isVictim() = Prefs.role(this) == Prefs.ROLE_VICTIM

    private fun accountReady() = Prefs.role(this).isNotEmpty() && Prefs.name(this).isNotEmpty() &&
        Prefs.phone(this).length == 10 && Prefs.hasPins(this)

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // PINs are typed here: drop taps that arrive through another app's window drawn on top.
        window.decorView.filterTouchesWhenObscured = true
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 26), Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 40))
        }
        scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(root) }
        setContentView(scroll)
        Prefs.migrate(this) // seal any data an older version left unencrypted
        if (Prefs.role(this) == Prefs.ROLE_GUARDIAN) GuardianSide.scheduleCheckins(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    page == "signup" -> nav("welcome")
                    page in AUTH_PAGES || page == "home" -> moveTaskToBack(true)
                    else -> nav("home")
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        val now = SystemClock.elapsedRealtime()
        if (!accountReady()) {
            if (page !in AUTH_PAGES || page == "login") {
                val half = Prefs.role(this).isNotEmpty() && Prefs.name(this).isNotEmpty() && Prefs.phone(this).length == 10
                page = if (half) "signup2" else "welcome"
            }
        } else if (!unlocked || now - lastActive > LOCK_AFTER_MS) {
            unlocked = false
            pin = ""
            page = "login"
        } else if (page in AUTH_PAGES) {
            page = "home"
        }
        build(true)
        handler.removeCallbacks(liveLoop)
        handler.post(liveLoop)
        Prefs.listen(this, prefsListener)
        // A guardian's JOIN the phone did not pass on live (auto-start blocked, app closed) is still in the inbox.
        if (accountReady() && JoinSweep.anyWaiting(this)) JoinSweep.run(this).forEach { toast("$it agreed to be your guardian ✓") }
        // Back from a Settings screen during "Allow everything": open the next one.
        resumed = true
        if (walking && page == "setup") handler.postDelayed({ if (walking && resumed) nextSpecial() }, 600)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        Prefs.unlisten(this, prefsListener)
        lastActive = SystemClock.elapsedRealtime()
        handler.removeCallbacks(liveLoop)
    }

    override fun onDestroy() {
        stopAnims()
        super.onDestroy()
    }

    private fun stopAnims() {
        anims.forEach { it.cancel() }
        anims.clear()
    }

    // ------------------------------------------------------------------ page plumbing

    @androidx.annotation.VisibleForTesting
    internal fun nav(p: String) {
        page = p
        build(true)
        scroll.scrollTo(0, 0)
    }

    /** Adds a view to the page; on a fresh page each view swings in after the one before it. */
    private fun add(v: View) {
        root.addView(v)
        if (animate) Ui.enter(v, index++)
    }

    private fun build(withAnimation: Boolean) {
        stopAnims()
        root.removeAllViews()
        animate = withAnimation
        index = 0
        live = null
        chips = emptyList()
        dots = emptyList()
        loginMsg = null
        when (page) {
            "welcome" -> welcomePage()
            "signup" -> signupPage()
            "signup2" -> signupPinPage()
            "login" -> loginPage()
            "profile" -> profilePage()
            "perms" -> permsPage()
            "how" -> howPage()
            "guardians" -> if (isVictim()) guardiansPage() else guardianHome()
            "pins" -> if (isVictim()) pinsPage() else guardianHome()
            "shield" -> if (isVictim()) shieldPage() else guardianHome()
            "settings" -> if (isVictim()) settingsPage() else guardianHome()
            "person" -> if (isVictim()) victimHome() else personPage()
            "pair" -> if (isVictim()) victimHome() else pairPage()
            "setup" -> setupPage()
            "evidence" -> if (isVictim()) evidencePage() else guardianHome()
            "check" -> if (isVictim()) phoneCheckPage() else guardianHome()
            else -> if (isVictim()) victimHome() else guardianHome()
        }
    }

    private fun centered(v: View, top: Int = 12): View {
        val lp = v.layoutParams as LinearLayout.LayoutParams
        lp.gravity = Gravity.CENTER_HORIZONTAL
        lp.marginEnd = 0
        lp.topMargin = Ui.dp(this, top)
        return v
    }

    private fun centerText(t: TextView): TextView {
        t.gravity = Gravity.CENTER_HORIZONTAL
        return t
    }

    /** Top bar. Home: menu, title, profile. Sub-page: back arrow and title. */
    private fun topBar(title: String, sub: Boolean) {
        val bar = Ui.row(this, 0)
        bar.addView(Ui.iconBtn(this, if (sub) R.drawable.ic_back else R.drawable.ic_menu) { v ->
            if (sub) nav("home") else showMenu(v)
        })
        if (!sub) bar.addView(Ui.logo(this, 40).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = Ui.dp(this@MainActivity, 10)
        })
        val t = Ui.col(this)
        t.addView(Ui.tag(this, if (sub) "S.P.D" else if (isVictim()) "S.P.D · PROTECTED" else "S.P.D · GUARDIAN"))
        t.addView(Ui.text(this, title, 20f, Ui.INK, true))
        bar.addView(t)
        if (!sub) {
            val av = Ui.avatar(this, Prefs.name(this).take(1).uppercase().ifBlank { "K" }, Ui.CYAN)
            (av.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
            av.setOnClickListener { nav("profile") }
            bar.addView(av)
        }
        add(bar)
    }

    private fun showMenu(anchor: View) {
        val items = if (isVictim()) listOf(
            "Profile" to "profile", "Guardians" to "guardians", "PIN and duress PIN" to "pins",
            "Screen-share shield" to "shield", "Permissions" to "perms", "Settings" to "settings",
            "How S.P.D works" to "how", "Log out" to "logout"
        ) else listOf(
            "Profile" to "profile", "Person I protect" to "person", "Permissions" to "perms",
            "How S.P.D works" to "how", "Log out" to "logout"
        )
        val m = PopupMenu(this, anchor)
        items.forEachIndexed { i, e -> m.menu.add(0, i, i, e.first) }
        m.setOnMenuItemClickListener { item ->
            val target = items[item.itemId].second
            if (target == "logout") logout() else nav(target)
            true
        }
        m.show()
    }

    /** Lays tiles out two per row. */
    private fun grid(tiles: List<View>) {
        tiles.chunked(2).forEach { pair ->
            val r = Ui.row(this, 12)
            r.gravity = Gravity.TOP
            pair.forEachIndexed { i, t ->
                t.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i == 0) marginEnd = Ui.dp(this@MainActivity, 6) else marginStart = Ui.dp(this@MainActivity, 6)
                }
                r.addView(t)
            }
            if (pair.size == 1) r.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = Ui.dp(this@MainActivity, 6) }
            })
            add(r)
        }
    }

    // ------------------------------------------------------------------ account: welcome, sign up, log in

    private fun welcomePage() {
        val badge = Ui.logo(this, 140)
        add(centered(badge, 40))
        anims.add(Ui.spin(badge))
        add(centerText(Ui.text(this, "S.P.D", 34f, Ui.INK, true)).apply { setPadding(0, Ui.dp(this@MainActivity, 18), 0, 0) })
        add(centerText(Ui.tag(this, "SCAM PROTECTION & DETECTION")))
        add(centerText(Ui.title(this, "Stop scam calls before the money moves")))
        val c = Ui.card(this)
        listOf("Pauses risky payments", "Asks your family first", "Never records calls")
            .forEach { c.addView(Ui.text(this, "✓  $it", 14f, Ui.INK).apply { setPadding(0, Ui.dp(this@MainActivity, 5), 0, 0) }) }
        add(c)

        add(Ui.button(this, "Create my account", Ui.CYAN, Ui.DARK) { nav("signup") })
    }

    private fun signupPage() {
        add(Ui.tag(this, "STEP 1 OF 2"))
        add(Ui.title(this, "Create your account"))
        add(Ui.bar(this, 0.5f, Ui.CYAN))

        add(Ui.text(this, "Who will use this phone?", 15f, Ui.INK, true).apply { setPadding(0, Ui.dp(this@MainActivity, 18), 0, 0) })
        val a = Ui.tile(this, R.drawable.ic_stat, "Protect me", "I could be targeted by a scam call", Ui.CYAN) {}
        val b = Ui.tile(this, R.drawable.ic_users, "I'm a guardian", "I watch over a family member", Ui.AMBER) {}
        fun mark() {
            a.background = Ui.round(this, if (suRole == Prefs.ROLE_VICTIM) Ui.PANEL2 else Ui.PANEL, if (suRole == Prefs.ROLE_VICTIM) Ui.CYAN else Ui.LINE)
            b.background = Ui.round(this, if (suRole == Prefs.ROLE_GUARDIAN) Ui.PANEL2 else Ui.PANEL, if (suRole == Prefs.ROLE_GUARDIAN) Ui.AMBER else Ui.LINE)
        }
        a.setOnClickListener { suRole = Prefs.ROLE_VICTIM; mark() }
        b.setOnClickListener { suRole = Prefs.ROLE_GUARDIAN; mark() }
        mark()
        grid(listOf(a, b))

        val name = Ui.edit(this, "Your name, e.g. Sunita")
        val phone = Ui.edit(this, "Your 10-digit mobile number", Ui.PHONE_INPUT)
        name.setText(Prefs.name(this))
        phone.setText(Prefs.phone(this))
        add(name)
        add(phone)
        add(Ui.button(this, "Next", Ui.CYAN, Ui.DARK) {
            if (name.text.isBlank() || Phone.norm(phone.text.toString()).length != 10) {
                toast("Enter your name and a 10-digit number")
            } else {
                Prefs.setIdentity(this, name.text.toString(), phone.text.toString())
                Prefs.setRole(this, suRole)
                nav("signup2")
            }
        })
    }

    private fun signupPinPage() {
        val victim = isVictim()
        add(Ui.tag(this, "STEP 2 OF 2"))
        add(Ui.title(this, "Choose your PIN"))
        add(Ui.bar(this, 1f, Ui.CYAN))
        add(Ui.text(this, "You will enter this 4-digit PIN each time you open S.P.D.", 14f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 14), 0, 0)
        })
        val real = Ui.edit(this, "PIN (4 digits)", Ui.PIN_INPUT)
        val second = Ui.edit(this, if (victim) "Duress PIN (4 digits, different)" else "Enter the PIN again", Ui.PIN_INPUT)
        add(real)
        add(second)
        if (victim) {
            val c = Ui.card(this, Ui.AMBER)
            c.addView(Ui.text(this, "What is a duress PIN?", 15f, Ui.AMBER, true))
            c.addView(Ui.text(this, "Forced to switch S.P.D off? Use this PIN. It looks off but keeps protecting you and alerts family.", 13f, Ui.MUTED))
            add(c)
        }
        add(Ui.button(this, "Finish", Ui.CYAN, Ui.DARK) {
            val x = real.text.toString()
            val y = second.text.toString()
            val problem = Pins.setupProblem(x, y, victim)
            when {
                problem != null -> toast(problem)
                else -> {
                    if (victim) Prefs.setPins(this, x, y) else Prefs.setPin(this, x)
                    unlocked = true
                    lastActive = SystemClock.elapsedRealtime()
                    setupOffered = true
                    nav("setup")
                }
            }
        })
        add(Ui.button(this, "Back") { nav("signup") })
    }

    private fun loginPage() {
        val badge = Ui.logo(this, 110)
        add(centered(badge, 30))
        anims.add(Ui.spin(badge))
        add(centerText(Ui.text(this, "Welcome back, ${Prefs.name(this)}", 22f, Ui.INK, true)).apply {
            setPadding(0, Ui.dp(this@MainActivity, 18), 0, 0)
        })
        val msg = centerText(Ui.text(this, "Enter your PIN", 14f, Ui.MUTED))
        loginMsg = msg
        add(msg)

        val dotRow = Ui.row(this, 18)
        dotRow.gravity = Gravity.CENTER
        val list = ArrayList<View>()
        repeat(4) {
            val d = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 16)).apply {
                    marginStart = Ui.dp(this@MainActivity, 9)
                    marginEnd = Ui.dp(this@MainActivity, 9)
                }
            }
            list.add(d)
            dotRow.addView(d)
        }
        dots = list
        add(dotRow)
        refreshDots()

        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "⌫")).forEach { keys ->
            val r = Ui.row(this, 14)
            r.gravity = Gravity.CENTER
            keys.forEach { k ->
                if (k.isEmpty()) {
                    r.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 68), Ui.dp(this@MainActivity, 68)).apply {
                            marginStart = Ui.dp(this@MainActivity, 10)
                            marginEnd = Ui.dp(this@MainActivity, 10)
                        }
                    })
                } else {
                    r.addView(Ui.key(this, k) { onKey(k, dotRow) })
                }
            }
            add(r)
        }

        add(centerText(Ui.text(this, "Forgot PIN?", 14f, Ui.CYAN)).apply {
            setPadding(0, Ui.dp(this@MainActivity, 20), 0, Ui.dp(this@MainActivity, 6))
            setOnClickListener { forgotPin() }
        })
        if (isVictim() && Prefs.activeGuardians(this).isNotEmpty()) {
            add(Ui.button(this, "SOS: text and call my family now", Ui.RED, Ui.DARK) { sos() })
        }
    }

    private fun refreshDots() {
        dots.forEachIndexed { i, d ->
            d.background = Ui.oval(this, if (i < pin.length) Ui.CYAN else Ui.BG, if (i < pin.length) Ui.CYAN else Ui.MUTED)
        }
    }

    private fun onKey(k: String, dotRow: View) {
        val lockLeft = Prefs.pinLockLeftMs(this)
        if (lockLeft > 0) {
            loginMsg?.text = "Too many wrong tries. Wait ${lockLeft / 1000 + 1} seconds."
            Ui.shake(dotRow)
            return
        }
        if (k == "⌫") {
            pin = pin.dropLast(1)
            refreshDots()
            return
        }
        if (pin.length >= 4) return
        pin += k
        refreshDots()
        if (pin.length < 4) return
        val entered = pin
        handler.postDelayed({
            when (Prefs.tryPin(this, entered)) {
                1 -> openApp()
                2 -> {
                    // Duress PIN at the lock screen: open as normal, look switched off, alert the family.
                    Prefs.setFakeOff(this, true)
                    Messenger.toGuardians(this, "DURESS")
                    MonitorService.start(this)
                    openApp()
                }
                else -> {
                    pin = ""
                    refreshDots()
                    val left = Prefs.pinLockLeftMs(this)
                    loginMsg?.text = if (left > 0) "Too many wrong tries. Wait ${left / 1000 + 1} seconds." else "Wrong PIN. Try again."
                    loginMsg?.setTextColor(Ui.RED)
                    Ui.shake(dotRow)
                }
            }
        }, 140)
    }

    private fun openApp() {
        pin = ""
        unlocked = true
        lastActive = SystemClock.elapsedRealtime()
        if (!setupOffered && allPerms().any { !it.granted() }) {
            setupOffered = true
            nav("setup")
        } else nav("home")
    }

    private fun logout() {
        unlocked = false
        pin = ""
        nav("login")
    }

    private fun forgotPin() {
        AlertDialog.Builder(this).setTitle("Reset S.P.D?")
            .setMessage("The PIN cannot be recovered. Resetting erases your account on this phone, and you set it up again." +
                if (isVictim()) " If you have an active guardian, they must reply YES by SMS before the reset happens." else "")
            .setPositiveButton("Reset") { _, _ -> requestReset() }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ protected person: home

    private fun victimHome() {
        val on = Prefs.enabled(this) && !Prefs.fakeOff(this)
        val gs = Prefs.guardians(this)
        val perms = victimPerms()
        val missing = perms.count { !it.granted() }
        topBar("Hello, ${Prefs.name(this)}", false)

        val status = Ui.card(this, if (on) Ui.GREEN else Ui.LINE)
        val head = Ui.row(this, 0)
        val badge = Ui.ring(this, if (on) Ui.GREEN else Ui.MUTED)
        if (on) anims.add(Ui.pulse(badge))
        head.addView(badge)
        val headText = Ui.col(this)
        headText.addView(Ui.text(this, if (on) "You are protected" else "Protection is off", 21f, if (on) Ui.GREEN else Ui.INK, true))
        val lv = Ui.text(this, liveText(), 13f, Ui.MUTED)
        live = lv
        headText.addView(lv)
        head.addView(headText)
        status.addView(head)
        if (on) {
            val chipRow = Ui.row(this, 14)
            val list = listOf(Ui.chip(this, "Long call"), Ui.chip(this, "Payment app"), Ui.chip(this, "Bank OTP"), Ui.chip(this, "Screen share"))
            list.forEach { chipRow.addView(it) }
            chips = list
            updateChips()
            status.addView(chipRow)
            status.addView(Ui.button(this, "Turn off protection (needs PIN)") { pinDialog() })
        } else {
            status.addView(Ui.button(this, "Turn on protection", Ui.CYAN, Ui.DARK) { turnOn() })
        }
        Ui.tilt(status)
        add(status)

        add(Ui.button(this, "SOS · Alert my family", Ui.RED, Ui.DARK) { sos() })

        val steps = listOf(
            Triple("Allow permissions", missing == 0, "setup"),
            Triple("Add a guardian", gs.isNotEmpty(), "guardians"),
            Triple("Turn on protection", on, "")
        )
        val done = steps.count { it.second }
        if (done < steps.size) {
            val sc = Ui.card(this, Ui.AMBER)
            sc.addView(Ui.text(this, "Finish setup · $done of ${steps.size}", 17f, Ui.INK, true))
            sc.addView(Ui.bar(this, done.toFloat() / steps.size, Ui.AMBER))
            steps.forEach { s ->
                sc.addView(Ui.text(this, (if (s.second) "✓  " else "○  ") + s.first, 14f, if (s.second) Ui.GREEN else Ui.INK).apply {
                    setPadding(0, Ui.dp(this@MainActivity, 8), 0, 0)
                    if (!s.second && s.third.isNotEmpty()) setOnClickListener { nav(s.third) }
                })
            }
            add(sc)
        }

        val shareOn = notifAccess()
        grid(listOf(
            Ui.tile(this, R.drawable.ic_users, "Guardians", if (gs.isEmpty()) "Add a family member" else "${gs.size} added", Ui.CYAN) { nav("guardians") },
            Ui.tile(this, R.drawable.ic_cast, "Screen-share shield", if (shareOn) "Watching video calls" else "Needs one permission", if (shareOn) Ui.GREEN else Ui.AMBER) { nav("shield") },
            Ui.tile(this, R.drawable.ic_lock, "PIN and duress PIN", "Change your PINs", Ui.CYAN) { nav("pins") },
            Ui.tile(this, R.drawable.ic_check, "Permissions", if (missing == 0) "All granted" else "$missing still needed", if (missing == 0) Ui.GREEN else Ui.AMBER) { nav("perms") },
            Ui.tile(this, R.drawable.ic_msg, "Test alert", "Send a test SMS", Ui.CYAN) { testSms() },
            Ui.tile(this, R.drawable.ic_shield, "Evidence and 1930", "Signed record for the bank", Ui.CYAN) { nav("evidence") },
            phoneCheckTile(),
            if (Prefs.demoAllowed) Ui.tile(this, R.drawable.ic_clock, "Demo mode", if (Prefs.demo(this)) "On: 1-minute calls" else "Off: 30-minute calls", if (Prefs.demo(this)) Ui.AMBER else Ui.CYAN) { nav("settings") }
            else Ui.tile(this, R.drawable.ic_clock, "Settings", "Log out or reset", Ui.CYAN) { nav("settings") },
            Ui.tile(this, R.drawable.ic_info, "How it works", "The rule in plain words", Ui.CYAN) { nav("how") },
            Ui.tile(this, R.drawable.ic_user, "Profile", "Your account", Ui.CYAN) { nav("profile") }
        ))
    }

    private fun updateChips() {
        if (chips.size < 4) return
        val call = Engine.onCall()
        Ui.setChip(chips[0], call && Engine.minutes() >= Prefs.thresholdMinutes(this))
        Ui.setChip(chips[1], call && Engine.paymentDuringCall)
        Ui.setChip(chips[2], call && Engine.otpDuringCall)
        Ui.setChip(chips[3], call && (Engine.remoteDuringCall || Engine.shareDuringCall))
    }

    private fun liveText(): String {
        if (!isVictim()) return ""
        if (!Prefs.enabled(this) || Prefs.fakeOff(this)) return "Turn protection on to start watching."
        if (!Engine.onCall()) return "No call right now. S.P.D is watching quietly."
        val m = Engine.minutes()
        return "On a call · ${m.toInt()} min ${((m - m.toInt()) * 60).toInt()} s" +
            (if (Engine.alertSent || Engine.remoteDuringCall || Engine.shareDuringCall) "\nYour family has been alerted." else "")
    }

    // ------------------------------------------------------------------ protected person: sub-pages

    private fun guardiansPage() {
        topBar("Guardians", true)
        add(Ui.text(this, "They get an SMS if a call looks like a scam.", 14f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0)
        })
        val gs = Prefs.guardians(this)
        gs.forEach { g ->
            val left = Prefs.waitLeftMs(this, g)
            val pending = !g.joined || left > 0
            val note = when {
                !g.joined -> " · invited, waiting for them to reply JOIN"
                left > 0 -> " · agreed ✓ · active ${GuardianRules.waitText(left)}"
                else -> " · active ✓"
            } + keyNote(g)
            val c = Ui.card(this, if (pending) Ui.AMBER else Ui.LINE)
            val r = Ui.row(this, 0)
            r.addView(Ui.avatar(this, g.name.take(1).uppercase().ifBlank { "G" }, if (pending) Ui.AMBER else Ui.CYAN))
            val t = Ui.col(this)
            t.addView(Ui.text(this, g.name, 16f, Ui.INK, true))
            t.addView(Ui.text(this, g.phone + note, 13f, if (pending) Ui.AMBER else Ui.MUTED))
            r.addView(t)
            r.addView(Ui.small(this, "Remove") { removeGuardianDialog(g) })
            c.addView(r)
            if (g.joined) c.addView(Ui.small(this, if (g.paired) "Pair a new phone by QR" else "Pair in person by QR", Ui.CYAN) { startPairing(g) })
            if (g.paired) c.addView(Ui.small(this, "Lost their phone? Unpair") { unpairDialog(g) })
            if (!g.joined) c.addView(Ui.text(this, lastFromText(g), 12f, Ui.MUTED))
            if (!g.joined) c.addView(Ui.small(this, "They replied? Check now", Ui.CYAN) { checkJoin(g) })
            if (!g.joined) c.addView(Ui.small(this, "Type the code they sent") { typeJoinCode(g) })
            if (!g.joined) c.addView(Ui.small(this, "Resend invite") {
                Prefs.ensureJoinCode(this, g.phone)?.let { Messenger.sms(this, it.phone, Messenger.text(this, "ADDED", code = it.joinCode)) }
                toast("Invite sent again to ${g.name}")
            })
            add(c)
        }
        if (gs.isEmpty()) add(Ui.card(this).apply { addView(Ui.text(this@MainActivity, "No guardians yet.", 14f, Ui.MUTED)) })
        if (gs.any { !it.joined }) add(Ui.text(this, smsHealthText() + " Build ${BuildConfig.VERSION_CODE}.", 12f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8), 0, 0)
        })
        add(Ui.button(this, "Add a guardian", Ui.CYAN, Ui.DARK) { addGuardianDialog() })
        if (gs.isNotEmpty()) add(Ui.button(this, "Send a test SMS to my guardians") { testSms() })
    }

    private fun pinsPage() {
        topBar("PIN and duress PIN", true)
        val c = Ui.card(this)
        c.addView(Ui.text(this, "Your PIN", 16f, Ui.INK, true))
        c.addView(Ui.text(this, "Opens the app and changes settings.", 13f, Ui.MUTED))
        add(c)
        val d = Ui.card(this, Ui.AMBER)
        d.addView(Ui.text(this, "Your duress PIN", 16f, Ui.AMBER, true))
        d.addView(Ui.text(this, "Looks like it switches off. Secretly alerts family.", 13f, Ui.MUTED))
        add(d)
        add(Ui.button(this, "Change PINs", Ui.CYAN, Ui.DARK) {
            askPin("Enter your current PIN") { r ->
                when (r) {
                    1 -> setPinsDialog()
                    2 -> duressOff()
                    else -> toast("Wrong PIN")
                }
            }
        })
    }

    private fun shieldPage() {
        topBar("Screen-share shield", true)
        val ok = notifAccess()
        val c = Ui.card(this, if (ok) Ui.GREEN else Ui.AMBER)
        val r = Ui.row(this, 0)
        val badge = Ui.ring(this, if (ok) Ui.GREEN else Ui.AMBER, 60, R.drawable.ic_cast)
        if (ok) anims.add(Ui.pulse(badge))
        r.addView(badge)
        val t = Ui.col(this)
        t.addView(Ui.text(this, if (ok) "Shield is on" else "One permission needed", 18f, if (ok) Ui.GREEN else Ui.AMBER, true))
        t.addView(Ui.text(this, if (ok) "Watching for screen sharing and remote-control apps during calls." else "Needs notification access.", 13f, Ui.MUTED))
        r.addView(t)
        c.addView(r)
        if (!ok) c.addView(Ui.button(this, "Allow notification access", Ui.AMBER, Ui.DARK) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        add(c)

        add(Ui.text(this, "WhatsApp, Meet, Zoom, Telegram, Teams · AnyDesk, TeamViewer, RustDesk", 12f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0)
        })
    }

    private fun settingsPage() {
        topBar("Settings", true)
        val dc = Ui.card(this)
        if (Prefs.demoAllowed) {
            // Test builds only. A release build has no demo mode at all.
            dc.addView(Ui.text(this, "Demo mode (test build only)", 17f, Ui.INK, true))
            dc.addView(Ui.text(this, "1-minute calls and guardian waits, for testing.", 13f, Ui.MUTED))
            @Suppress("DEPRECATION")
            val sw = Switch(this).apply {
                text = "Demo mode"
                setTextColor(Ui.INK)
                isChecked = Prefs.demo(this@MainActivity)
                setOnCheckedChangeListener { _, v -> Prefs.setDemo(this@MainActivity, v) }
            }
            dc.addView(sw)
            add(dc)
        }
        add(Ui.button(this, "Log out") { logout() })
        add(Ui.button(this, "Reset this phone (needs PIN)") { resetWithPin() })
    }

    // ------------------------------------------------------------------ guardian: home and sub-pages

    private fun guardianHome() {
        topBar("Hello, ${Prefs.name(this)}", false)
        val linked = Prefs.victimPhone(this).isNotEmpty()
        val who = Prefs.victimName(this).ifBlank { "them" }

        val hero = Ui.card(this, if (linked) Ui.CYAN else Ui.AMBER)
        val head = Ui.row(this, 0)
        val badge = Ui.ring(this, if (linked) Ui.CYAN else Ui.AMBER, 68, R.drawable.ic_users)
        if (linked) anims.add(Ui.pulse(badge))
        head.addView(badge)
        val t = Ui.col(this)
        if (linked) {
            t.addView(Ui.text(this, "Watching over $who", 20f, Ui.CYAN, true))
            t.addView(Ui.text(this, "Alerts open full screen here.", 13f, Ui.MUTED))
        } else {
            t.addView(Ui.text(this, "Who are you protecting?", 20f, Ui.AMBER, true))
            t.addView(Ui.text(this, "Add the person who made you their guardian.", 13f, Ui.MUTED))
        }
        head.addView(t)
        hero.addView(head)
        if (linked) {
            hero.addView(Ui.button(this, "Call $who now", Ui.CYAN, Ui.DARK) { call(Prefs.victimPhone(this)) })
        } else {
            hero.addView(Ui.button(this, "Add the person I protect", Ui.AMBER, Ui.DARK) { nav("person") })
        }
        Ui.tilt(hero)
        add(hero)

        if (linked) {
            val last = Prefs.lastCheckIn(this)
            val late = GuardianSide.overdue(this)
            val ck = Ui.card(this, if (late) Ui.RED else Ui.LINE)
            ck.addView(Ui.text(this, if (late) "No daily check-in from $who" else "Daily check-in", 15f, if (late) Ui.RED else Ui.INK, true))
            ck.addView(Ui.text(this, when {
                last == 0L -> "None yet."
                // nosemgrep: spd-wall-clock-security-timer -- hours since the last check-in, shown to the guardian
                late -> "Last one ${(System.currentTimeMillis() - last) / 3_600_000} h ago. Protection may be off. Call $who."
                else -> "All OK · ${SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(last))}"
            }, 13f, Ui.MUTED))
            add(ck)
        }

        add(Ui.text(this, "Recent alerts", 16f, Ui.INK, true).apply { setPadding(0, Ui.dp(this@MainActivity, 18), 0, 0) })
        val alerts = Prefs.alerts(this)
        if (alerts.isEmpty()) {
            add(Ui.card(this).apply {
                addView(Ui.text(this@MainActivity, "No alerts. All quiet.", 14f, Ui.MUTED))
            })
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
        alerts.take(8).forEach { a ->
            val color = when (a.second) {
                "DURESS", "TAMPER" -> Ui.RED
                "ALERT", "HELP", "APPROVE_REQ", "PAY_REQ", "RISK" -> Ui.AMBER
                else -> Ui.LINE
            }
            val c = Ui.card(this, color)
            val r = Ui.row(this, 0)
            r.addView(Ui.text(this, AlertActivity.titleFor(a.second), 14f, if (color == Ui.LINE) Ui.INK else color, true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(Ui.text(this, fmt.format(Date(a.first)), 12f, Ui.MUTED).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            c.addView(r)
            c.addView(Ui.text(this, a.third, 13f, Ui.MUTED))
            add(c)
        }

        val missing = guardianPerms().count { !it.granted() }
        grid(listOf(
            Ui.tile(this, R.drawable.ic_users, "Person I protect", if (linked) who else "Not added yet", if (linked) Ui.CYAN else Ui.AMBER) { nav("person") },
            Ui.tile(this, R.drawable.ic_lock, "Pair in person", if (Prefs.guardianPaired(this)) "Paired: fingerprint approvals" else "Show my QR code", if (Prefs.guardianPaired(this)) Ui.GREEN else Ui.AMBER) { nav("pair") },
            Ui.tile(this, R.drawable.ic_check, "Permissions", if (missing == 0) "All granted" else "$missing still needed", if (missing == 0) Ui.GREEN else Ui.AMBER) { nav("perms") },
            Ui.tile(this, R.drawable.ic_info, "How it works", "What each alert means", Ui.CYAN) { nav("how") },
            Ui.tile(this, R.drawable.ic_user, "Profile", "Your account", Ui.CYAN) { nav("profile") }
        ))
    }

    private fun personPage() {
        topBar("Person I protect", true)
        val c = Ui.card(this, Ui.CYAN)
        c.addView(Ui.text(this, "Who added you as their guardian?", 13f, Ui.MUTED))
        val n = Ui.edit(this, "Their name, e.g. Mom")
        val ph = Ui.edit(this, "Their 10-digit mobile number", Ui.PHONE_INPUT)
        n.setText(Prefs.victimName(this))
        ph.setText(Prefs.victimPhone(this))
        c.addView(n)
        c.addView(ph)
        c.addView(Ui.button(this, "Save", Ui.CYAN, Ui.DARK) {
            if (n.text.isBlank() || Phone.norm(ph.text.toString()).length != 10) toast("Enter their name and a 10-digit number")
            else { Prefs.setVictim(this, n.text.toString(), ph.text.toString()); toast("Saved"); nav("home") }
        })
        add(c)
    }

    /**
     * Guardian: makes the fingerprint-locked approval key and shows it as a QR code for the protected
     * person to scan, in person. The key itself never leaves this phone's secure hardware.
     */
    private fun pairPage() {
        topBar("Pair in person", true)
        val who = Prefs.victimName(this).ifBlank { "the person you protect" }
        if (!Prefs.guardianPaired(this)) {
            val c = Ui.card(this, Ui.AMBER)
            c.addView(Ui.text(this, "Approve big payments with your fingerprint", 17f, Ui.INK, true))
            c.addView(Ui.text(this, "Sit with $who. They scan your QR code once.", 13f, Ui.MUTED))
            c.addView(Ui.button(this, "Create my key and show the QR", Ui.CYAN, Ui.DARK) {
                when {
                    Prefs.phone(this).length != 10 -> toast("Add your mobile number in Profile first")
                    !GuardianSide.canUseFingerprint(this) -> toast("Set up a fingerprint (or strong face unlock) in this phone's Settings first")
                    else -> try {
                        Keys.createApproveKey()
                        Prefs.setGuardianPaired(this, true)
                        build(false)
                    } catch (e: Exception) { toast("This phone could not make a fingerprint-locked key") }
                }
            })
            add(c)
            return
        }
        val text = GuardianSide.pairingText(this)
        val c = Ui.card(this, Ui.CYAN)
        c.addView(Ui.text(this, "Let $who scan this", 17f, Ui.INK, true))
        val img = ImageView(this).apply {
            setImageBitmap(GuardianSide.qr(text, 600))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 260), Ui.dp(this@MainActivity, 260)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = Ui.dp(this@MainActivity, 12)
            }
        }
        c.addView(img)
        c.addView(centerText(Ui.text(this, "Safety code  ${Pairing.safetyCode(Keys.publicKey(Keys.APPROVE))}", 20f, Ui.CYAN, true)))
        c.addView(Ui.text(this, "Both phones should show this code. Never send this QR to anyone.", 13f, Ui.MUTED))
        add(c)
        add(Ui.button(this, "Make a new key") {
            AlertDialog.Builder(this).setTitle("Make a new key?")
                .setMessage("$who will need to scan your new QR code, and you will wait 24 hours again before you can approve.")
                .setPositiveButton("Make new key") { _, _ ->
                    try { Keys.createApproveKey(); build(false) } catch (e: Exception) { toast("Could not make a key") }
                }
                .setNegativeButton("Cancel", null).show()
        })
        add(Ui.text(this, "Lost this phone? Text LOST to ${Prefs.victimPhone(this).ifBlank { who }} from your SIM. Then pair the new phone.", 13f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0)
        })
    }

    /** Protected person: the signed evidence log, ready to share with the bank or the 1930 helpline. */
    private fun evidencePage() {
        topBar("Evidence and 1930", true)
        val chain = Prefs.evidence(this)
        val ok = EvidenceLog.verify(this)
        val c = Ui.card(this, if (ok) Ui.GREEN else Ui.RED)
        c.addView(Ui.text(this, if (ok) "Record intact · ${chain.size} entries" else "Record failed its check", 17f, if (ok) Ui.GREEN else Ui.RED, true))
        c.addView(Ui.text(this, "Signed timeline of what S.P.D saw. Cannot be edited.", 13f, Ui.MUTED))
        add(c)
        val h = Ui.card(this, Ui.AMBER)
        h.addView(Ui.text(this, "Lost money to a scam?", 17f, Ui.AMBER, true))
        h.addView(Ui.text(this, "Call 1930 and your bank right away. Share this record.", 13f, Ui.MUTED))
        h.addView(Ui.button(this, "I paid a scammer", Ui.RED, Ui.DARK) { reportScamDialog() })
        h.addView(Ui.button(this, "Call 1930") { open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930"))) })
        h.addView(Ui.button(this, "Share record", Ui.CYAN, Ui.DARK) {
            open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "S.P.D evidence report").putExtra(Intent.EXTRA_TEXT, EvidenceLog.report(this)), "Share evidence"))
        })
        add(h)
        Prefs.lastCase(this)?.let { k ->
            val real = !k.demo
            val cc = Ui.card(this, if (real && k.held) Ui.GREEN else Ui.AMBER)
            cc.addView(Ui.text(this, if (k.demo) "Demo case ${k.id} · test only" else "Case ${k.id}", 17f, Ui.INK, true))
            cc.addView(Ui.text(this, "Bank: " + (if (real && k.held) "hold confirmed · ${k.holdRef}" else k.holdNote), 13f, if (real && k.held) Ui.GREEN else Ui.AMBER))
            cc.addView(Ui.text(this, "1930: " + (if (real && k.filed) "report confirmed · ${k.reportRef}" else k.reportNote), 13f, if (real && k.filed) Ui.GREEN else Ui.AMBER))
            cc.addView(Ui.button(this, "Share 1930 report", Ui.CYAN, Ui.DARK) {
                open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Cyber fraud report ${k.id}").putExtra(Intent.EXTRA_TEXT, k.packet + "\n" + EvidenceLog.report(this)), "Share report"))
            })
            add(cc)
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
        chain.takeLast(15).reversed().forEach { e ->
            add(Ui.card(this).apply {
                addView(Ui.text(this@MainActivity, "${fmt.format(Date(e.wall))} · ${e.type}", 13f, Ui.INK, true))
                addView(Ui.text(this@MainActivity, e.detail, 12f, Ui.MUTED))
            })
        }
    }

    // ------------------------------------------------------------------ shared pages

    private fun profilePage() {
        topBar("Profile", true)
        val av = Ui.avatar(this, Prefs.name(this).take(1).uppercase().ifBlank { "K" }, Ui.CYAN)
        av.layoutParams = LinearLayout.LayoutParams(Ui.dp(this, 84), Ui.dp(this, 84))
        av.textSize = 34f
        add(centered(av, 22))
        anims.add(Ui.spin(av))
        add(centerText(Ui.text(this, Prefs.name(this), 22f, Ui.INK, true)).apply { setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0) })
        add(centerText(Ui.text(this, if (isVictim()) "Protected account" else "Guardian account", 13f, Ui.AMBER)))

        val c = Ui.card(this)
        c.addView(Ui.text(this, "Your details", 16f, Ui.INK, true))
        val name = Ui.edit(this, "Your name")
        val phone = Ui.edit(this, "Your 10-digit mobile number", Ui.PHONE_INPUT)
        name.setText(Prefs.name(this))
        phone.setText(Prefs.phone(this))
        c.addView(name)
        c.addView(phone)
        c.addView(Ui.button(this, "Save changes", Ui.CYAN, Ui.DARK) {
            if (name.text.isBlank() || Phone.norm(phone.text.toString()).length != 10) toast("Enter your name and a 10-digit number")
            else { Prefs.setIdentity(this, name.text.toString(), phone.text.toString()); toast("Saved"); build(false) }
        })
        add(c)
        add(Ui.button(this, "Log out") { logout() })
        add(Ui.button(this, if (isVictim()) "Reset this phone (needs PIN)" else "Reset this phone") { resetWithPin() })
        add(centerText(Ui.text(this, "Your account is stored only on this phone.", 12f, Ui.MUTED)))
    }

    private fun permsPage() {
        topBar("Permissions", true)
        if (allPerms().any { !it.granted() }) add(Ui.button(this, "Allow everything at once", Ui.CYAN, Ui.DARK) { nav("setup"); allowAll() })
        permissionCard(allPerms())
    }

    private fun howPage() {
        topBar("How S.P.D works", true)
        val steps = if (isVictim()) listOf(
            "Watches" to "Long calls, payment apps, bank OTPs, screen sharing.",
            "Pauses" to "Stops you before paying during or after a risky call.",
            "Family decides" to "Guardians approve or block. Big payments need two fingerprints.",
            "Duress PIN" to "Looks off, stays on, alerts family."
        ) else listOf(
            "COERCION ALERT" to "A long call, a payment app and a bank OTP happened together. Call them straight away.",
            "Payment approval" to "Call them first. Block unless you are sure.",
            "Daily check-in" to "If it stops, call them.",
            "Screen sharing or remote control" to "A scammer may be watching their phone. Call them and tell them to hang up.",
            "DURESS PIN USED" to "Someone is forcing them. Call them, or 1930.",
            "S.P.D is being removed" to "Someone is taking protection off their phone. Check in with them."
        )
        steps.forEachIndexed { i, s ->
            val c = Ui.card(this)
            val r = Ui.row(this, 0)
            r.addView(Ui.avatar(this, "${i + 1}", if (i == 0) Ui.AMBER else Ui.CYAN))
            val t = Ui.col(this)
            t.addView(Ui.text(this, s.first, 15f, Ui.INK, true))
            t.addView(Ui.text(this, s.second, 13f, Ui.MUTED))
            r.addView(t)
            c.addView(r)
            Ui.tilt(c)
            add(c)
        }
    }

    // ------------------------------------------------------------------ permissions

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun notifAccess() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun smsPerm() = Perm("SMS",
        { SMS_PERMS.all { granted(it) } },
        { permReq.launch(SMS_PERMS.toTypedArray()) },
        SMS_PERMS)

    private fun callPerm() = Perm("Phone calls",
        { granted(Manifest.permission.CALL_PHONE) },
        { permReq.launch(arrayOf(Manifest.permission.CALL_PHONE)) },
        listOf(Manifest.permission.CALL_PHONE))

    private fun notifPerm() = Perm("Notifications",
        { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) },
        { if (Build.VERSION.SDK_INT >= 33) permReq.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) },
        if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())

    private fun overlayPerm(label: String) = Perm(label,
        { Settings.canDrawOverlays(this) },
        { open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) })

    @SuppressLint("BatteryLife")
    private fun batteryPerm() = Perm("Run in background",
        { (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName) },
        { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) })

    private fun victimPerms(): List<Perm> {
        val admin = ComponentName(this, AdminReceiver::class.java)
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return listOf(
            smsPerm(),
            Perm("Usage access", { hasUsageAccess() },
                { open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }),
            overlayPerm("Display over apps"),
            Perm("Notification access", { notifAccess() },
                { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }),
            callPerm(),
            Perm("Call log", { granted(Manifest.permission.READ_CALL_LOG) },
                { permReq.launch(arrayOf(Manifest.permission.READ_CALL_LOG)) }, listOf(Manifest.permission.READ_CALL_LOG)),
            notifPerm(),
            Perm("Tamper alarm", { dpm.isAdminActive(admin) }, {
                open(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Lets S.P.D warn your family before it can be uninstalled."))
            }),
            batteryPerm()
        )
    }

    private fun guardianPerms(): List<Perm> = listOf(
        smsPerm(), callPerm(), notifPerm(),
        overlayPerm("Display over apps"),
        batteryPerm()
    )

    private fun allPerms(): List<Perm> = if (isVictim()) victimPerms() else guardianPerms()

    /**
     * First-run setup: one button asks for everything. Android shows a single pop-up for all the normal
     * permissions together; the special accesses that Android only grants in Settings (usage access,
     * display over apps, notification access, tamper alarm, battery) then open one after another, and the
     * app comes back here after each.
     */
    private fun setupPage() {
        topBar("Give S.P.D what it needs", true)
        val perms = allPerms()
        val missing = perms.count { !it.granted() }
        val c = Ui.card(this, if (missing == 0) Ui.GREEN else Ui.CYAN)
        c.addView(Ui.text(this, if (missing == 0) "All set. You are ready." else "One tap to allow everything", 18f, if (missing == 0) Ui.GREEN else Ui.INK, true))
        c.addView(Ui.text(this, if (missing == 0) "Every permission is granted." else
            "Then switch S.P.D on in each screen that opens and press Back.", 13f, Ui.MUTED))
        c.addView(Ui.bar(this, (perms.size - missing).toFloat() / perms.size, if (missing == 0) Ui.GREEN else Ui.CYAN))
        perms.forEach { p ->
            c.addView(Ui.text(this, (if (p.granted()) "✓  " else "○  ") + p.label, 13f, if (p.granted()) Ui.GREEN else Ui.INK).apply {
                setPadding(0, Ui.dp(this@MainActivity, 6), 0, 0)
            })
        }
        if (missing > 0) c.addView(Ui.button(this, "Allow everything", Ui.CYAN, Ui.DARK) { allowAll() })
        add(c)
        add(Ui.button(this, if (missing == 0) "Continue" else "Later") { walking = false; nav("home") })
        if (missing > 0) add(Ui.text(this,
            "\"Restricted setting\"? Settings › Apps › S.P.D › ⋮ › Allow restricted settings.", 12f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0)
        })
    }

    private fun allowAll() {
        askedSpecial.clear()
        val runtime = allPerms().filter { !it.granted() }.flatMap { it.runtime }.distinct()
        if (runtime.isNotEmpty()) allReq.launch(runtime.toTypedArray())
        else { walking = true; nextSpecial() }
    }

    /** Opens the next special-access Settings screen that is still off, or finishes. Each is opened once per run. */
    private fun nextSpecial() {
        val next = allPerms().firstOrNull { !it.granted() && it.runtime.isEmpty() && it.label !in askedSpecial }
        if (next == null) {
            walking = false
            val left = allPerms().count { !it.granted() }
            toast(if (left == 0) "All permissions granted. S.P.D is ready." else "$left still off. You can allow them from Permissions at any time.")
            build(false)
            return
        }
        askedSpecial.add(next.label)
        next.request()
    }

    private fun permissionCard(perms: List<Perm>) {
        val missing = perms.count { !it.granted() }
        val card = Ui.card(this, if (missing == 0) Ui.GREEN else Ui.AMBER)
        card.addView(Ui.text(this, if (missing == 0) "All permissions granted" else "$missing still needed", 17f, Ui.INK, true))
        card.addView(Ui.bar(this, (perms.size - missing).toFloat() / perms.size, if (missing == 0) Ui.GREEN else Ui.AMBER))
        perms.forEach { p ->
            if (p.granted()) {
                card.addView(Ui.text(this, "✓  ${p.label}", 13f, Ui.GREEN).apply { setPadding(0, Ui.dp(this@MainActivity, 8), 0, 0) })
            } else {
                card.addView(Ui.button(this, "Allow: ${p.label}") { p.request() })
            }
        }
        add(card)
        add(Ui.text(this,
            "Xiaomi, Vivo, Oppo, Realme, OnePlus: also turn on Autostart for S.P.D.", 12f, Ui.AMBER).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, 0)
        })
        if (missing > 0) add(Ui.text(this,
            "\"Restricted setting\"? Settings › Apps › S.P.D › ⋮ › Allow restricted settings.", 12f, Ui.MUTED))
    }

    @Suppress("DEPRECATION")
    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { toast("Open Settings and allow this for S.P.D") }
    }

    // ------------------------------------------------------------------ actions

    private fun call(number: String) {
        val action = if (granted(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        open(Intent(action, Uri.parse("tel:$number")))
    }

    private fun testSms() {
        when {
            Prefs.activeGuardians(this).isEmpty() -> { toast("Add a guardian first"); nav("guardians") }
            !granted(Manifest.permission.SEND_SMS) -> toast("Allow SMS first")
            else -> { Messenger.toGuardians(this, "TEST"); toast("Test SMS sent") }
        }
    }

    /** One-tap help: texts every guardian and calls the first one. */
    private fun sos() {
        val gs = Prefs.activeGuardians(this)
        if (gs.isEmpty()) { toast("Add a guardian first"); return }
        AlertDialog.Builder(this).setTitle("Alert your family now?")
            .setMessage("S.P.D will text your guardians and call ${gs[0].name}.")
            .setPositiveButton("Yes, alert them") { _, _ ->
                if (granted(Manifest.permission.SEND_SMS)) Messenger.toGuardians(this, "SOS")
                call(gs[0].phone)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun turnOn() {
        if (Prefs.guardians(this).isEmpty()) toast("Tip: add a guardian so someone is alerted")
        Prefs.setEnabled(this, true)
        Prefs.setFakeOff(this, false)
        MonitorService.start(this)
        build(true)
    }

    private fun pinDialog() {
        askPin("Enter your PIN to turn off protection") { r ->
            when (r) {
                1 -> {
                    Prefs.setEnabled(this, false)
                    MonitorService.stop(this)
                    Messenger.toGuardians(this, "DISABLED")
                    build(true)
                }
                2 -> duressOff()
                else -> toast("Wrong PIN")
            }
        }
    }

    /** Looks switched off to whoever is watching. Keeps protecting and alerts the family. */
    private fun duressOff() {
        Prefs.setFakeOff(this, true)
        Messenger.toGuardians(this, "DURESS")
        MonitorService.start(this) // refreshes the notification to a neutral one
        nav("home")
    }

    private fun askPin(title: String, onResult: (Int) -> Unit) {
        val e = Ui.edit(this, "4-digit PIN", Ui.PIN_INPUT)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 20), 0)
            addView(e)
        }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ ->
                // Same persistent lockout as the lock screen, so the PIN cannot be guessed here instead.
                val r = Prefs.tryPin(this, e.text.toString())
                if (r == Prefs.PIN_LOCKED) toast("Too many wrong tries. Wait ${Prefs.pinLockLeftMs(this) / 1000 + 1} seconds.")
                else onResult(r)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun setPinsDialog() {
        val real = Ui.edit(this, "New PIN (4 digits)", Ui.PIN_INPUT)
        val duress = Ui.edit(this, "New duress PIN (4 digits, different)", Ui.PIN_INPUT)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 20), 0)
            addView(real); addView(duress)
        }
        AlertDialog.Builder(this).setTitle("Set your PINs").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val a = real.text.toString(); val b = duress.text.toString()
                if (Pins.setupProblem(a, b, victim = true) != null) toast("Use two different 4-digit PINs")
                else { Prefs.setPins(this, a, b); toast("PINs saved") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addGuardianDialog() {
        if (!granted(Manifest.permission.SEND_SMS)) { toast("Allow SMS first, so S.P.D can text your guardian"); nav("perms"); return }
        val n = Ui.edit(this, "Guardian's name, e.g. Rahul")
        val ph = Ui.edit(this, "Guardian's 10-digit mobile number", Ui.PHONE_INPUT)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 20), 0)
            addView(n); addView(ph)
        }
        AlertDialog.Builder(this).setTitle("Add a guardian").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val number = Phone.norm(ph.text.toString())
                when {
                    n.text.isBlank() || number.length != 10 -> toast("Enter a name and a 10-digit number")
                    number == Prefs.phone(this) -> toast("That is your own number")
                    else -> {
                        val g = Prefs.addGuardian(this, n.text.toString(), number)
                        Messenger.invite(this, g)
                        val wait = if (Prefs.demo(this)) "1 minute (demo mode)" else "24 hours"
                        toast("${g.name} was sent an invite. They must reply JOIN, and start after $wait.")
                        build(true)
                    }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun removeGuardianDialog(g: Guardian) {
        askPin("Enter your PIN to remove ${g.name}") { r ->
            when (r) {
                1 -> {
                    if (Messenger.requestChange(this, Prefs.CHANGE_REMOVE, g)) {
                        toast("Your guardian was asked to approve removing ${g.name}. It happens when they reply YES.")
                    } else {
                        // No active guardian to ask (for example, only invited ones): the PIN is enough.
                        Messenger.applyChange(this, Prefs.CHANGE_REMOVE, g.phone)
                        toast("${g.name} removed")
                    }
                    build(true)
                }
                2 -> duressOff()
                else -> toast("Wrong PIN")
            }
        }
    }

    private fun resetWithPin() {
        askPin("Enter your PIN to reset") { r ->
            when (r) {
                1 -> requestReset()
                2 -> duressOff()
                else -> toast("Wrong PIN")
            }
        }
    }

    /** A reset switches protection off, so an active guardian must say YES first. */
    private fun requestReset() {
        if (isVictim() && Messenger.requestChange(this, Prefs.CHANGE_RESET, null)) {
            toast("Your guardians were asked to approve the reset. It happens when one replies YES.")
            return
        }
        if (isVictim() && granted(Manifest.permission.SEND_SMS)) Messenger.toGuardians(this, "RESET")
        resetAll()
    }

    private fun resetAll() {
        MonitorService.stop(this)
        Prefs.resetAll(this)
        unlocked = false
        pin = ""
        suRole = Prefs.ROLE_VICTIM
        nav("welcome")
    }

    private fun startPairing(g: Guardian) {
        pairingPhone = g.phone
        scanQr.launch(ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Scan the QR code on ${g.name}'s phone")
            .setBeepEnabled(false)
            .setOrientationLocked(false))
    }

    /** Checks the scanned card belongs to this guardian, shows the safety code, and saves the key once both people agree. */
    private fun onPairingScanned(text: String) {
        val g = Prefs.guardianByPhone(this, pairingPhone) ?: return
        val card = when (val r = Pairing.decode(text)) {
            is Pairing.Result.Ok -> r.card
            Pairing.Result.NotSpd -> { toast("That is not an S.P.D pairing code. Never scan codes someone sends you."); return }
            Pairing.Result.BadKey, Pairing.Result.BadPhone -> { toast("That pairing code is damaged. Ask ${g.name} to show it again."); return }
        }
        if (!Pairing.matches(card, g.phone)) {
            toast("That code is for ${card.phone}, not ${g.name} (${g.phone}). Pairing refused.")
            return
        }
        val code = Pairing.safetyCode(card.publicKey)
        val rekey = Pairing.rekeyResetsWait(g.publicKey, card.publicKey, g.everPaired)
        AlertDialog.Builder(this).setTitle("Pair with ${g.name}?")
            .setMessage("Safety code: $code\n\nCheck that ${g.name}'s phone shows the same code." +
                if (rekey) "\n\nThis replaces ${g.name}'s old key, so they wait 24 hours again before they can approve." else "")
            .setPositiveButton("Codes match, pair") { _, _ ->
                askPin("Enter your PIN to pair ${g.name}") { r ->
                    when (r) {
                        1 -> {
                            Prefs.pairGuardian(this, g.phone, card.publicKey)
                            EvidenceLog.add(this, "PAIRED", "${g.name} paired in person, safety code $code" + if (rekey) ", replacing an old key" else "")
                            Messenger.sms(this, g.phone, Messenger.text(this, "PAIRED", target = code))
                            if (rekey) Messenger.toGuardians(this, "NEW_GUARDIAN", target = "${g.name} (${g.phone}) with a new phone")
                            toast("${g.name} is paired")
                            build(false)
                        }
                        2 -> duressOff()
                        else -> toast("Wrong PIN")
                    }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun unpairDialog(g: Guardian) {
        askPin("Enter your PIN to unpair ${g.name}'s phone") { r ->
            when (r) {
                1 -> {
                    Prefs.unpairGuardian(this, g.phone)
                    EvidenceLog.add(this, "UNPAIRED", "${g.name}'s phone key was removed")
                    toast("${g.name}'s old phone can no longer approve. Pair their new phone in person.")
                    build(false)
                }
                2 -> duressOff()
                else -> toast("Wrong PIN")
            }
        }
    }

    // ------------------------------------------------------------------ Phase 2

    private fun keyNote(g: Guardian): String {
        val t = Prefs.now(this)
        return when (val st = KeyLife.state(g.publicKey, g.pairedAt, t)) {
            KeyLife.State.NONE -> if (g.keyExpired) "\n${KeyLife.label(KeyLife.State.EXPIRED, 0)}" else "\nNot paired: SMS approvals for small payments only"
            else -> "\nPaired · safety code ${Pairing.safetyCode(g.publicKey)} · ${KeyLife.label(st, KeyLife.daysToExpiry(g.pairedAt, t))}"
        }
    }

    private fun phoneCheckTile(): View {
        DeviceCheck.maybeRun(this)
        val lvl = Prefs.integrityLevel(this)
        val sub = when (lvl) { null -> "Not checked yet"; Integrity.Level.OK -> "Safe"; Integrity.Level.WARN -> "Check"; Integrity.Level.BAD -> "Unsafe: strict mode" }
        val color = when (lvl) { Integrity.Level.BAD -> Ui.RED; Integrity.Level.WARN, null -> Ui.AMBER; else -> Ui.GREEN }
        return Ui.tile(this, R.drawable.ic_check, "Phone check", sub, color) { nav("check") }
    }

    /** Is this phone safe to trust (not rooted, not modified, not debugged), and the state of every guardian key. */
    private fun phoneCheckPage() {
        topBar("Phone check", true)
        val v = DeviceCheck.run(this)
        val color = when (v.level) { Integrity.Level.OK -> Ui.GREEN; Integrity.Level.WARN -> Ui.AMBER; Integrity.Level.BAD -> Ui.RED }
        val c = Ui.card(this, color)
        c.addView(Ui.text(this, when (v.level) {
            Integrity.Level.OK -> "Phone is safe"
            Integrity.Level.WARN -> "Phone needs a look"
            Integrity.Level.BAD -> "Phone is not safe"
        }, 19f, color, true))
        v.reasons.forEach { c.addView(Ui.text(this, "•  $it", 14f, Ui.INK)) }
        c.addView(Ui.text(this, if (v.level == Integrity.Level.BAD) "Only fingerprint approvals from paired guardians count. Your family was told."
            else "Root, modified app, debugging, key hardware.", 13f, Ui.MUTED))
        add(c)
        add(Ui.button(this, "Check again") { build(false) })
        val gs = Prefs.guardians(this)
        if (gs.isNotEmpty()) {
            val k = Ui.card(this)
            k.addView(Ui.text(this, "Guardian keys", 17f, Ui.INK, true))
            gs.forEach { g -> k.addView(Ui.text(this, g.name + keyNote(g).replace("\n", " · "), 13f, Ui.MUTED)) }
            k.addView(Ui.text(this, "Keys renew yearly. A lost phone: the guardian texts LOST.", 12f, Ui.MUTED))
            add(k)
        }
    }

    /** The person says they already paid: open a case now, ask the bank to hold, prepare the 1930 report. */
    private fun reportScamDialog() {
        val amount = Ui.edit(this, "How much? e.g. 50000", android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val payee = Ui.edit(this, "To whom? UPI ID or name")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 20), 0)
            addView(Ui.text(this@MainActivity, "Leave blank if you are not sure.", 13f, Ui.MUTED))
            addView(amount); addView(payee)
        }
        AlertDialog.Builder(this).setTitle("I paid a scammer").setView(box)
            .setPositiveButton("Get help") { _, _ ->
                val paise = Money.parse(amount.text.toString()) ?: 0L
                // nosemgrep: spd-wall-clock-security-timer -- only makes the case key unique, not a timer
                val k = Partners.escalate(this, Cases.USER, "USER-${System.currentTimeMillis()}", paise, payee.text.toString(), "")
                toast(when {
                    k?.demo == true -> "Demo only: nothing was sent. In a real case, call your bank and 1930."
                    k?.held == true -> "Bank confirmed a hold · ${k.holdRef}. Now call 1930."
                    else -> "Call your bank and 1930 now."
                })
                build(false)
                open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930")))
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun whenText(at: Long) = android.text.format.DateUtils.formatDateTime(this, at,
        android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)

    /** What actually reached S.P.D from a guardian who has not joined, so a missing reply can be told apart from a wrong one. */
    private fun lastFromText(g: Guardian): String {
        val last = Prefs.diag(this).fromGuardian[g.phone] ?: return "No SMS from this number has reached S.P.D yet."
        return "Last SMS from them, ${whenText(last.first)}: \u201c${last.second}\u201d"
    }

    /** Whether the phone passes SMS to S.P.D at all, and whether the inbox can be checked. */
    private fun smsHealthText(): String {
        val d = Prefs.diag(this)
        val live = if (d.anySmsAt > 0) "S.P.D last got an SMS ${whenText(d.anySmsAt)}." else "The phone has not passed any SMS to S.P.D yet (check Autostart)."
        val inbox = when {
            !SMS_PERMS.all { granted(it) } || !d.inboxReadable -> " Inbox: not allowed."
            d.inboxAt > 0 -> " Inbox checked ${whenText(d.inboxAt)}."
            else -> ""
        }
        return live + inbox
    }

    /** Looks for the guardian's reply in the SMS inbox at once, and says what to do if it is not there. */
    private fun checkJoin(g: Guardian) {
        if (!SMS_PERMS.all { granted(it) }) { permReq.launch(SMS_PERMS.toTypedArray()); return }
        if (JoinSweep.run(this).isNotEmpty()) { toast("${g.name} agreed ✓"); build(true); return }
        AlertDialog.Builder(this).setTitle("No reply from ${g.name} yet")
            .setMessage("Ask them to send a normal SMS (not chat or WhatsApp) to your number:\n\nJOIN ${g.joinCode}\n\nIf they replied in chat or WhatsApp, tap \"Type the code they sent\".")
            .setPositiveButton("OK", null).show()
    }

    /**
     * For a reply S.P.D cannot see: Google Messages "chat" (RCS) and WhatsApp replies never reach SMS apps.
     * The person types the 6-digit code the guardian sent back. The 24-hour wait still applies.
     */
    private fun typeJoinCode(g: Guardian) {
        val code = Ui.edit(this, "6-digit code", android.text.InputType.TYPE_CLASS_NUMBER)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 20), 0)
            addView(code)
        }
        AlertDialog.Builder(this).setTitle("Code from ${g.name}").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val typed = code.text.toString().filter { it.isDigit() }
                if (Messenger.acceptJoinCode(this, g.phone, typed, "code typed in by the person")) {
                    toast("${g.name} agreed ✓"); build(true)
                } else toast("That code does not match. Check their reply, or resend the invite.")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
