package app.pocketcalc.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.press

/** Hidden settings, reached by tapping the heart on the chat screen five times. */
@Composable
fun SettingsScreen(
    disguise: Disguise,
    onDisguiseChange: (Disguise) -> Unit,
    hasCustomVideo: Boolean,
    onChooseVideo: () -> Unit,
    onDefaultVideo: () -> Unit,
    onImportChats: () -> Unit,
    onChangeCode: () -> Unit,
    onChangePassphrase: () -> Unit,
    onLock: () -> Unit,
    onLockFully: () -> Unit,
    alertsOn: Boolean,
    onAlerts: () -> Unit,
    runsInBackground: Boolean,
    onAllowBackground: () -> Unit,
    liveShared: Boolean,
    onLiveShared: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle("Settings", onBack)
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
            ) {
                SectionLabel("Disguise")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("What this app looks like on your home screen. A new icon appears once you leave the app.", color = Palette.TextDim, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (option in Disguise.entries) DisguiseTile(option, option == disguise, Modifier.weight(1f)) { onDisguiseChange(option) }
                    }
                }

                SectionLabel("Privacy & security")
                GlassCard(Modifier.fillMaxWidth(), padding = 6.dp) {
                    Row(Modifier.fillMaxWidth()) {
                        Setting("Secret code", "The digits you type on the calculator, then =.", Modifier.weight(1f), onClick = onChangeCode)
                    }
                    Divider()
                    Setting("Passphrase", "Unlocks your messages after a restart or Lock fully.", onClick = onChangePassphrase)
                    Divider()
                    Setting(
                        "Online, typing & seen",
                        "Share them with your partner. Off means neither of you sees the other's.",
                        trailing = {
                            Switch(
                                checked = liveShared,
                                onCheckedChange = onLiveShared,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        },
                        onClick = { onLiveShared(!liveShared) },
                    )
                }

                SectionLabel("Messages & alerts")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Messages keep arriving while the app is closed, with an alert that only says \"${stringResource(disguise.alert)}\", " +
                            "until you Lock fully or restart the phone.",
                        color = Palette.TextDim,
                        fontSize = 14.sp,
                    )
                    Status("Alerts", alertsOn, "Turn on", onAlerts)
                    Status("Runs in the background", runsInBackground, "Allow", onAllowBackground)
                    Text(
                        "Vivo, Xiaomi and Oppo: also allow ${stringResource(disguise.label)} in phone Settings → Battery.",
                        color = Palette.TextFaint,
                        fontSize = 12.sp,
                    )
                }

                SectionLabel("Look & data")
                GlassCard(Modifier.fillMaxWidth(), padding = 6.dp) {
                    Setting(
                        "Welcome video",
                        if (hasCustomVideo) "Your own video plays once when you open the app." else "The eyes play once when you open the app.",
                        onClick = onChooseVideo,
                    )
                    if (hasCustomVideo) {
                        Divider()
                        Setting("Use the default eyes", "Go back to the built-in welcome.", onClick = onDefaultVideo)
                    }
                    Divider()
                    Setting("Import chat history", "From WhatsApp or Instagram, each message at its original time.", onClick = onImportChats)
                }

                SectionLabel("Lock")
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Lock now: back to the disguise; your code opens it again. Lock fully: also forgets the keys, so the passphrase is needed next time.",
                        color = Palette.TextDim,
                        fontSize = 14.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SecondaryButton("Lock now", Modifier.weight(1f), onClick = onLock)
                        SecondaryButton("Lock fully", Modifier.weight(1f), color = Palette.Danger, onClick = onLockFully)
                    }
                }
            }
        }
    }
}

@Composable
private fun DisguiseTile(option: Disguise, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val lit by animateFloatAsState(if (selected) 1f else 0f, label = "tile")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.PlumHigh)
            .border(2.dp, Palette.Rose.copy(alpha = lit), RoundedCornerShape(20.dp))
            .press(scale = 0.96f, onClick = onClick)
            .padding(vertical = 16.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(if (selected) LoveGradient else androidx.compose.ui.graphics.SolidColor(Palette.Glass)),
        ) {
            Image(painterResource(option.statusIcon), null, colorFilter = ColorFilter.tint(Color.White), modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(option.label), color = Palette.Text, fontWeight = FontWeight.Bold)
        Text(if (selected) "In use" else "Tap to use", color = if (selected) Palette.Rose else Palette.TextFaint, fontSize = 12.sp)
    }
}

/** One setting: title, a line of explanation, and either a control or a chevron. */
@Composable
private fun Setting(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .press(scale = 0.98f, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(description, color = Palette.TextDim, fontSize = 13.sp)
        }
        Spacer(Modifier.width(10.dp))
        if (trailing != null) trailing() else Text("›", color = Palette.TextFaint, fontSize = 26.sp)
    }
}

/** Whether something is on, with a one-tap fix when it isn't. */
@Composable
private fun Status(name: String, on: Boolean, fix: String, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (on) Palette.Mint else Palette.Peach))
        Spacer(Modifier.width(10.dp))
        Text(name, color = Palette.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (on) {
            Text("On", color = Palette.Mint, fontWeight = FontWeight.Bold)
        } else {
            Text(
                fix,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(LoveGradient).press(onClick = onFix).padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).alpha(0.6f).background(Palette.Stroke))
}
