# PM OS Inbox

A small Android app for a self-hosted "waiting on you" inbox that a laptop serves over [Tailscale](https://tailscale.com). It does two things:

- **Shows the inbox.** The laptop's inbox page (each ask's summary, its labelled options, the exact reply each one sends, a confirm screen before every send, and a free-text answer) opens inside the app.
- **Notifies you.** When the laptop has something new for you, the phone shows a normal Android notification, even with the screen off.

There is no third-party push service. The app holds one request open to the laptop over the tailnet; the laptop answers when there is news, or after 50 seconds with nothing, and the app asks again.

## Install

Android 10 (API 29) or later, with the Tailscale app signed in to the same tailnet as the laptop.

### Download the APK

Download [`pm-os-inbox.apk`](https://github.com/abhiroopb/pm-os-inbox/releases/latest/download/pm-os-inbox.apk) from the [latest release](https://github.com/abhiroopb/pm-os-inbox/releases/latest) and open it on your phone.

The release APK's signing certificate has this SHA-256 fingerprint (`apksigner verify --print-certs pm-os-inbox.apk`):

```
C2:F1:29:77:2F:B3:CC:0D:5D:41:DB:70:9F:E3:04:E9:39:22:D6:77:15:4C:56:8E:21:66:C7:0D:D1:35:24:0E
```

### Keep it updated with Obtainium

1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Tap **Add App**, paste `https://github.com/abhiroopb/pm-os-inbox`, and tap **Add**.
3. Obtainium checks for new releases in the background and offers each update.

## Pair the phone

1. On the laptop, in your own terminal, run `python system/scripts/inbox_server.py pair`. It prints a QR code and a one-time code that is good for 10 minutes and 5 tries.
2. In the app, tap **Scan the QR code** and point the camera at it (or open the one-time `pmosinbox://pair?...` link it prints).
3. Check the code the app shows matches the laptop, then tap **Pair**. Nothing is typed.

Allow notifications when Android asks, and let the app run in the background ("Battery: keep running" in the menu), so notifications arrive with the screen off.

## Security

- **Tailnet only.** The app accepts only Tailscale MagicDNS hosts (`*.ts.net`) over HTTPS, with the system's certificate authorities and no cleartext.
- **Paired phone only.** The laptop answers only requests that come through `tailscale serve` with a signed-in Tailscale user and the cookie this phone received when it paired. The laptop keeps only a hash of that cookie, and can revoke the phone.
- **A confirm screen before every send.** Tapping an option opens a screen that repeats the exact reply and what it will do. Only its Send button changes anything, and the laptop re-checks the ask before it delivers.
- **No secrets in the APK.** The app is generic: the laptop address comes from the QR code, and the pairing cookie lives in the app's private storage. Backups and device transfer are turned off, so the cookie never leaves the phone.
- **No script.** The inbox page runs with JavaScript turned off, and the app's web view loads only the paired inbox address.
- **Notifications stay private on the lock screen.** The lock screen shows only "something needs you"; the detail shows once the phone is unlocked.

## Build

JDK 17 and the Android SDK (platform 36).

```
./gradlew testReleaseUnitTest assembleRelease
```

Release builds are signed with the build machine's debug keystore, so an APK built elsewhere will not update the published one in place.

## License

MIT
