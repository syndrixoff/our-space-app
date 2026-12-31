package app.pocketcalc

import app.pocketcalc.ui.theme.PlaceholderHome
import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import app.pocketcalc.ui.theme.AppTheme
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.media.MediaCache
import app.pocketcalc.media.PeekAlert
import app.pocketcalc.media.VoicePlayer
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.ui.Tab
import app.pocketcalc.ui.Home
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.AnimatedContent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import app.pocketcalc.background.Alerts
import app.pocketcalc.call.CallState
import app.pocketcalc.call.Calls
import app.pocketcalc.chat.LiveSignals
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.pocketcalc.data.Backup
import app.pocketcalc.data.Finger
import app.pocketcalc.data.Erase
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.DeviceStores
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.LockAfter
import app.pocketcalc.disguise.PutDownLock
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.data.WrongCodes
import app.pocketcalc.disguise.calculator.CalculatorScreen
import app.pocketcalc.disguise.notes.NotesScreen
import app.pocketcalc.disguise.satella.SatellaScreen
import app.pocketcalc.importing.ImportScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.pocketcalc.activation.Activation
import app.pocketcalc.ui.ActivationScreen
import app.pocketcalc.ui.ChangeCodeScreen
import app.pocketcalc.ui.ChangePassphraseScreen
import app.pocketcalc.ui.EraseScreen
import app.pocketcalc.ui.MoveAwayScreen
import app.pocketcalc.ui.MovedScreen
import app.pocketcalc.move.Moving
import app.pocketcalc.ui.PanicCodeScreen
import app.pocketcalc.ui.CallScreen
import app.pocketcalc.ui.ChatScreen
import app.pocketcalc.ui.AppGate
import app.pocketcalc.ui.Remembering
import app.pocketcalc.mind.Indexing
import app.pocketcalc.ui.LocalAppGate
import app.pocketcalc.ui.MapScreen
import app.pocketcalc.ui.PetScreen
import app.pocketcalc.ui.TalkScreen
import app.pocketcalc.ui.UsScreen
import app.pocketcalc.ui.CreatePassphraseScreen
import app.pocketcalc.ui.SettingsScreen
import app.pocketcalc.ui.SetupScreen
import app.pocketcalc.ui.SkySetupScreen
import app.pocketcalc.ui.UnlockScreen
import app.pocketcalc.ui.pairing.PairingScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

/** Every full screen the app can show; changes between them are animated. */
private enum class Screen { SETUP, COVER, UNLOCK, CHECKING, ACTIVATE, CALL, SKY, PAIRING, PASSPHRASE, CODE, PANIC, ERASE, MOVE, MOVED, IMPORT, SETTINGS, HOME }

class MainActivity : ComponentActivity() {
    private lateinit var secretCode: SecretCode
    private lateinit var panicCode: SecretCode
    private val wrongCodes get() = WrongCodesHolder.codes
    private var codeIsSet by mutableStateOf(false)
    // Setup was asked for at the calculator, with SecretCode.START.
    private var settingUp by mutableStateOf(false)
    private var unlocked by mutableStateOf(false)
    private var disguise by mutableStateOf(Disguise.CALCULATOR)
    private var pendingDisguise: Disguise? = null
    private var showingSettings by mutableStateOf(false)
    // Which of the home tabs (chat, us, pet, map) is showing.
    private var tab by mutableStateOf(Tab.CHAT)
    private var talking by mutableStateOf(false)
    // Choosing where the bunny sleeps in the solar system disguise.
    private var settingUpSky by mutableStateOf(false)
    private var importingChats by mutableStateOf(false)
    private var changingCode by mutableStateOf(false)
    private var changingPassphrase by mutableStateOf(false)
    private var choosingPanic by mutableStateOf(false)
    private var askingErase by mutableStateOf(false)
    private var movingAway by mutableStateOf(false)
    // Everything was erased: when the app is left its process ends too, and with it whatever is still in memory.
    private var erased = false
    // null = not pairing; false = full pairing; true = only the safety-number check.
    private var pairing by mutableStateOf<Boolean?>(null)
    // Mirrors Session for Compose: whether the vault's key is in memory (Quick Lock) or not (Full Lock).
    private var vaultOpen by mutableStateOf(false)
    // Whether this download still has to be activated (inside the space only); null until it's been looked up.
    private var needsActivation by mutableStateOf(if (Activation.current.enabled) null else false)
    // Bumped after an import so the chat reloads its messages.
    private var chatVersion by mutableIntStateOf(0)
    // When the system file picker was opened, or 0. While it's showing, our activity is stopped.
    private var pickerOpenedAt = 0L
    private val gate = AppGate(::isSecretCode, ::holdForPicker, { pickerOpenedAt = 0L }) { right ->
        PeekAlert.tried(this, right)
        // Photos of anyone who tried while the vault was locked can go now.
        if (right) PeekAlert.flush(this)
    }
    // Put down on a table: back to the cover. Not on the cover itself, nor while pairing, or during a call or a voice message.
    private val putDown = PutDownLock(
        this,
        busy = {
            !unlocked || !vaultOpen || pickerOpenedAt != 0L || Calls.state.value != CallState.Idle ||
                VoiceRecorder.active || VoicePlayer.playing.value != null || Backup.running || Moving.now ||
                pairing != null
        },
        slow = { !hasWindowFocus() || ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true },
        onPutDown = ::lock,
    )
    private var alertsOn by mutableStateOf(false)
    private var runsInBackground by mutableStateOf(false)
    private var liveShared by mutableStateOf(true)

    // System dialogs don't always stop this activity, so clear the picker grace when they return.
    private val alertsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        pickerOpenedAt = 0L
        refreshBackgroundState()
        askToRunInBackground()
    }
    private val backgroundExemption = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pickerOpenedAt = 0L
        refreshBackgroundState()
    }
    private var afterMicrophone: (() -> Unit)? = null
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pickerOpenedAt = 0L
        val next = afterMicrophone
        afterMicrophone = null
        if (granted) next?.invoke()
    }

    /** Calls need the microphone: asked the first time you call or answer. */
    private fun withMicrophone(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return action()
        afterMicrophone = action
        holdForPicker()
        microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Draw behind the status and navigation bars on every Android version, as Android 15+ does anyway, so the
        // screens can pad around them themselves. Otherwise some phones' three-button bar covers the bottom bar.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // Nothing on any screen goes to a password manager.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // Taps through another app's window lying over this one don't count (newer Androids see to that themselves).
        window.decorView.filterTouchesWhenObscured = true
        // No screenshots, no screen recording, and a blank thumbnail in Recents.
        if (!BuildConfig.ALLOW_SCREENSHOTS) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        }

        Looks.load(this)
        app.pocketcalc.chat.ChatOptions.load(this)
        secretCode = DeviceStores.secretCode(this)
        panicCode = DeviceStores.panicCode(this)
        disguise = Disguise.current(this)
        if (Erase.unfinished(this)) erase() else codeIsSet = secretCode.isSet
        Session.isRetired(this)
        vaultOpen = Session.isUnlocked
        updateRecentsTitle()
        show()
    }

    private fun show() {
        setContent {
            AppTheme {
                val call by Calls.state.collectAsState()
                // This phone handed everything to a new one.
                val retired by Session.retired.collectAsState()
                // Looked up again whenever pairing opens or closes: unpairing a phone from before activation needs it.
                LaunchedEffect(unlocked, vaultOpen, pairing) {
                    if (unlocked && vaultOpen && Activation.current.enabled) {
                        needsActivation = withContext(Dispatchers.IO) { runCatching { Session.messenger(this@MainActivity).needsActivation() }.getOrDefault(false) }
                    }
                }
                val screen = when {
                    // A new install, or one that was erased, is only its cover, until someone who knows how starts the setup.
                    !codeIsSet -> if (settingUp) Screen.SETUP else Screen.COVER
                    !unlocked -> Screen.COVER
                    // After a restart or Full Lock: the passphrase (or, on phones from before it existed, a new one).
                    !vaultOpen -> Screen.UNLOCK
                    retired -> Screen.MOVED
                    needsActivation == null -> Screen.CHECKING
                    needsActivation == true -> Screen.ACTIVATE
                    // A call shows only once the app is unlocked; until then the disguised ring is all there is.
                    call != CallState.Idle -> Screen.CALL
                    settingUpSky -> Screen.SKY
                    pairing != null -> Screen.PAIRING
                    changingPassphrase -> Screen.PASSPHRASE
                    changingCode -> Screen.CODE
                    choosingPanic -> Screen.PANIC
                    askingErase -> Screen.ERASE
                    movingAway -> Screen.MOVE
                    importingChats -> Screen.IMPORT
                    showingSettings -> Screen.SETTINGS
                    else -> Screen.HOME
                }
                // The app was opened: Mochi may go through what's new in the chat, once.
                LaunchedEffect(unlocked, vaultOpen) { if (unlocked && vaultOpen) Indexing.ask() else Indexing.done() }
                // A download of her models that was cut off carries on.
                LaunchedEffect(unlocked, vaultOpen) { if (unlocked && vaultOpen) withContext(Dispatchers.IO) { app.pocketcalc.pet.BrainDownload.refresh(applicationContext) } }
                if (screen == Screen.HOME || screen == Screen.SETTINGS) Remembering()
                // Dark clock and battery on a light look; the covers are always dark.
                val paperBehind = Palette.light && screen != Screen.COVER
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).run {
                        isAppearanceLightStatusBars = paperBehind
                        isAppearanceLightNavigationBars = paperBehind
                    }
                }
                // Saving a photo or a backup out of the vault asks for the cover's code, counted like a try at the cover.
                CompositionLocalProvider(LocalAppGate provides gate) {
                    // Screens fade through with a slight zoom. The disguise appears instantly, as any app's first screen does.
                    AnimatedContent(
                        targetState = screen,
                        transitionSpec = {
                            if (targetState == Screen.COVER || initialState == Screen.COVER && targetState == Screen.SETUP) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                (fadeIn(tween(150)) + scaleIn(tween(200), initialScale = 0.97f)) togetherWith
                                    (fadeOut(tween(90)) + scaleOut(tween(150), targetScale = 1.01f))
                            }
                        },
                        label = "screens",
                    ) { shown ->
                        when (shown) {
                            Screen.SETUP -> SetupScreen(onFinished = { code, choice ->
                                lifecycleScope.launch {
                                    withContext(Dispatchers.Default) { secretCode.set(code) }
                                    codeIsSet = true
                                    settingUp = false
                                    vaultOpen = Session.isUnlocked
                                    if (choice != disguise) changeDisguise(choice)
                                }
                            })
                            // One call for each, whether a code is set or not: an erase must not make the cover start over in front of anyone.
                            Screen.COVER -> when (disguise) {
                                Disguise.CALCULATOR -> CalculatorScreen(isSecretCode = ::isSecretCode, onSecretCode = ::codeWasRight)
                                Disguise.NOTES -> NotesScreen(isSecretCode = ::isSecretCode, onSecretCode = ::codeWasRight)
                                Disguise.SATELLA -> SatellaScreen(isSecretCode = ::isSecretCode, onSecretCode = ::codeWasRight)
                            }
                            Screen.UNLOCK -> if (remember { Session.vaultExists(this@MainActivity) }) {
                                UnlockScreen(onUnlocked = { vaultOpen = true })
                            } else {
                                CreatePassphraseScreen(migrating = true, onCreated = { vaultOpen = true })
                            }
                            Screen.CHECKING -> PlaceholderHome()
                            Screen.ACTIVATE -> ActivationScreen(onDone = { needsActivation = false }, onLock = ::lock)
                            Screen.CALL -> CallScreen(call, onAccept = { withMicrophone { Calls.accept() } })
                            Screen.SKY -> SkySetupScreen(onDone = { settingUpSky = false }, onBack = { settingUpSky = false })
                            Screen.PAIRING -> PairingScreen(startAtSafetyNumber = pairing == true, onDone = {
                                pairing = null
                                chatVersion++
                            }, beforeShare = ::holdForPicker)
                            Screen.PASSPHRASE -> ChangePassphraseScreen(
                                onChanged = { changingPassphrase = false },
                                onBack = { changingPassphrase = false },
                            )
                            Screen.CODE -> ChangeCodeScreen(
                                secretCode = secretCode,
                                panicCode = panicCode,
                                onChanged = { changingCode = false },
                                onTooManyTries = ::lock,
                                onBack = { changingCode = false },
                            )
                            Screen.PANIC -> PanicCodeScreen(secretCode, panicCode, onDone = { choosingPanic = false }, onTooManyTries = ::lock, onBack = { choosingPanic = false })
                            Screen.ERASE -> EraseScreen(onErase = ::erase, onBack = { askingErase = false })
                            Screen.MOVE -> MoveAwayScreen(onBack = { movingAway = false })
                            Screen.MOVED -> MovedScreen(onErase = ::erase, onKeep = {
                                Session.unretire(this@MainActivity)
                                movingAway = false
                            })
                            Screen.IMPORT -> ImportScreen(
                                beforePicker = ::holdForPicker,
                                onDone = {
                                    importingChats = false
                                    showingSettings = false
                                    chatVersion++
                                },
                            )
                            Screen.SETTINGS -> SettingsScreen(
                                disguise = disguise,
                                onDisguiseChange = { choice ->
                                    changeDisguise(choice)
                                    // Never leave the owner with a bunny they were not shown.
                                    if (choice == Disguise.SATELLA) settingUpSky = true
                                },
                                onSetUpSky = { settingUpSky = true },
                                onImportChats = { importingChats = true },
                                // The chat reloads with the restored history.
                                onRestored = { chatVersion++ },
                                onChangeCode = { changingCode = true },
                                onChangePassphrase = { changingPassphrase = true },
                                panicSet = panicCode.isSet,
                                onPanicCode = { choosingPanic = true },
                                onSafetyNumber = { pairing = true },
                                onErase = { askingErase = true },
                                onMove = { movingAway = true },
                                onLock = ::lock,
                                onLockFully = ::lockFully,
                                alertsOn = alertsOn,
                                onAlerts = ::openAlertSettings,
                                runsInBackground = runsInBackground,
                                onAllowBackground = ::askToRunInBackground,
                                liveShared = liveShared,
                                onPutDownLock = putDown::turn,
                                onPutDownAfter = putDown::waitAsChosen,
                                onLiveShared = { on ->
                                    LiveSignals.set(this@MainActivity, on)
                                    liveShared = on
                                },
                                onRequestAccepted = { pairing = true },
                                onBack = { showingSettings = false },
                            )
                            Screen.HOME -> Home(tab, onTab = { tab = it; talking = false }) { page ->
                                when (page) {
                                    Tab.CHAT -> key(chatVersion) {
                                        ChatScreen(
                                            name = getString(R.string.space_name),
                                            onOpenSettings = { showingSettings = true },
                                            onPair = { safetyNumberOnly -> pairing = safetyNumberOnly },
                                            onPartnerVerified = ::askForAlertsOnce,
                                            onOpenMap = { tab = Tab.MAP },
                                            onOpenPet = { tab = Tab.PET },
                                            onCall = { withMicrophone { Calls.start(this@MainActivity) } },
                                            withMicrophone = ::withMicrophone,
                                            beforePicker = ::holdForPicker,
                                            afterPicker = { pickerOpenedAt = 0L },
                                        )
                                    }
                                    Tab.US -> UsScreen(onBack = { tab = Tab.CHAT }, onSettings = { showingSettings = true })
                                    Tab.PET -> if (talking) TalkScreen(::withMicrophone, onBack = { talking = false })
                                    else PetScreen(onBack = { tab = Tab.CHAT }, onSettings = { showingSettings = true }, onTalk = { talking = true })
                                    Tab.MAP -> MapScreen(
                                        onBack = { tab = Tab.CHAT },
                                        onSettings = { showingSettings = true },
                                        beforeDialog = ::holdForPicker,
                                        afterDialog = { pickerOpenedAt = 0L },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun lock() {
        // Decrypted photos and voice messages leave memory with the screen that showed them.
        MediaCache.clear()
        app.pocketcalc.mind.Speech.stop()
        // So does what the pet knows about you; it's read from the vault again after unlock.
        Session.dropPet()
        unlocked = false
        showingSettings = false
        tab = Tab.CHAT
        settingUpSky = false
        importingChats = false
        changingCode = false
        changingPassphrase = false
        choosingPanic = false
        askingErase = false
        movingAway = false
        pairing = null
    }

    /** The cover's code was right: into the space, or before there is one, into the setup. */
    private fun codeWasRight() {
        if (codeIsSet) unlocked = true else {
            // A new start: its process has something to keep again.
            erased = false
            settingUp = true
        }
    }

    /**
     * Back to the cover, and everything behind it goes. The cover stays as it is on the screen, with nothing to show that
     * anything happened.
     */
    private fun erase() {
        lock()
        vaultOpen = false
        codeIsSet = false
        settingUp = false
        pendingDisguise = null
        lifecycleScope.launch(Dispatchers.Main.immediate) {
            Erase.everything(applicationContext)
            erased = true
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) endProcess()
        }
    }

    private fun endProcess() = android.os.Process.killProcess(android.os.Process.myPid())

    /**
     * Checks a code typed at the cover. Too many wrong ones while the vault is open in memory lock it fully (see
     * [WrongCodes]): the cover goes on working, and the passphrase is needed after the next right code.
     *
     * The phone's security chip does the checking, so not on the main thread: when other apps keep the chip busy it can
     * take long, and a calculator that hangs gives itself away. A try always counts, even if whoever typed it moved on;
     * but a late yes opens nothing once the app has been left.
     */
    private suspend fun isSecretCode(code: String): Boolean = withContext(NonCancellable) {
        // Nothing set up: only the code from the guide does something, and not while an erase is still at work.
        if (!codeIsSet) return@withContext code == SecretCode.START && !Erase.running.value
        val (right, panic) = withContext(Dispatchers.Default) {
            // Both are always worked out, so how long it takes tells nothing.
            val right = runCatching { secretCode.matches(code) }.getOrDefault(false)
            right to runCatching { panicCode.matches(code) }.getOrDefault(false)
        }
        if (panic && !right) {
            // To whoever is watching, a number like any other: no photo, no count of wrong tries.
            erase()
            return@withContext false
        }
        PeekAlert.tried(this@MainActivity, right)
        if (wrongCodes.record(right)) {
            Finger.pause(this@MainActivity)
            if (Session.isUnlocked) lockFully()
        }
        right && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    private fun lockFully() {
        lock()
        Session.lockFully(this)
        vaultOpen = false
    }

    private fun changeDisguise(choice: Disguise) {
        // Applied in onStop: Android closes the app the moment the icon it was opened from is switched off.
        pendingDisguise = choice
        disguise = choice
        updateRecentsTitle()
    }

    private fun holdForPicker() {
        pickerOpenedAt = SystemClock.elapsedRealtime()
    }

    /** Once, after pairing: the disguised alerts, then permission to keep receiving in deep sleep. */
    private fun askForAlertsOnce() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(ASKED_BACKGROUND, false)) return
        prefs.edit().putBoolean(ASKED_BACKGROUND, true).apply()
        if (Build.VERSION.SDK_INT >= 33 && !Alerts.allowed(this)) {
            holdForPicker()
            alertsPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askToRunInBackground()
        }
    }

    // Asking for this is exactly what a messenger without push servers needs: Tor must stay reachable in deep sleep.
    @SuppressLint("BatteryLife")
    private fun askToRunInBackground() {
        if (runsInBackground) return
        holdForPicker()
        runCatching { backgroundExemption.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            .onFailure { pickerOpenedAt = 0L }
    }

    private fun openAlertSettings() {
        holdForPicker()
        runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
            .onFailure { pickerOpenedAt = 0L }
    }

    private fun refreshBackgroundState() {
        liveShared = LiveSignals.enabled(this)
        alertsOn = Alerts.allowed(this)
        runsInBackground = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    override fun onResume() {
        super.onResume()
        putDown.start()
    }

    override fun onPause() {
        putDown.stop()
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        putDown.touched()
        return super.dispatchTouchEvent(event)
    }

    override fun onStart() {
        super.onStart()
        refreshBackgroundState()
        // Back from the picker: stay open only after a reasonably quick round trip.
        if (pickerOpenedAt != 0L && SystemClock.elapsedRealtime() - pickerOpenedAt > PICKER_GRACE_MILLIS) lock()
        pickerOpenedAt = 0L
        window.decorView.removeCallbacks(lockLater)
        // The timer sleeps with the phone, so the clock has the last word.
        if (LockAfter.of(this).over(screenOffAt, SystemClock.elapsedRealtime())) lock()
        screenOffAt = 0L
        if (emptied) {
            emptied = false
            show()
        }
    }

    // What was open is gone (onStop); the cover is drawn when the app comes back.
    private var emptied = false
    // When the screen went off with the space open, or 0. It may stay open a while (LockAfter).
    private var screenOffAt = 0L
    private val lockLater = Runnable { lock() }

    /**
     * Leaving the app for any reason drops back to the cover, except into a picker we opened. If only the screen went off,
     * it may stay unlocked for as long as was chosen (LockAfter); what was on the screen is taken down all the same.
     *
     * Android stops drawing before this runs, so just saying "locked" would leave the private screen in place, unseen
     * but alive, until the app is next opened: still "online", still marking messages seen, a recording still running.
     * So it's taken down here and now. The cover, which hides nothing, stays as it was.
     */
    override fun onStop() {
        super.onStop()
        if (pickerOpenedAt == 0L) {
            val inside = unlocked
            val grace = LockAfter.of(this).millis
            if (inside && grace > 0 && !getSystemService(PowerManager::class.java).isInteractive) {
                screenOffAt = SystemClock.elapsedRealtime()
                MediaCache.clear()
                app.pocketcalc.mind.Speech.stop()
                window.decorView.postDelayed(lockLater, grace)
            } else {
                lock()
            }
            if (inside) {
                setContentView(View(this))
                emptied = true
            }
            pendingDisguise?.let { Disguise.switchTo(this, it) }
            pendingDisguise = null
            if (erased) endProcess()
        }
    }

    @Suppress("DEPRECATION")
    private fun updateRecentsTitle() {
        setTaskDescription(ActivityManager.TaskDescription(getString(disguise.label)))
    }

    companion object {
        private const val PICKER_GRACE_MILLIS = 120_000L
        private const val PREFS = "settings"
        private const val ASKED_BACKGROUND = "ab"
    }
}

/** Wrong cover codes, counted for the whole process (the activity may be recreated in between). */
private object WrongCodesHolder {
    val codes = WrongCodes()
}
