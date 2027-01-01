<img src="docs/logo.png" width="96" alt="Switchboard Remote logo: a gold patch cable shaped like an S on deep teal">

# Switchboard Remote

**Answer your switchboard agents from your phone.**

<p>
<img src="docs/phone-inbox.png" height="420" alt="The Inbox on a phone: three cards with option buttons">
<img src="docs/tablet-inbox.png" height="420" alt="The Inbox on a tablet: cards on the left, the selected ask's options on the right">
</p>

[switchboard](https://github.com/abhiroopb/switchboard) runs a team of AI coding agents on your laptop. They're good at working on their own. Every so often, though, one of them needs a decision, and that tends to happen right after you've left the desk.

So I built Switchboard Remote. It's the phone half of switchboard: answer an agent's question in line at the coffee shop, see what finished while you were out, nudge an agent that's heading the wrong way, or start a new one. It talks only to your own laptop, over your own [Tailscale](https://tailscale.com) network.

## How it fits with switchboard

- **switchboard runs on your laptop.** It's where the work happens. You chat with one lead agent, the Chief of Staff (CoS for short), and it hands each task to a worker: another agent that does that one task in its own terminal tab and reports back.
- **Switchboard Remote runs on your phone.** It holds no agents and does no work. It shows what's going on at the laptop and sends your answers back, the same answers you'd give sitting in front of it.
- **A small server connects the two.** It's part of switchboard from v1.1.0 (`system/scripts/inbox_server.py`) and runs on the laptop. The phone reaches it only through Tailscale, a private network between your own devices, so the laptop needs to be on, awake and signed in to Tailscale.

On your phone the app is called Switchboard.

## What you get

The app has four screens, picked from the bar at the bottom (a side rail on a tablet):

- **Inbox.** Three lists. **Needs you** holds the questions workers have asked you, each with its options as big rows and the worker's default marked. The worker keeps going on that default until you answer. Tap one to answer, with a few seconds to undo. **Done** shows the work that finished while you were away and what you picked on earlier questions. **To-do** is your switchboard to-do list: tick things off or add one by typing or speaking.
- **CoS.** Your chat with the Chief of Staff, the same conversation you'd have at the laptop: its replies, finished reports as compact cards, and a delivery status under each of your messages. You can attach up to 10 images. When you come back to it, it opens where you stopped reading, with a dashed line above what's new, and a round button takes you to the newest message. Your phone and tablet share that place through the laptop.
- **Workers.** Every worker on the laptop, whether it's running, idle or waiting on you, and for how long. Open one to read what it's doing and send it a correction mid-task when the laptop allows it, or tap **New worker** to start one from a short description of the task.
- **wmux.** For a Windows laptop: the terminal panes switchboard runs in ([wmux](https://wmux.org) is that terminal), with the text wrapped to the phone, a key row for menus and prompts, slash commands, and a message box that types into the pane you have open. The laptop does the typing, so it needs the phone server that ships with this version.

Plus the details that make it usable away from the desk:

- **Real notifications.** Android alerts you when something needs you, even with the screen off, with no third-party push service in the middle.
- **A built-in viewer.** Notes, comparison pages, images and PDFs your agents link to open inside the app, and the laptop decides what a device may see.
- **Phone and tablet layouts.** A bottom bar on a phone, a side rail with list and detail on a tablet, and light and dark themes that follow the system.

## Who it's for

People who run [switchboard](https://github.com/abhiroopb/switchboard) on a laptop and want to keep it moving while they're out. On its own, the app has nothing to talk to.

## Try it

You need:

- **switchboard on your laptop,** v1.1.0 or later, which includes the Inbox server. On Windows, its optional [remote access setup](https://github.com/abhiroopb/switchboard/blob/main/docs/remote-access.md) installs Tailscale, shares the server on your tailnet and pairs the phone for you.
- **Tailscale on both devices,** signed in to the same account, with the laptop sharing the Inbox server on your Tailscale network: `tailscale serve --bg --https=8443 http://127.0.0.1:9791`.
- **An Android phone or tablet** on Android 10 or later. An iPhone and iPad version exists as source code you build yourself, covered under [iPhone and iPad](#iphone-and-ipad).

Then:

1. **Install.** Download [`switchboard.apk`](https://github.com/abhiroopb/switchboard-remote/releases/latest/download/switchboard.apk) from the [latest release](https://github.com/abhiroopb/switchboard-remote/releases/latest) and open it on your phone. For updates, add `https://github.com/abhiroopb/switchboard-remote` to [Obtainium](https://github.com/ImranR98/Obtainium).
2. **Pair.** On the laptop, in your switchboard folder and in your own terminal, run `python system/scripts/inbox_server.py pair` (add `--label "Samsung Tab"` for a second device). Pairing refuses to run from an agent's terminal and asks you to type yes. It prints a QR code and a one-time code that's good for 10 minutes and 5 tries.
3. **Scan.** In the app, tap **Scan the QR code**, check the code matches the laptop, and tap **Pair**. Nothing to type.
4. **Let it run.** Allow notifications when Android asks, and let the app run in the background ("Battery: keep running" in the menu) so alerts arrive with the screen off.

The wmux screen pairs separately with wmux's own code: in wmux on the laptop, open Settings, Remote, Pair a device, then tap the QR button in the app's wmux screen and scan it.

## How it stays private

The short version: the app talks only to your laptop, only over Tailscale, and only after it's been paired.

- **Tailscale only.** It accepts only Tailscale `*.ts.net` addresses over HTTPS that resolve to Tailscale addresses. No cleartext.
- **Paired devices only.** The laptop answers only requests that arrive through `tailscale serve` from a signed-in Tailscale user, carrying the cookie the device got when it paired. The laptop keeps only a hash of that cookie, allows two named devices, and can revoke either.
- **The cookie stays in the app.** It lives in private app storage and is sent only on the app's own requests, never from a web view.
- **A confirm step before every send.** Answers and new workers show you what will go first. The laptop checks the question again on its side and refuses one that changed in the meantime.
- **Limits on new workers.** Starting one needs a paired, unlocked device, is capped at five an hour, and is logged on the laptop without its text. A task description that tries to grant extra permissions is refused: those need you at the laptop.
- **App lock.** Fingerprint, face or PIN on every cold start and after 5 minutes away. With the lock on, the app is hidden in recent apps, and a notification tap goes through the unlock first.
- **Quiet notifications.** An alert shows the project and a one-line summary with names, numbers, links and paths taken out. A project you've marked private, or anything about money, accounts, identifiers or secrets, says only "needs you". The lock screen shows the title only.
- **Script only where needed.** The viewer runs with JavaScript off and loads only your laptop's address. Only the wmux screen runs script, and only for the laptop's own wmux address on port 443.
- **Nothing secret in the APK.** The laptop's address comes from the QR code, and Android backup and device transfer are off.
- **The laptop decides what leaves it.** Chats and worker lists carry visible text only, with keys and private projects hidden before they're sent. A blocked file shows "Not available on the phone".

## Under the hood

Kotlin and Jetpack Compose for Android, and SwiftUI for iOS.

### Signing certificate

The release APK's SHA-256 fingerprint (`apksigner verify --print-certs switchboard.apk`):

```
C2:F1:29:77:2F:B3:CC:0D:5D:41:DB:70:9F:E3:04:E9:39:22:D6:77:15:4C:56:8E:21:66:C7:0D:D1:35:24:0E
```

### Build it

You need JDK 17 and the Android SDK (platform 36).

```
./gradlew testReleaseUnitTest assembleRelease
```

Release builds are signed with the build machine's debug keystore, so an APK you build won't update the published one in place. Before publishing, run `scripts/release-check.sh <apk>` on the exact APK. It refuses a test or preview build (a test build skips the app lock), a debuggable or test-only build, any certificate but the one above, a signature without scheme v2 or v3, a targetSdk below 35, cleartext traffic (in the manifest or the network security config), trust in user-added certificates, any permission not on its list, and a version name that is already published or older than the newest one. It reads the published versions from this project's tags, so run it before the tag is made. `scripts/test-release-check.sh <apk>` tests that part.

The build is reproducible on the release machine: the same commit, with the same JDK, Android Gradle plugin, build tools and keystore, gives the same APK byte for byte. Anyone else gets the same files inside the APK and a different signature.

`assembleDebug` builds a preview ("Switchboard preview") that installs beside the real app and shows made-up sample data, handy for design work with no laptop.

Install over adb with `scripts/device.sh` rather than a plain `adb install`, which installs for every Android user on the device and leaves an unpaired copy in a Private space or work profile. `preview-off` removes the preview, and `check` fails unless exactly one copy of the app is installed.

### iPhone and iPad

The `ios/` folder holds a SwiftUI version with the same four screens: the Inbox with option rows, undo and swipes, the CoS chat, Workers with mid-task corrections and New worker, and a wmux screen that stays a demo on iOS. It's source only: there's no App Store or TestFlight build, so build it with Xcode. Until it's paired it runs on made-up sample data.

<p>
  <img src="docs/ios/iphone-inbox.png" width="23%" alt="iPhone demo: the Inbox with option rows">
  <img src="docs/ios/iphone-ask.png" width="23%" alt="iPhone demo: a question's full page">
  <img src="docs/ios/iphone-cos.png" width="23%" alt="iPhone demo: the CoS chat">
  <img src="docs/ios/iphone-workers.png" width="23%" alt="iPhone demo: the Workers list">
</p>
<p>
  <img src="docs/ios/ipad-inbox.png" width="60%" alt="iPad demo: the Inbox and a question side by side">
  <img src="docs/ios/iphone-pairing.png" width="23%" alt="iPhone: pairing with the laptop in Settings">
</p>

To pair it, run `python system/scripts/inbox_server.py pair` on the laptop, in your own terminal. It prints a one-time pairing link, good for 10 minutes and 5 tries. Open that link on the iPhone or iPad, or copy it and tap **Paste** then **Pair** in the app's Settings, with Tailscale on for both. Once paired, the Inbox, CoS and Workers screens follow the laptop live while the app is open. The same rules hold: tailnet only, and the cookie stays in this device's Keychain. On iOS the app also never follows a redirect.

Two things work differently on iOS:

- **No alerts in the background.** iOS closes a request held open in the background, so the app updates only while it's open. Background alerts would need Apple's push service and a paid developer account.
- **No screenshot blocking.** iOS can only blur the app in the app switcher.

To build it:

1. On a Mac, install Xcode 26. The app runs on iOS 17 or later.
2. Open `ios/Switchboard.xcodeproj`, pick an iPhone or iPad simulator, and press Run. The simulator needs no Apple account.

The project is generated from `ios/project.yml` by [XcodeGen](https://github.com/yonaskolb/XcodeGen), so edit that file and run `xcodegen generate` in `ios/` rather than changing the project in Xcode. The laptop's JSON, pairing links, sample data and list logic live in the `ios/SwitchboardKit` Swift package, which also builds and tests on Linux (`swift test`). GitHub Actions builds the app and runs its tests on an iPhone and an iPad simulator on every change to `ios/`.

Every name and ask in the screenshots is made up.

## License

MIT
