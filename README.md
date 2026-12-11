<img src="docs/logo.png" width="96" alt="Switchboard logo: a gold patch cable shaped like an S on deep teal">

# Switchboard

An Android phone and tablet console for a self-hosted assistant setup on a laptop, reached over [Tailscale](https://tailscale.com). It was called PM OS Remote up to 1.1 and PM OS Inbox up to 1.0. The package id is unchanged, so it updates in place. Four tabs:

- **Inbox.** Two sections with counts, Needs you and Done for you, plus a Dismissed filter. Needs you holds only what waits on you, the same list the laptop's assistant shows: open worker questions, open rulings and go asks, and reminders that went out. Finished reports and questions a worker settled with its default are in Done for you; follow-up steps and due to-dos stay on your to-do list and are counted under the list. A question card gives the situation in a sentence or two and every option as a full-width row: a bold label, what it does, and "Recommended" with its reason on the lean. Tap an option to send it: the line shows with Undo for 4 seconds, then it goes. Tap the card for a full-screen page with the whole question and a composer like the CoS one. Swipe left to dismiss (the worker keeps its default, and the question stays answerable under Dismissed), right for later (back in 3 hours), each with Undo. A Done for you card is a finished report's title, summary and links.
- **CoS.** A native chat built from the CoS session: its replies, your prompts, reports as compact cards and one quiet line for the tools a turn ran. The last list shows at once from this device while the live one loads; scroll up for older turns. Your message shows as "Sending", then "Delivered", then "In CoS". It is never typed over a turn or a draft, and the composer keeps its focus and draft across refreshes. Up to 10 images per message.
- **Workers.** Every agent tab on the laptop: Running, Idle or Waiting on you, what it is doing and how long it has run. Tap one for the same chat view of its session, with a composer that steers its task when the laptop allows it, and its latest report on request. **New worker** starts one: a brief, an optional workstream, a confirm step.
- **wmux.** The laptop's wmux remote console page, with pinch zoom, a text-size control and a compose bar that types with the device keyboard into the focused pane.

Phones get a bottom navigation bar. Tablets get a navigation rail with the list and the detail side by side. Dark and light themes follow the system.

An iPhone and iPad version is in `ios/` (see [iPhone and iPad](#iphone-and-ipad)).

<p>
<img src="docs/phone-inbox.png" height="420" alt="The Inbox on a phone: three cards with option buttons">
<img src="docs/tablet-inbox.png" height="420" alt="The Inbox on a tablet: cards on the left, the selected ask's options on the right">
</p>

Links to notes, comparison pages, images and PDFs open in the app's own viewer (the laptop decides what a device may see). Web links open in the browser. When the laptop has something new, Android shows a normal notification, even with the screen off. There is no third-party push service: the app holds one request open to the laptop over the tailnet.

## Install

Android 10 (API 29) or later, with the Tailscale app signed in to the same tailnet as the laptop.

### Download the APK

Download [`switchboard.apk`](https://github.com/abhiroopb/switchboard-remote/releases/latest/download/switchboard.apk) from the [latest release](https://github.com/abhiroopb/switchboard-remote/releases/latest) and open it on the device.

The release APK's signing certificate has this SHA-256 fingerprint (`apksigner verify --print-certs switchboard.apk`):

```
C2:F1:29:77:2F:B3:CC:0D:5D:41:DB:70:9F:E3:04:E9:39:22:D6:77:15:4C:56:8E:21:66:C7:0D:D1:35:24:0E
```

### Keep it updated with Obtainium

1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Tap **Add App**, paste `https://github.com/abhiroopb/switchboard-remote`, and tap **Add**.
3. Obtainium checks for new releases in the background and offers each update.

#### An entry added before the rename

Switchboard was first released as PM OS Inbox, then PM OS Remote, from the `pm-os-inbox` repository. An Obtainium entry added then still gets updates, because GitHub redirects the old address. But it keeps the old name in Obtainium's list: Obtainium renames an entry only when it installs the app itself or checks that one app, and never during its background checks. To fix the name and the address:

1. In Obtainium, open **Settings**, find the GitHub section, and turn on **Check if repository was moved**.
2. Open the old entry and tap the refresh button. A **Repository moved** card appears. Tap **Update URL**.
3. The entry now reads **Switchboard** and tracks `switchboard-remote`. You can turn the setting from step 1 off again.

The package id (`app.pmosinbox`) and the signing key never changed, so this updates the existing install in place. Nothing needs to be uninstalled.

## Pair a device

1. On the laptop, in your own terminal, run `python system/scripts/inbox_server.py pair --label Pixel` (or `--label "Samsung Tab"` for the tablet). It prints a QR code and a one-time code that is good for 10 minutes and 5 tries.
2. In the app, tap **Scan the QR code** and point the camera at it (or open the one-time `pmosinbox://pair?...` link it prints).
3. Check the code the app shows matches the laptop, then tap **Pair**. Nothing is typed.

The wmux tab pairs on its own, with wmux's own pairing code: in wmux on the laptop, Settings, Remote, Pair a device. Then either tap the QR button in the app's wmux tab and scan it, or, with the device on `adb`, run `python system/scripts/wmux_app_pair.py --device "Samsung Tab"` on the laptop. That reads the code off the laptop's screen and hands it to the app, which pairs under the device's name with nothing to scan.

Allow notifications when Android asks, and let the app run in the background ("Battery: keep running" in the menu), so notifications arrive with the screen off.

## Security

- **Tailnet only.** The app accepts only Tailscale MagicDNS hosts (`*.ts.net`) over HTTPS that resolve to Tailscale addresses, with the system's certificate authorities and no cleartext.
- **Paired devices only.** The laptop answers only requests that come through `tailscale serve` with a signed-in Tailscale user and the cookie the device received when it paired. The laptop keeps only a hash of that cookie, allows two named devices, and can revoke either.
- **The cookie stays in the app.** It lives in the app's private storage and goes only on the app's own requests to the paired inbox address. No web view holds it, so the wmux page on the same host never sees it.
- **A confirm step before every send.** An option, a free-text answer, closing a step and starting a worker each show what will be sent first. The laptop looks the option up again on its side and refuses an ask that changed.
- **Starting workers from the device is limited.** Paired and unlocked only, five an hour, each launch logged on the laptop without its text. Lines that grant extra permissions (a browser grant, a force-push grant, an environment setting, a workstream line inside the brief) are refused: those need the owner's own words at the laptop.
- **Laptop-handed wmux pairing is adb only.** The activity that takes it requires `android.permission.DUMP`, which only the adb shell holds, so no app on the device can use it. The link must be wmux on the paired laptop, it is held in memory for two minutes, and it is used only when the app is unlocked.
- **No secrets in the APK.** The laptop address comes from the QR code. Backups and device transfer are turned off.
- **App lock.** Fingerprint, face or the device PIN on every cold start and after 5 minutes in the background (Settings in the menu). With the lock on, the app is hidden in the recent-apps view, and every tap on a notification opens the unlock first.
- **Notifications say what it is, and no more.** An ask reads "<emoji> <workstream> · question" with a one-line summary and the lean. The laptop takes out names, numbers, links and paths first. A private workstream, or anything naming money, accounts, identifiers or secrets, reads only "<emoji> <workstream> needs you". The lock-screen version has the title only, so Android's "hide sensitive content" setting decides how much shows there.
- **Script only where needed.** The viewer runs with JavaScript off and loads only the paired inbox address. Only the wmux tab runs script, and only for the laptop's own wmux address on port 443.
- **The laptop decides what leaves it.** Chat turns and worker rows carry only visible text, with keys, private identifiers and private projects hidden on the laptop before they are sent. A refused file shows "Not available on the phone".

## Build

JDK 17 and the Android SDK (platform 36).

```
./gradlew testReleaseUnitTest assembleRelease
```

Release builds are signed with the build machine's debug keystore, so an APK built elsewhere will not update the published one in place. On the build laptop that keystore sits outside the usual `~/.android`, so point the build at it with `ANDROID_USER_HOME` and check the signer with `apksigner verify --print-certs` before publishing. Then run `scripts/release-check.sh <apk>` on the exact APK you will publish: it refuses a `-test` or `-preview` build (a test build skips the app lock) and must pass before any release. `assembleDebug` builds a preview (`app.pmosinbox.preview`, named "Switchboard preview") that installs beside the real app and shows invented sample data, for design work with no laptop.

Install over adb with `scripts/device.sh`, never a plain `adb install`: that installs for every Android user on the device, so a phone with a Private space or a work profile gets a second, unpaired copy. The script installs to the main user only, `preview-off` removes the preview once screenshots are taken, and `check` fails unless exactly one Switchboard is installed.

## iPhone and iPad

The `ios/` folder holds a SwiftUI version of Switchboard for iPhone and iPad. It is source only: there is no App Store or TestFlight build, so build it yourself with Xcode. Until it is paired with a laptop it runs on made-up sample data. It has the same four tabs:

- **Inbox.** Option rows, Undo, swipe to dismiss or for later, and each card's full page.
- **CoS.** The chat with report cards, Inbox echoes, and Sending, Delivered, In CoS under your messages.
- **Workers.** Each worker's session with a steer box, and New worker.
- **wmux.** A sample pane with a text-size control and a compose bar. This tab stays a demo on iOS.

### Pair it with the laptop

1. On the laptop, run `python system/scripts/inbox_server.py pair --label iPhone`. It prints a one-time `pmosinbox://pair?...` link, good for 10 minutes and 5 tries.
2. Open that link on the iPhone or iPad, or copy it and tap **Paste** then **Pair** in the app's Settings. Tailscale must be on, on both.

Once paired, the Inbox, CoS and Workers tabs follow the laptop live while the app is open, and answers, swipes, CoS messages, steers and new workers go to the laptop. The same rules as Android hold:

- **Tailnet only.** The app talks only to the paired `.ts.net` name over HTTPS and never follows a redirect.
- **The cookie stays in the Keychain.** It is kept for this device only and goes only on the app's own requests, never into a web view.

Two Android features work differently on iOS. iOS closes a request held open in the background, so the app updates only while it is open: alerts with the screen off would need Apple's push service, which needs a paid developer account. And iOS cannot block screenshots the way Android does. It can only blur the app in the app switcher.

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

Every name and ask in the screenshots is made up.

### Build it yourself

1. On a Mac, install Xcode 26 (from the Mac App Store). The app runs on iOS 17 or later.
2. Open `ios/Switchboard.xcodeproj`, pick an iPhone or iPad simulator, and press Run. The simulator needs no Apple account. It shows sample data until you pair it.

The project is generated from `ios/project.yml` by [XcodeGen](https://github.com/yonaskolb/XcodeGen). Edit that file and run `xcodegen generate` in `ios/`, rather than changing the project in Xcode. The laptop's JSON, pairing links, the sample data and the list logic (which chat turns to redraw, what an answer or swipe does to the Inbox, the reachability line) live in the `ios/SwitchboardKit` Swift package, which also builds and tests on Linux (`swift test` in `ios/SwitchboardKit`). GitHub Actions builds the app and runs its tests on an iPhone and an iPad simulator on every change to `ios/`.

## License

MIT
