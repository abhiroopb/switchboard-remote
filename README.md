# PM OS Remote

An Android phone console for a self-hosted assistant setup on a laptop, reached over [Tailscale](https://tailscale.com). (It was called PM OS Inbox up to 1.0; the package id is unchanged, so it updates in place.) Four tabs:

- **Inbox.** The laptop's "waiting on you" page: each ask's summary, its labelled options, the exact reply each one sends, a confirm screen before every send, and a free-text answer. The app opens here.
- **CoS.** A native chat with the laptop's coordinating agent session: its replies as formatted text (bold, lists, code, links) beside your messages, newest at the bottom, updating live, with a normal text box and the phone keyboard. A message waits as "queued, CoS is busy" until the agent is free; it is never typed over a draft.
- **Workers.** Every agent tab on the laptop: name, Running / Idle / Waiting on you, what it is doing now, its task and how long it has run. Pull to refresh; tap one for its latest report and recent messages, read only.
- **wmux.** The laptop's wmux remote console page, with pinch zoom, a text-size control, and a compose bar that types with the phone keyboard into the focused pane.

Links to notes, comparison pages, images and PDFs open in the app's own viewer (the laptop decides what the phone may see); web links open in the phone's browser. When the laptop has something new, the phone shows a normal Android notification, even with the screen off. There is no third-party push service: the app holds one request open to the laptop over the tailnet.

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

The wmux tab pairs on its own, from wmux's own pairing QR code: in wmux on the laptop, Settings, Remote, Pair a device; then in the app's wmux tab, tap **Pair wmux** and scan it.

Allow notifications when Android asks, and let the app run in the background ("Battery: keep running" in the menu), so notifications arrive with the screen off.

## Security

- **Tailnet only.** The app accepts only Tailscale MagicDNS hosts (`*.ts.net`) over HTTPS, with the system's certificate authorities and no cleartext.
- **Paired phone only.** The laptop answers only requests that come through `tailscale serve` with a signed-in Tailscale user and the cookie this phone received when it paired. The laptop keeps only a hash of that cookie, and can revoke the phone.
- **A confirm screen before every send.** Tapping an option opens a screen that repeats the exact reply and what it will do. Only its Send button changes anything, and the laptop re-checks the ask before it delivers.
- **No secrets in the APK.** The app is generic: the laptop address comes from the QR code, and the pairing cookie lives in the app's private storage. Backups and device transfer are turned off, so the cookie never leaves the phone.
- **App lock.** Fingerprint, face or the phone's PIN on every cold start and after 5 minutes in the background (Settings in the menu: on or off, and the timeout). With the lock on, notifications say only "Something needs you" and the app's screen is hidden from the recent-apps view; opening a notification shows the lock first.
- **No script where it is not needed.** The inbox and the viewer run with JavaScript off and load only the paired inbox address. Only the wmux tab runs script, and only for the laptop's own wmux address on port 443; any other link leaves through the app's link router.
- **The laptop decides what leaves it.** Chat turns and worker rows carry only visible text, with keys, private identifiers and private projects hidden on the laptop before they are sent. Files are served only from the laptop's notes folder, never from private, ignored or hidden folders, and never a file that holds a private identifier or key. A refusal shows "Not available on the phone".
- **Sends are deliberate.** A chat message needs the app's own header and JSON body, so a web page cannot send one; the laptop types it through a guard that never types over a draft and defuses leading command characters.

## Build

JDK 17 and the Android SDK (platform 36).

```
./gradlew testReleaseUnitTest assembleRelease
```

Release builds are signed with the build machine's debug keystore, so an APK built elsewhere will not update the published one in place.

## License

MIT
