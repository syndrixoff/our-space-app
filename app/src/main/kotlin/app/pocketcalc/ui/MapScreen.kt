package app.pocketcalc.ui

import app.pocketcalc.ui.theme.Placeholder
import androidx.compose.animation.core.EaseOut
import app.pocketcalc.location.SosSms
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import app.pocketcalc.pet.PetCue
import app.pocketcalc.pet.SosCalm
import android.Manifest
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import app.pocketcalc.chat.Messenger
import app.pocketcalc.chat.Place
import app.pocketcalc.data.Session
import app.pocketcalc.location.Positions
import app.pocketcalc.location.ShareService
import app.pocketcalc.map.MapState
import app.pocketcalc.map.MapView
import app.pocketcalc.map.Tiles
import app.pocketcalc.map.World
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.RoundIcon
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.graphics.Brush
import app.pocketcalc.map.fit
import app.pocketcalc.ui.theme.HEART
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.Key
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.hopping
import app.pocketcalc.ui.theme.inkCard
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.inkSheet
import app.pocketcalc.ui.theme.moved
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberHop
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.rememberMoves
import app.pocketcalc.ui.theme.rise
import app.pocketcalc.ui.theme.thump
import app.pocketcalc.ui.theme.tick
import java.util.Date
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val HOLD_MS = 2_000L
private val SHARE_OPTIONS = listOf("15 min" to 15 * 60_000L, "1 hour" to 60 * 60_000L, "8 hours" to 8 * 60 * 60_000L)

/** The emergency number dialled from here. */
private const val EMERGENCY = "112"

/**
 * Both of you on the map, as in the design: the real streets drawn in its plum and teal, your pins (mint for you, pink
 * with their initial for your partner) with a trail of beating hearts between them, how far apart you are on a butter
 * card, and how fresh their position is. Below, on a hand-drawn sheet: your own sharing (always for a set time), the
 * SOS button (held for two seconds, so a pocket can't send it; it says "sent" only once it really was) and a way to
 * call 112. Pins pop in, hop when tapped and land with a squash, by physics.
 */
@Composable
fun MapScreen(onBack: () -> Unit, onSettings: () -> Unit, beforeDialog: () -> Unit, afterDialog: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var tiles by remember { mutableStateOf<Tiles?>(null) }
    var partner by remember { mutableStateOf<Place?>(null) }
    var partnerName by remember { mutableStateOf<String?>(null) }
    var partnerSosAt by remember { mutableStateOf<Long?>(null) }
    var canShare by remember { mutableStateOf(false) }
    var me by remember { mutableStateOf<Location?>(null) }
    var allowed by remember { mutableStateOf(Positions.allowed(context)) }
    var sharingUntil by remember { mutableLongStateOf(ShareService.until) }
    // Which of the three you picked, while it lasts (the service only knows when it ends).
    var picked by remember { mutableStateOf<Long?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    // The SOS's SMS backup: your partner's number (in the vault), and the dialog to set it.
    var smsNumber by remember { mutableStateOf<String?>(null) }
    var editingNumber by remember { mutableStateOf(false) }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        afterDialog()
        if (!granted) note = "SMS is off for this app, so an SOS can't also go by SMS."
    }
    var centred by remember { mutableStateOf(false) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    // The world, until a real position arrives.
    val map = remember { MapState(20.59, 78.96, 2.4f) }

    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterDialog()
        allowed = Positions.allowed(context)
        val next = afterPermission
        afterPermission = null
        if (allowed) next?.invoke() else note = "Location is off for this app, so your position can't be shown or shared."
    }
    fun withLocation(action: () -> Unit) {
        if (Positions.allowed(context)) {
            allowed = true
            action()
        } else {
            afterPermission = action
            beforeDialog()
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    // Looked at all the while: it can be switched in the quick settings, over the map.
    var switchedOn by remember { mutableStateOf(Positions.switchedOn(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            switchedOn = Positions.switchedOn(context)
            allowed = Positions.allowed(context)
            delay(1_000)
        }
    }
    val phoneSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { afterDialog() }
    fun openSettings(intent: Intent) {
        beforeDialog()
        runCatching { phoneSettings.launch(intent) }.onFailure { afterDialog() }
    }
    fun turnOnLocation() {
        val activity = context as? android.app.Activity
        val asked = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).getBoolean("mp", false)
        when {
            allowed -> openSettings(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            // Refused for good: Android doesn't ask again, so only its settings page can change it.
            asked && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION) == false ->
                openSettings(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            else -> withLocation {}
        }
    }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        smsNumber = withContext(Dispatchers.IO) { runCatching { chat.sosNumber() }.getOrNull() }
        launch { chat.sosBackup.collect { said -> if (said != null) note = said } }
        tiles = withContext(Dispatchers.IO) { Tiles(Session.store(context).db, chat) { context.assets.open(World.FILE) } }
        partnerName = withContext(Dispatchers.IO) { runCatching { chat.partnerName() }.getOrNull()?.takeIf { it.isNotBlank() } }
        // At once when the partner's position changes, and every 15 s for "x min ago" and the end of sharing.
        var heard = chat.places.value
        while (true) {
            withContext(Dispatchers.IO) {
                partner = chat.partnerPlace()
                partnerSosAt = chat.partnerSosAt()?.takeIf { System.currentTimeMillis() - it < Messenger.SOS_SHARE_MS }
                canShare = chat.status().canSend
            }
            sharingUntil = ShareService.until
            if (sharingUntil <= System.currentTimeMillis()) picked = null
            withTimeoutOrNull(15_000) { chat.places.first { it != heard } }
            heard = chat.places.value
        }
    }

    // Your own position, only while the map is open (and only with permission).
    DisposableEffect(allowed, switchedOn) {
        if (!allowed || !switchedOn) me = null
        val listener = LocationListenerCompat { me = it }
        if (allowed && switchedOn) {
            Positions.lastKnown(context)?.let { me = it }
            Positions.listen(context, 5_000, 5f, ContextCompat.getMainExecutor(context), listener)
        }
        onDispose { if (allowed) Positions.stop(context, listener) }
    }
    // Asked once, the first time the map is opened: seeing yourself on it needs it. Nothing is sent to anyone by this.
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        if (allowed || prefs.getBoolean("mp", false)) return@LaunchedEffect
        prefs.edit().putBoolean("mp", true).apply()
        delay(600)
        withLocation {}
    }
    fun showMe() = withLocation {
        val here = me ?: Positions.lastKnown(context)?.also { me = it }
        if (here != null) map.show(here.latitude, here.longitude, maxOf(map.zoom, 15f)) else if (switchedOn) note = "Your phone doesn't know where it is yet. Try again in a moment."
    }
    fun showBoth() {
        val p = partner
        val m = me
        when {
            p != null && m != null && mapSize.width > 0 ->
                map.fit(p.lat, p.lon, m.latitude, m.longitude, mapSize.width.toFloat(), mapSize.height.toFloat(), density.density)
            p != null -> map.show(p.lat, p.lon, maxOf(map.zoom, 15f))
            m != null -> map.show(m.latitude, m.longitude, maxOf(map.zoom, 15f))
        }
    }
    LaunchedEffect(partner, me, mapSize) {
        if (centred || mapSize.width == 0) return@LaunchedEffect
        if (partner == null && me == null) return@LaunchedEffect
        showBoth()
        centred = true
    }

    fun share(forMillis: Long) = withLocation {
        ShareService.start(context, forMillis)
        sharingUntil = System.currentTimeMillis() + forMillis
        picked = forMillis
        note = null
    }

    /** Sends the SOS; true once it really went. */
    suspend fun sos(): Boolean {
        val fix = Positions.lastKnown(context) ?: me
        val sent = withContext(Dispatchers.IO) {
            runCatching { messenger?.sendSos(fix?.latitude, fix?.longitude, fix?.accuracy) ?: error("not ready") }.isSuccess
                .also { sent -> if (sent) SosCalm.raise(PetCue.SOS_SENT) }
        }
        if (!sent) {
            note = "Couldn't send the SOS: pair with your partner first. In danger, call $EMERGENCY."
            return false
        }
        note = null
        // Sent first, then location: in an emergency a permission question must not hold up the alert.
        withLocation {
            ShareService.start(context, Messenger.SOS_SHARE_MS)
            sharingUntil = System.currentTimeMillis() + Messenger.SOS_SHARE_MS
            picked = Messenger.SOS_SHARE_MS
        }
        return true
    }

    val who = partnerName ?: "Your partner"
    val sharing = sharingUntil > System.currentTimeMillis()
    Box(Modifier.fillMaxSize().background(Palette.Night)) {
        if (tiles == null) Placeholder(Modifier.fillMaxSize(), androidx.compose.ui.graphics.RectangleShape)
        tiles?.let { loadedTiles ->
            MapView(map, loadedTiles, Modifier.fillMaxSize().onSizeChanged { mapSize = it }) { project ->
                val mine = me?.let { project(it.latitude, it.longitude) }
                val theirs = partner?.let { project(it.lat, it.lon) }
                // The light around each of you, then the hearts between you, then the pins.
                theirs?.let { Beacon(it, if (partnerSosAt != null) Palette.Sos else Palette.Rose) }
                mine?.let { Beacon(it, Palette.Mint) }
                if (mine != null && theirs != null) HeartTrail(mine, theirs)
                mine?.let { Marker(it) { Pin("You", Palette.Mint, Palette.TealInk, 24, "You are here") } }
                partner?.let { place ->
                    val at = theirs!!
                    Marker(at) {
                        Pin(
                            who.firstOrNull()?.uppercase() ?: "♥",
                            if (partnerSosAt != null) Palette.Sos else Palette.Rose,
                            if (partnerSosAt != null) Color.White else Palette.Ink,
                            31,
                            "$who, seen ${ago(place.at)}",
                        )
                    }
                    val beside = with(LocalDensity.current) { Offset(18.dp.toPx(), 22.dp.toPx()) }
                    Marker(at + beside, anchorLeft = true) { Label("$who, ${ago(place.at)}") }
                }
            }
        }

        SettingsButton(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 12.dp, end = 24.dp), onClick = onSettings)
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            // Leaves the corner to Settings.
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 24.dp, end = 80.dp, top = 12.dp),
        ) {
            partnerSosAt?.let { at ->
                Text(
                    "$who sent an SOS at ${clock(context, at)}",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .press { partner?.let { map.show(it.lat, it.lon, 16f) } }
                        .inkCard(Palette.Sos, InkCream, radius = 16f, seed = 101, width = 2f)
                        .padding(16.dp),
                )
            }
            // Nothing to say about a partner before there is one.
            if (canShare || partner != null) Apart(partner, me, who) { showBoth() }
            if (!allowed || !switchedOn) LocationOff(phone = allowed, ::turnOnLocation)
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            RoundIcon(AppIcons.PinLine, "Show where you are", Modifier.align(Alignment.End).padding(end = 24.dp, bottom = 8.dp), onClick = ::showMe)
            Text(
                Tiles.ATTRIBUTION,
                color = Palette.TextDim,
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Night.copy(alpha = 0.6f)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .rise(0)
                    .inkSheet(Palette.Night, seed = 9)
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                sharing -> "${partnerName ?: "Your partner"} can see you"
                                canShare -> "You are not sharing"
                                else -> "Not paired yet"
                            },
                            color = Palette.Text, fontSize = 28.sp, lineHeight = 28.sp, fontFamily = Hand, maxLines = 1,
                        )
                        Text(
                            when {
                                sharing -> "It stops by itself at ${clock(context, sharingUntil)}"
                                canShare -> "Pick how long ${partnerName ?: "your partner"} can see you"
                                else -> "Pair with your partner to share places"
                            },
                            color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        )
                    }
                    if (sharing) {
                        InkPill("Stop", Palette.PlumHigh, Palette.Text, seed = 111) {
                            ShareService.stop(context)
                            sharingUntil = 0L
                            picked = null
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((label, millis) in SHARE_OPTIONS) {
                        val on = sharing && picked == millis
                        InkPill(
                            label,
                            if (on) Palette.Mint else Palette.PlumHigh,
                            if (on) Palette.TealInk else Palette.Text,
                            seed = 113 + label.length,
                            enabled = canShare,
                            modifier = Modifier.weight(1f),
                        ) { share(millis) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SosButton(enabled = canShare, partner = partnerName ?: "your partner", modifier = Modifier.weight(1.9f)) { sos() }
                    CallEmergency(Modifier.weight(1f)) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$EMERGENCY")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
                Text(
                    note ?: "SOS sends ${partnerName ?: "your partner"} your place for one hour. In real danger, call $EMERGENCY first.",
                    color = if (note != null) Palette.Danger else Palette.TextDim,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.offset(y = (-5).dp),
                )
                Text(
                    smsNumber?.let { "If the internet is slow, SOS also goes by SMS to $it. Change" } ?: "Add an SMS backup for SOS (when the internet is slow)",
                    color = Palette.Text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.offset(y = (-8).dp).clickable { editingNumber = true },
                )
            }
        }
    }
    if (editingNumber) {
        SosNumberDialog(smsNumber, onDismiss = { editingNumber = false }) { typed ->
            editingNumber = false
            val chat = messenger ?: return@SosNumberDialog
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { chat.setSosNumber(typed) } }
                smsNumber = withContext(Dispatchers.IO) { runCatching { chat.sosNumber() }.getOrNull() }
                if (typed != null && smsNumber == null) note = "That doesn't look like a phone number."
                if (smsNumber != null && !SosSms.allowed(context)) {
                    beforeDialog()
                    smsPermission.launch(Manifest.permission.SEND_SMS)
                }
            }
        }
    }
}

/** Your partner's phone number for the SOS's SMS backup: saved, changed, or removed (null). */
@Composable
private fun SosNumberDialog(current: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var typed by remember { mutableStateOf(current.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.PlumHigh,
        title = { Text("SMS backup for SOS", color = Palette.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "If your SOS hasn't arrived over the internet within 15 seconds, it also goes as a plain SMS with your " +
                        "location to this number. Your phone company can read that SMS.",
                    color = Palette.TextDim,
                    fontSize = 14.sp,
                )
                PrivateTextField(typed, { typed = it }, Modifier.fillMaxWidth(), hint = "Partner's phone number, e.g. +91 98765 43210")
            }
        },
        confirmButton = { TextButton(onClick = { onSave(typed.ifBlank { null }) }) { Text("Save", color = Palette.MintText) } },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onSave(null) }) { Text("Remove", color = Palette.Danger) }
                TextButton(onClick = onDismiss) { Text("Cancel", color = Palette.Text) }
            }
        },
    )
}

/**
 * Places [content] on a point of the map: centred on it, or with its left edge there ([anchorLeft]). A pin's tip is
 * the bottom of its box, so pins sit on their point.
 */
@Composable
private fun Marker(at: Offset, anchorLeft: Boolean = false, content: @Composable () -> Unit) {
    Box(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(0, 0) {
                val x = if (anchorLeft) at.x else at.x - placeable.width / 2f
                placeable.place(x.roundToInt(), (at.y - placeable.height / 2f).roundToInt())
            }
        },
    ) { content() }
}

/**
 * A light on the map where someone is: a wide soft glow that fades into the dark, a brighter one inside it, and the point
 * itself. It breathes slowly, and holds still when the phone's animations are off.
 */
@Composable
private fun Beacon(at: Offset, color: Color) {
    val calm = LocalCalm.current
    val breath = if (calm) null else rememberInfiniteTransition(label = "beacon")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2_200, easing = EaseInOut), RepeatMode.Reverse), label = "breath")
    // On light paper the same light needs to be stronger to be seen.
    val strong = if (Palette.light) 1.4f else 1f
    Canvas(Modifier.fillMaxSize()) {
        val b = breath?.value ?: 0.5f
        val wide = (104 + 12 * b).dp.toPx()
        val near = (30 + 6 * b).dp.toPx()
        fun light(alpha: Float) = color.copy(alpha = (alpha * strong).coerceAtMost(1f))
        drawCircle(Brush.radialGradient(0f to light(0.36f), 0.35f to light(0.2f), 0.7f to light(0.06f), 1f to color.copy(alpha = 0f), center = at, radius = wide), wide, at)
        drawCircle(Brush.radialGradient(0f to light(0.6f), 1f to color.copy(alpha = 0f), center = at, radius = near), near, at)
        drawCircle(Color.White, 7.dp.toPx(), at)
        drawCircle(color, 5.dp.toPx(), at)
    }
}

private val PinBody = "M32 74C18 58 5 46 6 29 7 14 18 5 31 5c15 1 25 11 25 26-1 16-12 28-24 43Z"
private val PinEdge = "M30 71C15 55 2 43 3 27 4 12 16 2 29 2c15 1 25 11 25 26-1 16-12 28-24 43Z"

/**
 * A map pin, as in the design: a hand-drawn teardrop in [fill] with a cream edge and brush lettering. It pops in from
 * small, springing past its size; tapped, it hops (a crouch, a jump under gravity, a squash on landing). Its tip stands
 * on the middle of its box's bottom half, so [Marker] puts the point under the tip.
 */
@Composable
private fun Pin(text: String, fill: Color, ink: Color, textSize: Int, description: String) {
    val hop = rememberHop()
    val calm = LocalCalm.current
    val view = LocalView.current
    val popped = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(Unit) {
        delay(200)
        popped.animateTo(1f, tween(300, easing = EaseOut))
    }
    val density = LocalDensity.current
    // Twice the pin's height, so its tip lands on the box's centre.
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .size(60.dp, 152.dp)
            .graphicsLayer {
                val p = popped.value
                scaleX = 0.6f + 0.4f * p
                scaleY = scaleX
                rotationZ = -4f * (1f - p)
                alpha = p.coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            },
    ) {
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .size(60.dp, 76.dp)
                .hopping(hop)
                .semantics {
                    contentDescription = description
                    role = Role.Button
                }
                .clickable(interactionSource = null, indication = null) {
                    view.tick()
                    hop.jump(with(density) { 34.dp.toPx() })
                }
                .drawWithCache {
                    val body = PathParser().parsePathString(PinBody).toPath()
                    val edge = PathParser().parsePathString(PinEdge).toPath()
                    val unit = size.width / 60f
                    val stroke = Stroke(1.9f, join = StrokeJoin.Round)
                    onDrawBehind {
                        scale(unit, unit, Offset.Zero) {
                            drawPath(body, fill)
                            drawPath(edge, InkCream, style = stroke)
                        }
                    }
                },
        ) {
            Text(text, color = ink, fontSize = textSize.sp, lineHeight = 28.sp, fontFamily = Hand, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
        }
    }
}

/** Five small hearts along the way from one of you to the other, each beating a little after the one before. */
@Composable
private fun HeartTrail(from: Offset, to: Offset) {
    val calm = LocalCalm.current
    val time by rememberInfiniteTransition(label = "trail").animateFloat(0f, 1f, infiniteRepeatable(tween(1_800, easing = LinearEasing)), label = "beat")
    val heart = remember { PathParser().parsePathString(HEART).toPath() }
    val density = LocalDensity.current.density
    Canvas(Modifier.fillMaxSize()) {
        // Pins stand on their points; the trail runs between their middles, above the points.
        val lift = 44f * density
        val a = Offset(from.x, from.y - lift)
        val b = Offset(to.x, to.y - lift)
        val gap = (b - a).getDistance()
        if (gap < 90f * density) return@Canvas
        val unit = 0.62f * density
        val edge = Stroke(1.33f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        for (i in 0 until 5) {
            val f = 0.22f + i * 0.14f
            val at = a + (b - a) * f
            // The design's beat: up to 1.35 a third of the way in, back by two thirds, then rest.
            val phase = ((time - i * 0.122f) % 1f + 1f) % 1f
            val beat = if (calm) 1f else when {
                phase < 0.3f -> 1f + 0.35f * EaseInOut.transform(phase / 0.3f)
                phase < 0.6f -> 1.35f - 0.35f * EaseInOut.transform((phase - 0.3f) / 0.3f)
                else -> 1f
            }
            translate(at.x, at.y) {
                rotate(if (i % 2 == 0) -8f else 8f, Offset.Zero) {
                    scale(unit * beat, unit * beat, Offset.Zero) {
                        translate(-12f, -12f) {
                            drawPath(heart, Palette.Rose)
                            drawPath(heart, InkCream, style = edge)
                        }
                    }
                }
            }
        }
    }
}

/** "Kiwi, 4 min ago": a cream card with a dark hand-drawn edge, beside their pin. */
@Composable
private fun Label(text: String) {
    Text(
        text,
        color = LabelInk,
        fontSize = 20.sp,
        lineHeight = 22.sp,
        fontFamily = Hand,
        maxLines = 1,
        modifier = Modifier.inkCard(Palette.Cream, LabelEdge, radius = 10f, seed = 121, width = 2.2f).padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private val LabelInk = Color(0xFF3A1F38)
private val LabelEdge = Color(0xFF5A3350)

/** Why you aren't on the map, and the way to change it. [phone]: it's off for the whole phone, not only for this app. */
@Composable
private fun LocationOff(phone: Boolean, onTurnOn: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().rise(1).inkSheetCard().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (phone) "Location is off" else "No location access", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Turn it on to see yourself here.", color = Palette.TextDim, fontSize = 14.sp)
        }
        InkPill(if (phone) "Turn on" else "Allow", Palette.Mint, Palette.TealInk, seed = 127, onClick = onTurnOn)
    }
}

private fun Modifier.inkSheetCard() = inkCard(Palette.PlumHigh, InkCream, radius = 16f, seed = 129)

/** How far apart you are, on a butter-yellow card; tap it to see you both. It wiggles like it's ringing. */
@Composable
private fun Apart(partner: Place?, me: Location?, who: String, onTap: () -> Unit) {
    val moves = rememberMoves()
    val text = when {
        partner != null && me != null -> {
            val meters = FloatArray(1).also { Location.distanceBetween(me.latitude, me.longitude, partner.lat, partner.lon, it) }[0]
            if (meters < 1000) "${meters.roundToInt()} m apart" else "%.1f km apart".format(meters / 1000)
        }
        partner != null -> "$who is sharing"
        else -> "$who isn't sharing"
    }
    Text(
        text,
        color = Palette.Ink,
        fontSize = if (partner != null) 31.sp else 24.sp,
        lineHeight = 34.sp,
        fontFamily = Hand,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .moved(moves)
            .press {
                moves.play(listOf(Key(), Key(turn = -4f), Key(turn = 4f), Key(turn = -3f), Key(turn = 3f), Key()), 520)
                onTap()
            }
            .inkCard(Palette.Butter, InkCream, radius = 3f, seed = 131)
            .padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/** A hand-drawn pill with brush lettering, as the design's time choices and Stop. */
@Composable
private fun InkPill(text: String, fill: Color, textColor: Color, seed: Int, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(46.dp)
            .press(enabled = enabled, ink = ink, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.75f }
            .inkShape(fill, InkCream, ink, 23.dp, seed)
            .padding(horizontal = 16.dp),
    ) { Text(text, color = textColor, fontSize = 24.sp, lineHeight = 28.sp, fontFamily = Hand, maxLines = 1) }
}

/**
 * Must be held for [HOLD_MS], so a pocket or a stray tap can't send an SOS: a darker red fills it from the left as you
 * hold, and it trembles harder the nearer it gets; let go early and it drains back. Once full it sends, and only says
 * "sent" when the SOS really went.
 */
@Composable
private fun SosButton(enabled: Boolean, partner: String, modifier: Modifier, onSos: suspend () -> Boolean) {
    var progress by remember { mutableFloatStateOf(0f) }
    var state by remember { mutableStateOf(SosState.IDLE) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val calm = LocalCalm.current
    LaunchedEffect(state) {
        if (state == SosState.SENT) {
            delay(2_600)
            state = SosState.IDLE
            progress = 0f
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(62.dp)
            .graphicsLayer {
                // A tremble that grows as the hold nears the end.
                if (!calm && state == SosState.HOLDING) translationX = sin(progress * 90f) * progress * 2.dp.toPx()
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(RoundedCornerShape(31.dp))
            .background(Palette.Sos)
            .border(2.dp, InkCream, RoundedCornerShape(31.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    if (state != SosState.IDLE) return@detectTapGestures
                    view.tick()
                    state = SosState.HOLDING
                    val hold = scope.launch {
                        val start = withFrameMillis { it }
                        while (progress < 1f) {
                            progress = ((withFrameMillis { it } - start) / HOLD_MS.toFloat()).coerceAtMost(1f)
                        }
                        view.thump()
                        state = SosState.SENDING
                        state = if (onSos()) SosState.SENT else SosState.IDLE
                        if (state == SosState.IDLE) progress = 0f
                    }
                    tryAwaitRelease()
                    if (state == SosState.HOLDING) {
                        hold.cancel()
                        state = SosState.IDLE
                        // Let go early: the fill drains back.
                        val from = progress
                        scope.launch {
                            val drain = Animatable(from)
                            drain.animateTo(0f, tween(250)) { progress = value }
                        }
                    }
                })
            },
    ) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress).background(SosFill))
        Text(
            when (state) {
                SosState.IDLE -> "Hold for SOS"
                SosState.HOLDING -> "Keep holding"
                SosState.SENDING -> "Sending…"
                SosState.SENT -> "SOS sent to $partner"
            },
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

private enum class SosState { IDLE, HOLDING, SENDING, SENT }

private val SosFill = Color(0xFF7E1322)

/** Calls the emergency number (the dialler opens with it typed in). It rings, a little shake. */
@Composable
private fun CallEmergency(modifier: Modifier, onCall: () -> Unit) {
    val moves = rememberMoves()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(62.dp)
            .moved(moves)
            .press {
                moves.play(listOf(Key(), Key(turn = -4f), Key(turn = 4f), Key(turn = -3f), Key(turn = 3f), Key()), 520)
                onCall()
            }
            .border(2.dp, CallEdge, RoundedCornerShape(31.dp)),
    ) { Text("Call $EMERGENCY", color = Palette.Text, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1) }
}

private val CallEdge = Color(0xFFFF8F98)

private fun ago(at: Long): String {
    val seconds = ((System.currentTimeMillis() - at) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "just now"
        seconds < 3600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3600} h ago"
    }
}

private fun clock(context: android.content.Context, at: Long): String = DateFormat.getTimeFormat(context).format(Date(at))
