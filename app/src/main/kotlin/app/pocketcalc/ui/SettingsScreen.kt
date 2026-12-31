package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import app.pocketcalc.ui.theme.PageColumn
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.collectAsState
import androidx.core.graphics.drawable.toBitmap
import app.pocketcalc.disguise.DayPart
import app.pocketcalc.disguise.Hints
import app.pocketcalc.mind.Finder
import app.pocketcalc.mind.Indexing
import java.time.LocalTime
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.BuildConfig
import app.pocketcalc.chat.ChatOptions
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.LockAfter
import app.pocketcalc.disguise.PutDownAfter
import app.pocketcalc.disguise.PutDownLock
import app.pocketcalc.media.PeekAlert
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.Palette
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.data.Finger
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.press
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings, from the button at the top of the chat. */
@Composable
fun SettingsScreen(
    disguise: Disguise,
    onDisguiseChange: (Disguise) -> Unit,
    onSetUpSky: () -> Unit,
    onImportChats: () -> Unit,
    onRestored: () -> Unit,
    onChangeCode: () -> Unit,
    onChangePassphrase: () -> Unit,
    panicSet: Boolean,
    onPanicCode: () -> Unit,
    onSafetyNumber: () -> Unit,
    onErase: () -> Unit,
    onMove: () -> Unit,
    onLock: () -> Unit,
    onLockFully: () -> Unit,
    alertsOn: Boolean,
    onAlerts: () -> Unit,
    runsInBackground: Boolean,
    onAllowBackground: () -> Unit,
    liveShared: Boolean,
    onLiveShared: (Boolean) -> Unit,
    onPutDownLock: (Boolean) -> Unit,
    onPutDownAfter: () -> Unit,
    onRequestAccepted: () -> Unit,
    onBack: () -> Unit,
) {
    var choosingLook by remember { mutableStateOf(false) }
    if (choosingLook) {
        LookScreen(disguise, onDisguiseChange, onSetUpSky, onBack = { choosingLook = false })
        return
    }
    var reading by remember { mutableStateOf<LegalPage?>(null) }
    reading?.let {
        LegalScreen(it, onBack = { reading = null })
        return
    }
    var helping by remember { mutableStateOf(false) }
    if (helping) {
        HelpScreen(disguise, onBack = { helping = false })
        return
    }
    var lookingAtRequests by remember { mutableStateOf(false) }
    if (lookingAtRequests) {
        RequestsScreen(onRequestAccepted, onBack = { lookingAtRequests = false })
        return
    }
    val fingerContext = LocalContext.current
    var fingerOn by remember { mutableStateOf(Finger.isOn(fingerContext)) }
    var addingFinger by remember { mutableStateOf(false) }
    if (addingFinger) {
        FingerScreen(
            onDone = {
                fingerOn = true
                addingFinger = false
            },
            onBack = { addingFinger = false },
        )
        return
    }
    BackHandler(onBack = onBack)
    val backups = rememberBackups(onRestored)
    val context = LocalContext.current
    var putDownOn by remember { mutableStateOf(PutDownLock.isOn(context)) }
    fun setPutDown(on: Boolean) {
        onPutDownLock(on)
        putDownOn = on
    }
    var lockAfter by remember { mutableStateOf(LockAfter.of(context)) }
    var putDownAfter by remember { mutableStateOf(PutDownAfter.of(context)) }
    val scope = rememberCoroutineScope()
    var directCalls by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { directCalls = withContext(Dispatchers.IO) { runCatching { Session.messenger(context).directCalls() }.getOrDefault(false) } }
    fun setDirect(on: Boolean) {
        directCalls = on
        scope.launch(Dispatchers.IO) { runCatching { Session.messenger(context).setDirectCalls(on) } }
    }
    val indexing by Indexing.wanted.collectAsState()
    var index by remember { mutableStateOf<IndexState?>(null) }
    LaunchedEffect(Unit) {
        index = withContext(Dispatchers.IO) {
            when {
                !runCatching { Session.pet(context).readsChat }.getOrDefault(false) -> IndexState.NO_CONSENT
                !Finder.can(context) -> IndexState.NO_MODEL
                else -> IndexState.READY
            }
        }
    }
    var peekOn by remember { mutableStateOf(PeekAlert.isOn(context)) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        PeekAlert.set(context, allowed)
        peekOn = allowed
    }
    fun setPeek(on: Boolean) {
        if (on && !PeekAlert.cameraAllowed(context)) {
            askCamera.launch(Manifest.permission.CAMERA)
        } else {
            PeekAlert.set(context, on)
            peekOn = on
        }
    }
    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle("Settings", onBack)
            PageColumn(
                gap = 16.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .fadingScroll()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
            ) {
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    Setting(
                        "Appearance", icon = AppIcons.Brush, description =
                        "Hidden as ${stringResource(disguise.label)}. Theme: ${Looks.picked.name}, ${Looks.accent?.label?.lowercase() ?: "its own colour"}.",
                        onClick = { choosingLook = true },
                    )
                    Divider()
                    Setting("Message requests", icon = AppIcons.Person, description = "Someone with your code who wants to pair.", onClick = { lookingAtRequests = true })
                    Divider()
                    Setting("Help", icon = AppIcons.Question, description = "Getting back in, pairing, late messages, Mochi.", onClick = { helping = true })
                }

                SectionLabel("Privacy & security")
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    val paired by produceState(false) { value = withContext(Dispatchers.IO) { runCatching { Session.messenger(context).status().partner != null }.getOrDefault(false) } }
                    if (paired) {
                        Setting("Safety number", icon = AppIcons.Lock, description = "The same on both phones.", onClick = onSafetyNumber)
                        Divider()
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Setting("Secret code", icon = AppIcons.Keypad, description = "Opens your space from the disguise.", modifier = Modifier.weight(1f), onClick = onChangeCode)
                    }
                    Divider()
                    Setting("Passphrase", icon = AppIcons.Key, description = "Asked after a restart or Lock fully.", onClick = onChangePassphrase)
                    Divider()
                    Setting(
                        "Panic code", icon = AppIcons.Warning, description = if (panicSet) "Set. Typed at the disguise, it erases everything." else "A second code that erases everything.",
                        info = "For when someone makes you open the app, or takes the phone. The disguise goes on working, with nothing behind it.", onClick = onPanicCode,
                    )
                    Divider()
                    if (fingerOn || remember { Finger.possible(context) }) {
                        fun turnFinger() {
                            if (fingerOn) {
                                Finger.turnOff(context)
                                fingerOn = false
                            } else addingFinger = true
                        }
                        Setting(
                            "Fingerprint or face", icon = AppIcons.Finger, description =
                            "Instead of typing the passphrase.",
                            trailing = {
                                Switch(
                                    checked = fingerOn,
                                    onCheckedChange = { turnFinger() },
                                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                                )
                            },
                            onClick = ::turnFinger,
                        )
                        Divider()
                    }
                    Setting(
                        "Online, typing & seen", icon = AppIcons.Eye, description =
                        "Share them with your partner.", info = "It works both ways: when it's off, neither of you sees the other's.",
                        trailing = {
                            Switch(
                                checked = liveShared,
                                onCheckedChange = onLiveShared,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { onLiveShared(!liveShared) },
                    )
                    Divider()
                    Setting(
                        "Direct calls", icon = AppIcons.PhoneLine, description =
                        "Clear and quick, but your partner's phone sees your internet address.", info = "The networks between you can see this phone's internet address too. Off: your calls use Tor, which hides it but is slower, with poor video. If your partner then calls directly, you're asked first.",
                        trailing = {
                            Switch(
                                checked = directCalls,
                                onCheckedChange = ::setDirect,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { setDirect(!directCalls) },
                    )
                    Divider()
                    LockAfterSetting(lockAfter) {
                        LockAfter.set(context, it)
                        lockAfter = it
                    }
                    Divider()
                    Setting(
                        "Lock when put down", icon = AppIcons.PutDown, description =
                        "When it lies flat and still, untouched.", info = "It turns back into the ${stringResource(disguise.label)}. Not during a call or while a voice message plays.",
                        trailing = {
                            Switch(
                                checked = putDownOn,
                                onCheckedChange = ::setPutDown,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { setPutDown(!putDownOn) },
                    )
                    AnimatedVisibility(
                        putDownOn,
                        enter = expandVertically(tween(240, easing = EaseInOut)) + fadeIn(tween(240, easing = EaseInOut)),
                        exit = shrinkVertically(tween(200, easing = EaseInOut)) + fadeOut(tween(160, easing = EaseInOut)),
                    ) {
                        Choices(PutDownAfter.entries, putDownAfter, { it.label }, Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                            PutDownAfter.set(context, it)
                            putDownAfter = it
                            onPutDownAfter()
                        }
                    }
                    Divider()
                    Setting(
                        "Catch who's peeking", icon = AppIcons.CameraLine, description =
                        "3 wrong tries take a photo and send it to your partner.", info = "Wrong codes and passphrases both count. The front camera takes the photo quietly, and your partner sees it as a threat warning.",
                        trailing = {
                            Switch(
                                checked = peekOn,
                                onCheckedChange = ::setPeek,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { setPeek(!peekOn) },
                    )
                }

                SectionLabel("Chat")
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    Setting(
                        "Send with Enter", icon = AppIcons.Enter, description =
                        "Off: Enter starts a new line.",
                        trailing = {
                            Switch(
                                checked = ChatOptions.enterSends,
                                onCheckedChange = { ChatOptions.setEnterSends(context, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { ChatOptions.setEnterSends(context, !ChatOptions.enterSends) },
                    )
                    Divider()
                    Setting(
                        "Play voice messages in a row", icon = AppIcons.InARow, description =
                        "When one ends, the next plays by itself.",
                        trailing = {
                            Switch(
                                checked = ChatOptions.playsOn,
                                onCheckedChange = { ChatOptions.setPlaysOn(context, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { ChatOptions.setPlaysOn(context, !ChatOptions.playsOn) },
                    )
                    Divider()
                    Setting(
                        "Sound while the chat is open", icon = AppIcons.Bell, description =
                        "A small sound when a message comes in.", info = "A silenced phone stays silent.",
                        trailing = {
                            Switch(
                                checked = ChatOptions.chimes,
                                onCheckedChange = { ChatOptions.setChimes(context, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { ChatOptions.setChimes(context, !ChatOptions.chimes) },
                    )
                    Divider()
                    Setting(
                        "Link previews", icon = AppIcons.Link, description =
                        "Adds the page's title to links you send.", info = "Your phone visits the website through Tor to read the title; your partner's doesn't. Leave this off for links that work only once.",
                        trailing = {
                            Switch(
                                checked = ChatOptions.previews,
                                onCheckedChange = { ChatOptions.setPreviews(context, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { ChatOptions.setPreviews(context, !ChatOptions.previews) },
                    )
                }

                SectionLabel("Messages & alerts")
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Messages keep arriving while the app is closed.", color = Palette.TextDim, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Info(
                        "They stop when you Lock fully or restart the phone, until you unlock again. The alert is a line that fits the disguise, " +
                            "such as \"${remember(disguise) { Hints.lines(disguise, DayPart.at(LocalTime.now().hour)).first() }}\", and never shows who wrote or what.",
                            "alerts",
                        )
                    }
                    Status("Alerts", alertsOn, "Turn on", onAlerts)
                    Status("Runs in the background", runsInBackground, "Allow", onAllowBackground)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Messages coming late?", color = Palette.TextDim, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Info("Many phones stop apps you're not looking at. Find ${stringResource(disguise.label)} in the phone's Settings → Battery and let it run in the background.", "late messages")
                    }
                }

                SectionLabel("Mochi & data")
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    Setting(
                        "Index our chat now", icon = AppIcons.Find, description =
                        when {
                            index == null -> "Checking…"
                            index == IndexState.NO_CONSENT -> "Off. First let Mochi read your chat, in the menu of her talk screen."
                            index == IndexState.NO_MODEL -> "Needs Mochi's memory. Download it on her screen."
                            indexing -> "Working through your messages while the app is open…"
                            else -> "So Mochi can find old moments. It also happens once whenever you open the app, never in the background."
                        },
                    ) { if (index == IndexState.READY) Indexing.ask() }
                    Divider()
                    Setting("Import chat history", icon = AppIcons.Import, description = "From WhatsApp or Instagram.", info = "Each message keeps its original time.", onClick = onImportChats)
                }

                SectionLabel("New phone & backup")
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    Setting("Move to a new phone", icon = AppIcons.Swap, description = "Everything, pairing included, straight to the phone beside you.", info = "Over the Wi-Fi or hotspot both phones share, or else by Bluetooth. Never over the internet.", onClick = onMove)
                    Divider()
                    Setting("Back up", icon = AppIcons.Export, description = "One encrypted file. Only this app opens it.", info = "Keep it anywhere: Google Drive, a USB stick. Opening it needs the code and the passphrase it was made with.") {
                        if (!backups.busy) backups.backUp()
                    }
                    Divider()
                    Setting("Restore a backup", icon = AppIcons.Restore, description = "Lost the old phone? Pair first, then restore.", info = "It adds the history from the backup to what is on this phone.") {
                        if (!backups.busy) backups.restore()
                    }
                    backups.note?.let {
                        Text(it, color = Palette.TextDim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }

                SectionLabel("Leaving")
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    Setting("Erase everything", icon = AppIcons.Trash, description = "Unpairs, stops sharing and empties this app.", info = "It happens on this phone only, and your partner isn't told. The disguise stays, as if nothing had ever been here.", onClick = onErase)
                }

                SectionLabel("Lock")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Lock now: back to the disguise; your code opens it again. Lock fully: also forgets the keys, so the passphrase is needed next time.",
                        color = Palette.TextDim,
                        fontSize = 14.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SecondaryButton("Lock now", Modifier.weight(1f), icon = AppIcons.LockLine, onClick = onLock)
                        SecondaryButton("Lock fully", Modifier.weight(1f), color = Palette.Danger, onClick = onLockFully)
                    }
                }

                SectionLabel("About")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("Version ${BuildConfig.VERSION_NAME}. Published by SYNDRIX.", color = Palette.TextDim, fontSize = 14.sp)
                    Text("Free software under the GNU AGPL v3. The source code is on syndrix.tech, on the app's page.", color = Palette.TextDim, fontSize = 14.sp)
                }
                GlassCard(Modifier.fillMaxWidth(), padding = 8.dp) {
                    LegalPage.entries.forEachIndexed { i, page ->
                        if (i > 0) Divider()
                        Setting(page.title, icon = page.icon, description = page.about, onClick = { reading = page })
                    }
                }
            }
        }
    }
}

@Composable
internal fun DisguiseTile(option: Disguise, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    // The real icon, as the home screen will show it.
    val context = LocalContext.current
    val icon = remember(option) { checkNotNull(context.getDrawable(option.icon)).toBitmap(168, 168).asImageBitmap() }
    val lit by animateFloatAsState(if (selected) 1f else 0f, tween(220, easing = EaseInOut), label = "tile")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .press(onClick = onClick)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.PlumHigh)
            .border(2.dp, Palette.Rose.copy(alpha = lit), RoundedCornerShape(20.dp))
            .padding(vertical = 16.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)),
        ) {
            Image(icon, null, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(option.label), color = Palette.Text, fontWeight = FontWeight.Bold)
        Text(if (selected) "In use" else "Tap to use", color = if (selected) Palette.RoseText else Palette.TextFaint, fontSize = 12.sp)
    }
}

private enum class IndexState { NO_CONSENT, NO_MODEL, READY }

/** One setting: title, a line of explanation, and either a control or a chevron. */
@Composable
private fun Setting(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector,
    /** What's good to know but not needed to choose, behind a small "i". */
    info: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .press(onClick = onClick)
            .clip(RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(icon, null, tint = Palette.RoseText, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(description, color = Palette.TextDim, fontSize = 13.sp)
        }
        if (info != null) Info(info, title) else Spacer(Modifier.width(12.dp))
        if (trailing != null) trailing() else Text("›", color = Palette.TextFaint, fontSize = 26.sp)
    }
}

@Composable
private fun LockAfterSetting(now: LockAfter, onChoose: (LockAfter) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.LockLine, null, tint = Palette.RoseText, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Lock after", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("Once your screen goes off.", color = Palette.TextDim, fontSize = 13.sp)
            }
            Info("With a wait, whoever picks up your phone unlocked in that time sees your space. Opening another app always locks at once.", "Lock after")
        }
        Choices(LockAfter.entries, now, { it.label }, Modifier.padding(top = 8.dp), onChoose)
    }
}

/** A few short choices side by side, one of them picked. */
@Composable
private fun <T> Choices(all: List<T>, now: T, label: (T) -> String, modifier: Modifier = Modifier, onChoose: (T) -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in all) {
            val picked = choice == now
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .press { onChoose(choice) }
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (picked) Palette.Rose else Palette.PlumHigh),
            ) { Text(label(choice), color = if (picked) Palette.Ink else Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
        }
    }
}

/** Whether something is on, with a one-tap fix when it isn't. */
@Composable
private fun Status(name: String, on: Boolean, fix: String, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (on) Palette.Mint else Palette.Peach))
        Spacer(Modifier.width(12.dp))
        Text(name, color = Palette.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (on) {
            Text("On", color = Palette.MintText, fontWeight = FontWeight.Bold)
        } else {
            Text(
                fix,
                color = Palette.OnRose,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.press(onClick = onFix).clip(RoundedCornerShape(14.dp)).background(LoveGradient).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).alpha(0.6f).background(Palette.Stroke))
}
