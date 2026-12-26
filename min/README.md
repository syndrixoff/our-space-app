# Sol

A private messenger for you and one contact, locked by a code. Built in Rust on the [Min SDK](https://github.com/syndrixoff/Min).

Messages, media, voice messages and calls go straight between the two devices over Tor, encrypted with the Signal protocol. There is no server that holds them. The security design follows [Crypto Pigeon](https://github.com/Mithunjagan/Crypto-pigeon).

**v0.1 alpha.** It has not had an outside security review.

## Build

Put this repository and Min side by side, as `Sol` and `Min`. `protoc` and a C compiler are needed too.

```sh
cd Sol/min
cargo run --release
```

On Linux, sound goes through PulseAudio or PipeWire. The key of Sol's data is kept in the system's key store: the Keystore on Android, the keyring on Linux.

### The APK for the website

A build from source needs no activation. The APK that the website gives out is built with the website's public key, and each download then works on one phone:

```sh
SOL_WEBSITE_KEY=VWh243tIPCHb3SsvE2+XGbKXjmgfdmskUGuoQJbcWDk= min bundle --android --arm64
```

## License

- Sol's own code, this folder, is under the [GNU General Public License, version 3](LICENSE).
- The Signal libraries it uses (`libsignal-protocol`, `libsignal-core`, `libsignal-debug`, `signal-crypto`, `spqr`) stay under the GNU **Affero** GPL, version 3. The GPL allows the two to be combined, and the Affero terms then also apply to the whole app: whoever gets it, or uses a changed version over a network, must be offered its source.
- `vendor/tor-dirmgr` is part of Arti, by The Tor Project, under MIT or Apache-2.0, with a changed storage part.
- The Kotlin app in the rest of this repository stays under the [GNU AGPL, version 3](../LICENSE).

By Mithun Kumar, with Haripriyan R and SYNDRIX.
