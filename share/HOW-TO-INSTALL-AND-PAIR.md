# Pocket Calc: how to install and pair (test version 0.3.0)

This is a test version, built by the app's developer and not yet audited. Don't rely on it yet for anything that
truly has to stay secret, and **in an emergency call 112 directly**: SOS is a help, not a guarantee.

## Install

**Which file?**
- `PocketCalc-0.3.0-complete.apk` (about 1 GB): everything inside, Mochi's AI brain too. Use this the first time. Have
  about 3 GB free.
- `PocketCalc-0.3.0-update.apk` (34 MB): the same app without the brain. For phones that already unpacked it, or if you
  don't want it: she then talks with her built-in lines.

**If you have 0.2.0, update both phones.** It could show your passphrase while you typed it, and let the phone's
password manager offer to save it.

1. Copy the file to your phone (cable, Google Drive, Quick Share) and open it.
2. Android asks to allow installing from this source: allow it. If Play Protect warns about an unknown app, choose
   "Install anyway" (it warns because the app hides itself and runs Tor).
3. Updating later: install the new APK over the old one. Never uninstall first: that deletes your chats. With an
   update installed over the complete file, the app shrinks from about 2 GB to 1 GB, and Mochi keeps her brain.
4. Open Mochi's screen once and give her half a minute: she unpacks her brain the first time.

## First start

It looks and works like a calculator. Follow the setup: choose the secret code that opens your space, and a
passphrase. Don't forget the passphrase: nobody can recover it.

**Let it run in the background**, or messages and calls only arrive while the app is open:
Settings → Apps → Pocket Calc → Battery → "Unrestricted" (on vivo: "Allow background activity" / no restrictions).
The app asks for this after pairing; say yes.

## Pair with your partner (once, each of you)

Each app pairs with exactly one partner.

**Together in person:** both open **Pair**. One shows the QR code, the other taps "Scan their QR code".

**Far apart:**
1. Both open the app, unlock, and open **Pair**. Wait until your code shows (up to a minute while Tor starts).
2. One of you taps **"Send it to them"** and sends the code on WhatsApp (or any app).
3. **Come straight back to the Pair screen and keep it open, screen on.** The app stays unlocked for 2 minutes
   while you send it.
4. The other pastes the code. Their phone keeps trying for up to 3 minutes: be patient the first time.
5. Tap **Accept** when asked.
6. Both: compare the **safety number** on a normal phone call. Only confirm if it matches.

## Good to know

- **Messages** take 1-2 seconds once both phones are connected; the very first one after opening can take up to a
  minute while Tor finds the other phone. If the header says the other phone isn't reachable, it's asleep or offline:
  messages go the moment it's back.
- **Calls** go straight between the phones when your networks allow it (fast, clear; your partner's phone learns
  your IP address), otherwise over Tor (slower: about 1 second of delay). The call screen shows which.
- **SOS** (map screen, hold the button): also set **"Add an SMS backup for SOS"** with your partner's number. If the
  SOS hasn't arrived over the internet in 15 seconds, a plain SMS with your location goes too.
- **Formatting** in chat: `*bold*`, `_italic_`, `~strike~`, `` `mono` ``.
- **Mochi** (the pet) can be shown in 3D (menu on her screen). If the phone is short of memory she uses her built-in lines.
  She notices the chat's mood (tense, low, loving, cheerful; never your words): the same menu turns that off.
- **Disappearing mode** (the ghost at the top of the chat): words and photos that are never saved on either phone and go
  a while after they're read. A restart, a full lock, or Android closing the app ends them too, even unread.
- **Lock when put down** (on): lay the phone flat and still for 5 seconds and it's a calculator again. Settings turns it off.
- **Catch who's peeking** (off until you turn it on in Settings): 3 wrong codes in a row take a front-camera photo and
  send it to your partner.
- **Backup** (Settings): one encrypted file to keep anywhere. It opens only in this app, with your passphrase and code. On
  a new phone, pair first, then restore.
- **Photos** never go to your gallery by themselves. "+" → "Take a photo" uses the app's own camera.
- Leaving the app locks it at once (back to the calculator). That's on purpose.

## Source code

The app uses Signal's encryption library (libsignal), which is AGPL-3.0: if you'd like the source code of this
version, ask the person who gave you the app.
