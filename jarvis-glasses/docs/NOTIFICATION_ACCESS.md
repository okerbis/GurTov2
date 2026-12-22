# Notification access on the Z Flip 5

Notification access is a core feature. This page explains how to install the build that has it, why Play Protect
blocked the earlier APK, and the fallback options. Everything here is free. Nothing turns Play Protect off,
hides a permission, or uses an exploit.

## The three builds

| Build | Package | Label | Notification listener | How to install |
|---|---|---|---|---|
| debug / release | `com.jarvis.glasses` | JARVIS | yes | not used for now |
| **staging** | `com.jarvis.glasses.test` | JARVIS Test | **removed** (`src/staging/AndroidManifest.xml`) | normal sideload; the known-working 0.2.2 build |
| **full** | `com.jarvis.glasses.full` | JARVIS Full | **kept** | `adb install` (below) |

Each build has its own data and its own pairing, so they install side by side. Installing JARVIS Full does not
touch the known-working JARVIS Test. CI checks both builds:

* Test must not contain the listener, accessibility or SMS.
* Full must contain the listener and must not contain accessibility or SMS.

The safeguards from the Notification Hub sprint are the same in every build:

* Only the apps you tick in Settings → Notification apps are read.
* Security codes and similar content are hidden (`SensitiveFilter`).
* A reply is sent only after you confirm it.
* History stays on the phone (7 days by default) and can be deleted in Settings.
* Notification text is treated as data. It is never run as a command and never forwarded to an AI as an instruction.

## Why the earlier APK was blocked

Google's guidance for Play Protect warnings
(<https://developers.google.com/android/play-protect/warning-dev-guidance>) describes the block "App blocked to
protect your device". It applies in "select markets" to apps that declare sensitive permissions, and the notification
listener is one of them. It triggers when the app comes from **"Internet-sideloading sources"**, which Google defines
as "web browsers, messaging apps, or file managers". Opening the APK from a browser download, WhatsApp or
My Files is exactly that path.

That guidance does not list ADB (a USB or wireless debugging connection from the PC) as one of those sources. ADB is
the standard developer workflow. **Expected, but UNVERIFIED on this phone**: `adb install` of JARVIS Full is not
blocked by this rule. Play Protect can still scan the app (for example "Send app for security check" or "App scan
recommended"). If it does, choose to scan or to install. Do not turn Play Protect off.

## Installing JARVIS Full with ADB (free, about 10 minutes, once)

On the PC:

1. Download **SDK Platform-Tools for Windows** from Google
   (<https://developer.android.com/tools/releases/platform-tools>) and unzip it to, for example,
   `C:\platform-tools`. It is a single folder; nothing is installed system-wide.

On the phone:

2. Open Settings → About phone → Software information and tap **Build number** seven times. This enables Developer
   options.
3. Open Settings → Developer options and turn on **USB debugging**, or **Wireless debugging** if you have no cable.

Connect the phone to the PC:

4. With a cable, plug the phone in and accept the "Allow USB debugging?" prompt on the phone.
5. Without a cable, open Wireless debugging → *Pair device with pairing code* and run
   `adb pair <ip>:<port> <code>`, then `adb connect <ip>:<port>`.

Install and set up:

6. In a terminal in `C:\platform-tools`, run:

   ```
   adb devices                       # the phone must be listed as "device"
   adb install JARVIS-Full-0.3.0.apk
   ```

7. Open **JARVIS Full** and pair it with the PC (a new QR code from `python -m jarvis serve --pair`).
8. Grant notification access: Settings → Notification access → Allow, then pick the apps.

Restricted settings (Android 13 and later) apply to apps installed from those same sideloading sources. An app
installed with ADB is not restricted, so "Allow restricted settings" should not be needed. This is UNVERIFIED on
the Z Flip 5. If the switch is greyed out anyway, open App info → ⋮ → Allow restricted settings.

Updating:

* A CI build or a build from another machine is signed with a different debug key. Uninstall JARVIS Full first; this
  deletes its history and pairing.
* To get updates that keep your data, sign with your own key. Run
  `keytool -genkeypair -keystore %USERPROFILE%\jarvis.jks -alias jarvis -keyalg RSA -validity 10000` once, and keep
  the file out of Git.
* Then set `JARVIS_KEYSTORE`, `JARVIS_KEYSTORE_PASSWORD` (and optionally `JARVIS_KEY_ALIAS`) before
  `gradlew assembleFull`. The build reads the key from environment variables only.

When done, you may turn USB or Wireless debugging off again. The app stays installed.

## If Play Protect still objects: appeal (free)

Google offers a Play Protect appeal form for developers:
<https://support.google.com/googleplay/android-developer/contact/protectappeals>. It asks for the APK's SHA-256
(printed in the CI summary, or run `certutil -hashfile app-full.apk SHA256`). Google says appeal decisions are final
and that you may not get a reply.

Publishing on Google Play would need a Play Console account, which costs a one-time fee. That conflicts with the
zero-cost rule, so it is **not** part of this plan.

## KDE Connect as a fallback bridge (evaluated, not adopted)

KDE Connect is free and open source. Its Android app is on Google Play and F-Droid, and it can mirror phone
notifications to a paired computer. As a fallback for JARVIS:

* **Pro**: it comes from Google Play, so installing it is not blocked, and its notification permission is granted
  like any Play app's.
* **Con**: the Windows version shows mirrored notifications as Windows toasts, but we found no documented, stable way
  for another program to read them.
  * `kdeconnect-cli --list-notifications` is documented for the Linux CLI.
  * A confirmed KDE bug (<https://bugs.kde.org/show_bug.cgi?id=440602>) reports that it returns nothing.
  * No Windows build of the CLI with that option is documented.
* **Con**: the route would be phone → KDE Connect → PC → JARVIS → phone. That is a second app with notification
  access, and a longer path for private messages.

Verdict: install JARVIS Full with ADB first. Revisit KDE Connect only if ADB installation is blocked on this phone.
That would need a spike on the PC to confirm notifications can be read on Windows; this is UNVERIFIED.

## What is verified

* Built here: JARVIS Full and JARVIS Test APKs, with manifests checked by `aapt`. CI builds both on every push to
  `codex/jarvis-windows-validation`.
* Unit tests: notification capture rules, the sensitive filter, alert policy and reply confirmation.
* **Not verified**:
  * ADB installation on the Z Flip 5, and how Play Protect behaves for it.
  * Whether restricted settings are absent after an ADB install.
  * The KDE Connect bridge.
