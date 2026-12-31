# Our Space: how to install and pair (v0.1 alpha)

This is a test version, built by the app's developer and not yet audited. Don't rely on it yet for anything that
truly has to stay secret, and **in an emergency call 112 directly**: SOS is a help, not a guarantee.

## Install

**Each of you downloads your own copy**, signed in, from https://www.syndrix.tech/couplesapp/test. A download works on one
phone: sending the file to your partner won't work, because it's already used on yours.

If you have 0.3.0 from syndrix.tech, install v0.1 alpha over it: it is newer, only the numbering started again. If you two
are paired already, nothing changes. To pair again, both phones need v0.1 alpha. A build that came from somewhere else is
signed with another key, and Android won't install this one over it.

1. Open the page on your phone, download the file and open it.
2. Android asks to allow installing from this source: allow it. If Play Protect warns about an unknown app, choose
   "Install anyway" (it warns because the app hides itself and runs Tor).
3. Updating later: install the new APK over the old one. Never uninstall first: that deletes your chats.

## First start

It opens as a calculator, and nothing on it says otherwise. **Type `123456` and press `=` to start the setup.** That works only
until you have set your own code. Then follow the steps: choose the secret code that opens your space, and a
passphrase of at least 12 characters (a few words are easiest), then a fingerprint if you want one, and what the app looks like from outside. Don't forget the passphrase:
nobody can recover it, and the fingerprint doesn't replace it everywhere.

Then the app checks your download once, over Tor. Stay online and keep the screen open: it can take a few minutes.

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
- **Mochi** (the pet) can be shown in 3D (menu on her screen). If the phone is short of memory she uses her built-in lines.
  She notices the chat's mood (tense, low, loving, cheerful; never your words): the same menu turns that off.
- **Disappearing mode** (the ghost at the top of the chat): words and photos that are never saved on either phone and go
  a while after they're read. A restart, a full lock, or Android closing the app ends them too, even unread.
- **Lock when put down** (on): lay the phone flat and still for 5 seconds and it's a calculator again. Settings turns it off.
- **Catch who's peeking** (off until you turn it on in Settings): 3 wrong codes in a row take a front-camera photo and
  send it to your partner.
- **Backup** (Settings): one encrypted file to keep anywhere. It opens only in this app, with your passphrase and code. On
  a new phone, pair first, then restore.
- **New phone, old one still here?** On the new one choose "Move here" in the setup; on the old one open Settings → Move to a new
  phone and scan the code. No pairing again.
- **Panic code** (Settings): typed instead of your code, it erases everything in the app at once. It cannot be undone.
- **Photos** never go to your gallery by themselves. "+" → "Camera" uses the app's own camera.
- Leaving the app locks it at once (back to the calculator). That's on purpose.

## Source code

The app uses Signal's encryption library (libsignal), which is AGPL-3.0: the source code of this
version is on the app's page, https://www.syndrix.tech/couplesapp/test.

Published by SYNDRIX.
