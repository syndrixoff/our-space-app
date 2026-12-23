package app.pocketcalc.ui

import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.Palette
import android.Manifest
import android.location.Location
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val Panel = Color(0xEE15131A)
private val Me = Color(0xFF4FC3F7)
private val SosRed = Color(0xFFE53935)
private const val HOLD_MS = 2_000L
private val SHARE_OPTIONS = listOf("15 min" to 15 * 60_000L, "1 hour" to 60 * 60_000L, "8 hours" to 8 * 60 * 60_000L)

/**
 * Both of you on a map, Snap-style: where your partner is while they share, how far, their battery
 * and how fresh the position is. Your own sharing (always for a set time) and the SOS button live here.
 */
@Composable
fun MapScreen(onBack: () -> Unit, beforeDialog: () -> Unit, afterDialog: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var tiles by remember { mutableStateOf<Tiles?>(null) }
    var partner by remember { mutableStateOf<Place?>(null) }
    var partnerSosAt by remember { mutableStateOf<Long?>(null) }
    var canShare by remember { mutableStateOf(false) }
    var me by remember { mutableStateOf<Location?>(null) }
    var allowed by remember { mutableStateOf(Positions.allowed(context)) }
    var sharingUntil by remember { mutableLongStateOf(ShareService.until) }
    var note by remember { mutableStateOf<String?>(null) }
    var centred by remember { mutableStateOf(false) }
    // Somewhere neutral until a real position arrives.
    val map = remember { MapState(20.59, 78.96, 4f) }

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

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        tiles = withContext(Dispatchers.IO) { Tiles(Session.store(context).db, chat) }
        // At once when the partner's position changes, and every 15 s for "x min ago" and the end of sharing.
        var heard = chat.places.value
        while (true) {
            withContext(Dispatchers.IO) {
                partner = chat.partnerPlace()
                partnerSosAt = chat.partnerSosAt()?.takeIf { System.currentTimeMillis() - it < Messenger.SOS_SHARE_MS }
                canShare = chat.status().canSend
            }
            sharingUntil = ShareService.until
            withTimeoutOrNull(15_000) { chat.places.first { it != heard } }
            heard = chat.places.value
        }
    }

    // Your own position, only while the map is open (and only with permission).
    DisposableEffect(allowed) {
        val listener = LocationListenerCompat { me = it }
        if (allowed) {
            Positions.lastKnown(context)?.let { me = it }
            Positions.listen(context, 5_000, 5f, ContextCompat.getMainExecutor(context), listener)
        }
        onDispose { if (allowed) Positions.stop(context, listener) }
    }
    LaunchedEffect(partner, me) {
        if (centred) return@LaunchedEffect
        val target = partner?.let { it.lat to it.lon } ?: me?.let { it.latitude to it.longitude } ?: return@LaunchedEffect
        map.show(target.first, target.second, 15f)
        centred = true
    }

    fun share(forMillis: Long) = withLocation {
        ShareService.start(context, forMillis)
        sharingUntil = System.currentTimeMillis() + forMillis
        note = null
    }

    fun sos() {
        scope.launch {
            val fix = Positions.lastKnown(context) ?: me
            val sent = withContext(Dispatchers.IO) {
                runCatching { messenger?.sendSos(fix?.latitude, fix?.longitude, fix?.accuracy) ?: error("not ready") }.isSuccess
            }
            if (!sent) {
                note = "Couldn't send the SOS: pair with your partner first."
                return@launch
            }
            note = "SOS sent. Your location is shared for the next hour."
            // Sent first, then location: in an emergency a permission question must not hold up the alert.
            withLocation {
                ShareService.start(context, Messenger.SOS_SHARE_MS)
                sharingUntil = System.currentTimeMillis() + Messenger.SOS_SHARE_MS
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E0E12))) {
        tiles?.let { loadedTiles ->
            MapView(map, loadedTiles, Modifier.fillMaxSize()) { project ->
                me?.let { Marker(project(it.latitude, it.longitude)) { MeDot() } }
                partner?.let { place ->
                    val at = project(place.lat, place.lon)
                    Marker(at) { PartnerAvatar(sos = partnerSosAt != null) }
                    val below = with(LocalDensity.current) { 42.dp.toPx() }
                    Marker(at + Offset(0f, below)) { Label(ago(place.at)) }
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp),
        ) {
            partnerSosAt?.let { at ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(SosRed)
                        .clickable { partner?.let { map.show(it.lat, it.lon, 16f) } }
                        .padding(14.dp),
                ) {
                    Text("🆘 Your partner sent an SOS at ${clock(context, at)}", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(12.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Palette.Plum.copy(alpha = 0.94f))
                .border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp))
                .padding(18.dp),
        ) {
            val place = partner
            if (place != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Your partner", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                        Text(details(place, me), color = Palette.TextDim, fontSize = 14.sp)
                    }
                    Pill("Show") { map.show(place.lat, place.lon, maxOf(map.zoom, 15f)) }
                }
            } else {
                Text("Your partner isn't sharing their location right now.", color = Palette.TextDim)
            }

            if (sharingUntil > System.currentTimeMillis()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("You're sharing until ${clock(context, sharingUntil)}", color = Me, modifier = Modifier.weight(1f))
                    SecondaryButton("Stop", color = Palette.Danger) {
                        ShareService.stop(context)
                        sharingUntil = 0L
                    }
                }
            } else if (canShare) {
                Text("Share your location for", color = Palette.Text, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, millis) in SHARE_OPTIONS) {
                        SecondaryButton(label, Modifier.weight(1f)) { share(millis) }
                    }
                }
            } else {
                Text("Pair with your partner to share locations.", color = Palette.TextDim)
            }

            SosButton(enabled = canShare, onSos = ::sos)
            note?.let { Text(it, color = Palette.TextDim, fontSize = 13.sp) }
            Row {
                Text(Tiles.ATTRIBUTION, color = Color.Gray, fontSize = 10.sp, modifier = Modifier.weight(1f))
                me?.let { Text("Me", color = Me, fontSize = 12.sp, modifier = Modifier.clickable { map.show(it.latitude, it.longitude, maxOf(map.zoom, 15f)) }) }
            }
        }
    }
}

/** Centres [content] on a point of the map. */
@Composable
private fun Marker(at: Offset, content: @Composable () -> Unit) {
    Box(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(0, 0) { placeable.place((at.x - placeable.width / 2f).roundToInt(), (at.y - placeable.height / 2f).roundToInt()) }
        },
    ) { content() }
}

@Composable
private fun MeDot() {
    Box(Modifier.size(20.dp).clip(CircleShape).background(Color.White).padding(3.dp).clip(CircleShape).background(Me))
}

@Composable
private fun PartnerAvatar(sos: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (sos) SosRed else Accent)
            .border(3.dp, Color.White, CircleShape),
    ) { Logo(Modifier.size(32.dp)) }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        color = Color.White,
        fontSize = 12.sp,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = Color.White,
        fontSize = 15.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Panel)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/** Must be held for [HOLD_MS], so a pocket or a stray tap can't send an SOS. */
@Composable
private fun SosButton(enabled: Boolean, onSos: () -> Unit) {
    var progress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (enabled) Color(0xFF4A1212) else Color(0xFF2A2A2A))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    val hold = scope.launch {
                        val start = withFrameMillis { it }
                        while (progress < 1f) {
                            progress = ((withFrameMillis { it } - start) / HOLD_MS.toFloat()).coerceAtMost(1f)
                        }
                        onSos()
                    }
                    tryAwaitRelease()
                    hold.cancel()
                    progress = 0f
                })
            },
    ) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress).background(SosRed))
        Text(
            if (progress > 0f) "Keep holding…" else "Hold for SOS",
            color = if (enabled) Color.White else Color.Gray,
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
        )
    }
}

private fun details(place: Place, me: Location?): String = buildList {
    if (me != null) {
        val meters = FloatArray(1).also { Location.distanceBetween(me.latitude, me.longitude, place.lat, place.lon, it) }[0]
        add(if (meters < 1000) "${meters.roundToInt()} m away" else "%.1f km away".format(meters / 1000))
    }
    if (place.battery >= 0) add("🔋 ${place.battery}%")
    add(ago(place.at))
}.joinToString(" · ")

private fun ago(at: Long): String {
    val seconds = ((System.currentTimeMillis() - at) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "just now"
        seconds < 3600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3600} h ago"
    }
}

private fun clock(context: android.content.Context, at: Long): String = DateFormat.getTimeFormat(context).format(Date(at))
