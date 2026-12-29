# Passband for Android

**A satellite ground station in your pocket.** Plug an RTL-SDR into your phone, tune around the band, see every satellite move across a live world map, and decode its pictures and telemetry right there on the phone.

<p>
  <img src="docs/track.png" width="270" alt="Live world map with satellites and the sky view below it">
  <img src="docs/radio.png" width="270" alt="Spectrum and waterfall of a simulated FM band, with the tuning controls">
  <img src="docs/satellite.png" width="270" alt="Satellite mode, ready to decode Meteor-M">
</p>

This is the phone version of [Passband](https://github.com/pahasara2003/passband), the ground station for your terminal. It runs the real decoding engine of [SatDump](https://github.com/SatDump/SatDump) on the phone itself. No computer, no internet connection needed while you receive.

> Passband is an independent project built on SatDump. It is not an official SatDump release.

## What you can do

### Track: every satellite, live

![The map across the whole screen](docs/map.png)

- **Live world map** with the satellites where they are right now. Drag it, pinch it, or fill the whole screen with it.
- **See which way they fly**: each satellite pulls a glowing tail that fades out behind it, and the one you pick shows its path ahead with arrows.
- **Sky view** of what is above you, with the path of the next pass.
- **Day and night** on the map, and the area on the ground that can see the satellite you picked.
- **Next passes** for your position: when each one rises, how high it gets, how long it lasts and which way it crosses.
- **All satellites in one timeline**: tap *All* to see every coming pass in order. Tap a pass for its path across your sky.
- **One tap to receive**: *Decode* or *Listen* tunes to the satellite and keeps correcting for Doppler shift.

Satellites on the map: Meteor-M2 3, Meteor-M2 4, ISS, SO-50, AO-73 (FUNcube-1), RS-44, AO-123 and KOSTKA. Orbits come from [CelesTrak](https://celestrak.org) and are kept on the phone, so tracking also works offline.

### Satellite: decode on the phone

<p>
  <img src="docs/meteor.jpg" width="400" alt="Storm clouds over the sea in visible light, received from Meteor-M2 3">
  <img src="docs/meteor-color.jpg" width="400" alt="The same clouds in false colour">
</p>

*Real pictures from a live Meteor-M2 3 pass, received and decoded on a phone. Cropped from the full pass.*

- **SatDump's decoders**: every signal type that SatDump can decode live, searchable by satellite or frequency.
- **Watch the picture arrive**: a Meteor LRPT image is drawn line by line during the pass, and the finished composites are built when it ends.
- **FUNcube telemetry**: the desktop Passband's own decoder, for AO-73 and its relatives.
- **Decode a recording**: open an IQ WAV file instead of using a dongle.
- **Keeps receiving in the background** while you use other apps.
- **A pass is not lost if the app closes early**: open it under *Saved passes* and Passband builds its pictures from what it had received.
- **Straight to your gallery**: every picture of a finished pass is saved there, in a folder of its own.

### Radio: listen to anything

- **Spectrum and waterfall** you can drag to tune, with an adjustable level range.
- **WFM, NFM, AM, USB, LSB and CW**, each with adjustable bandwidth, plus squelch and volume.
- **0.5 to 2000 MHz**, as far as your dongle reaches.
- **Full control of the dongle**: sample rates from 0.25 to 2.4 MS/s, gain, AGC, bias tee and ppm correction.
- **Built-in USB driver**: no extra driver app.
- **Or use the network**: connect to a dongle on another machine running `rtl_tcp`.

## Install

You need:

| | |
|---|---|
| **Phone** | Android 10 or newer with a 64-bit ARM processor (nearly every phone from recent years) |
| **Dongle** | An RTL-SDR (RTL2832U), such as the RTL-SDR Blog V3 |
| **Cable** | A USB OTG adapter, if the dongle does not fit your phone directly |
| **Antenna** | For 137 MHz weather satellites a V-dipole or QFH works well |

1. On your phone, download the `.apk` from the [latest release](https://github.com/pahasara2003/passband-android/releases/latest).
2. Open it. Android asks whether your browser may install apps: allow it, go back, and tap **Install**.
3. Play Protect may warn that it does not know the app, because it is not from the Play Store. Choose **More details**, then **Install anyway**.

Or from a computer with [adb](https://developer.android.com/tools/adb):

```bash
adb install passband-android-1.2.apk
```

No dongle yet? The map, the pass predictions and decoding from a recording all work without one.

## First steps

### Listen to a station

1. Plug in the dongle and allow Passband to use it when Android asks.
2. In **Radio**, press **Start**.
3. Drag the spectrum, or tap the frequency and type one. An FM broadcast station is a good first test.

### Receive a weather satellite

1. In **Track**, tap the pin icon at the bottom and set your position. **Use phone location** fills it in for you. It is only used on the phone.
2. Pick **Meteor-M2 3** or **Meteor-M2 4** and look for a pass that gets well above the horizon. Higher is easier.
3. Go outside with a clear view of the sky a few minutes early.
4. Press **Decode**. The picture starts to appear once the signal is locked.
5. When the satellite sets, press stop. Passband builds the finished pictures, keeps them under **Saved passes** and copies them to your gallery.

If your antenna needs power for an amplifier, turn on **Bias tee** in the radio settings. Leave it off otherwise.

### Use a dongle on another computer

Run `rtl_tcp -a 0.0.0.0` there. In the radio settings, set **Source** to **Network** and enter that computer's address and port (1234 by default). `rtl_tcp` has no password, so only do this on a network you trust.

## What is tested

Passband for Android is young, so here is an honest list:

| | |
|---|---|
| Satellite positions and passes | Match an independent orbit calculator |
| Meteor LRPT from a recording | Works: full pass decoded on a phone |
| Radio mode and decoding over `rtl_tcp` | Works with simulated signals |
| FUNcube telemetry | Works with a simulated signal |
| Decoding a live pass | Works: Meteor-M2 3 decoded on a phone |
| Other SatDump signals | Not tested on a phone |

If you try something from the last row, please [open an issue](https://github.com/pahasara2003/passband-android/issues) and say how it went!

Good to know:

- Building the pictures after a pass takes a few minutes and up to about 800 MB of memory.
- Fast signals such as HRPT may be too much for a phone. Passband says so when samples are lost.

## Privacy

There are no accounts, ads or analytics. Your position stays on the phone. Passband goes online only to fetch orbits from CelesTrak, and to reach an `rtl_tcp` server if you set one.

## Build it yourself

You need JDK 21, the Android SDK with NDK `30.0.16248370`, and [Rust](https://rustup.rs) for the orbit core.

```bash
rustup target add aarch64-linux-android
cargo install cargo-ndk

git clone https://github.com/pahasara2003/passband-android.git
cd passband-android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # where your SDK is
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

A build of your own is signed with your own key. Uninstall the released app before you install it, which also removes its saved passes.

Run the tests with `./gradlew testDebugUnitTest` and `cargo test` in `core/`.

### Where things are

| Folder | What is in it |
|---|---|
| `app/src/main/java` | The app: Kotlin and Jetpack Compose |
| `app/src/main/cpp/decoder` | The bridge to SatDump's engine, and the FUNcube decoder |
| `app/src/main/cpp/rtlsdr`, `libusb` | The USB driver |
| `app/src/main/jniLibs`, `assets/satdump` | SatDump 1.2.2 for Android, unmodified |
| `core` | Orbits, passes and Doppler: Rust |

[`app/src/main/cpp/README.md`](app/src/main/cpp/README.md) lists where the bundled code comes from.

## Thanks

- [SatDump](https://github.com/SatDump/SatDump) by Aang23 and contributors, which does the decoding
- [rtl-sdr](https://osmocom.org/projects/rtl-sdr/wiki), [rtl_tcp_andro](https://github.com/signalwareltd/rtl_tcp_andro-) and [libusb](https://libusb.info)
- [CelesTrak](https://celestrak.org) for the orbits and [Natural Earth](https://www.naturalearthdata.com) for the coastlines

## License

[GPL-3.0](LICENSE). Passband includes SatDump, which is under the same license.
