# Pocket Calc: how to install and pair (test version 0.2.0)

This is a test version, built by the app's developer and not yet audited. Don't rely on it yet for anything that
truly has to stay secret, and **in an emergency call 112 directly**: SOS is a help, not a guarantee.

## Install

1. Copy `PocketCalc-0.2.0.apk` to your phone and open it.
2. Android asks to allow installing from this source: allow it. If Play Protect warns about an unknown app, choose
   "Install anyway" (it warns because the app hides itself and runs Tor).
3. Updating later: install the new APK over the old one. Your chats stay.

## First start

It looks and works like a calculator. Follow the setup: choose the secret code that opens your space, and a
passphrase. Don't forget the passphrase: nobody can recover it.

**Let it run in the background**, or messages and calls only arrive while the app is open:
Settings → Apps → Pocket Calc → Battery → "Unrestricted" (on vivo: "Allow background activity" / no restrictions).
The app asks for this after pairing; say yes.

## Pair with your partner (once, each of you)

Each app pairs with exactly one partner.

**Together in person:** both open **Pair**. One shows the QR code, the other taps "Scan".

**Far apart:**
1. Both open the app, unlock, and open **Pair**. Wait until your code shows (up to a minute while Tor starts).
2. One of you taps **"Send"** and sends the code on WhatsApp (or any app).
3. **Come straight back to the Pair screen and keep it open, screen on.** The app stays unlocked for 2 minutes
   while you send it.
4. The other pastes the code. Their phone keeps trying for up to 3 minutes: be patient the first time.
5. Tap **Accept** when asked.
6. Both: compare the **safety number** on a normal phone call. Only confirm if it matches.

## Good to know

- **Messages** take 1-2 seconds once both phones are connected; the very first one after opening can take up to a
  minute while Tor finds the other phone. If the header says the other phone isn't reachable, it's asleep or offline:
  messages go the moment it's back.
- **Calls**, voice and video, go straight between your phones when your networks allow it, so your partner's phone learns
  your IP address. Turn off direct calls in Settings to use Tor instead (about 1 second of delay, and poor video). The
  call screen shows which. If only one of you uses Tor, that person is asked before a call goes direct.
- **SOS** (map screen, hold the button): also set **"Add an SMS backup for SOS"** with your partner's number. If the
  SOS hasn't arrived over the internet in 15 seconds, a plain SMS with your location goes too.
- **Formatting** in chat: `*bold*`, `_italic_`, `~strike~`, `` `mono` ``.
- **Mochi** (the pet) can be shown in 3D (menu on her screen). Her AI voice needs a 400 MB file copied with a computer;
  without it she talks with her built-in lines.
- Leaving the app locks it at once (back to the calculator). That's on purpose.

## Source code

The app uses Signal's encryption library (libsignal), which is AGPL-3.0: if you'd like the source code of this
version, ask the person who gave you the app.
