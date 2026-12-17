# Tabside for Android

The tablet side of Tabside, which turns an Android tablet into a touch screen for a Mac. Plain Java; the only library is the QR reader from ZXing, in `third_party/`.
Every push builds the app in two versions. Install one of them; they are the same app.

- [Tabside-Gestures.apk](../../releases/latest/download/Tabside-Gestures.apk) can send **every** gesture to the Mac, three-finger swipes included.
- [Tabside.apk](../../releases/latest/download/Tabside.apk) is for tablets that refuse the first one. Swipe on the handle at the left edge instead of with three fingers.

## Connect

Open the app and tap *Scan the QR code*, then point the tablet at the Tabside window on the Mac. The tablet's own camera app opens the
link in a browser instead, because it cannot know about this app.

## Why two

Android gives an app the first say over touches only through an accessibility service, which you switch on yourself in Settings
(`Catcher.java`, Android 14 or later). Tabside's works only while the Mac's picture is in front, and cannot read other apps. In some countries, India among them,
Google Play Protect refuses downloaded apps that contain such a service, because scam apps misuse it.

If the switch in Settings is greyed out: App info, the three dots, *Allow restricted settings*.

## Updates

Android installs an update only if it is signed with the same key. Without a `KEYSTORE_B64` secret in this repository every build gets a new
key, and the old app has to be uninstalled first. The key itself must never be committed here.
