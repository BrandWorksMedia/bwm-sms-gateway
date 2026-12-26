# BWM SMS Gateway

Turn an Android phone into an SMS gateway: send and receive texts through
the phone from your own software, over a simple web API.

BWM SMS Gateway is made by Brand Works Media. It is a modified version of
[SMS Gateway for Android](https://github.com/capcom6/android-sms-gateway)
and keeps its API, so tools written for that project work with this app.
The original project is not affiliated with this version.

## What is different

- **Dash**: one screen with the on/off switch, totals and the latest
  messages, outgoing and incoming.
- **Kuby**: a mascot that shows the gateway's state at a glance: asleep
  when it is off, awake when it is online, worried when something needs a
  fix.
- **Quick Fix**: checks the gateway service, internet, permissions,
  battery restrictions and notifications, and takes you to the setting
  that needs changing. It never deletes anything on the phone.
- **Breadcrumbs** on every inner screen.
- **Cover-screen view**: on a flip phone's cover screen (a Motorola razr,
  for example) the app shows only Kuby, the status, and the newest incoming
  and outgoing message. The screen stays on while the app is showing there.
- **Back up and move**: Settings can export every setting and webhook to a
  file, with an optional password, and import it on this or another phone.
- **Dark theme**: the moon or sun button at the top right of Settings, and
  of the cover-screen view, switches between light and dark.

## Screenshots

| Dash, dark theme | Cover-screen view |
| :---: | :---: |
| <img src="assets/screenshot-dash.png" alt="Dash in the dark theme: the on/off switch, Kuby with an online bubble, and the latest outgoing messages" width="300"> | <img src="assets/screenshot-cover.png" alt="Cover-screen view: Kuby with an online bubble above the newest incoming and outgoing message" width="360"> |

## Install

1. Download the newest `.apk` from the Releases page of this repository.
2. Open it on the phone and allow the install. Android warns about apps
   from outside the Play Store, and Play Protect may ask again because the
   app reads and sends texts. That is expected for an SMS gateway.
3. Open the app, switch on **Cloud server** or **Local server**, and turn
   the gateway on.

Android 13 and later may block the SMS permission for apps installed from
a file. If so: Settings > Apps > BWM SMS Gateway > the three-dot menu >
**Allow restricted settings**.

## Servers and your data

- **Local server**: the phone answers API calls on your own network.
  Nothing leaves your network.
- **Cloud server**: by default the app uses the public server of the
  SMSGate project, `api.sms-gate.app`. Brand Works Media does not run it.
  Its [privacy policy](https://docs.sms-gate.app/privacy/policy/) applies
  to what passes through it. You can point the app at your own server in
  Settings > Cloud server.

The app keeps its own connection to the cloud server open while the
gateway is on, so Android shows a permanent notification. It does not use
Firebase push.

## API

The API is the same as the original project's. See its
[documentation](https://docs.sms-gate.app/).

## Build

1. Install JDK 17 and the Android SDK (platform 34).
2. Copy `app/google-services.example.json` to `app/google-services.json`.
   It is a placeholder that lets the build run; push is not used.
3. Run `./gradlew assembleDebug`.

## Licence and intellectual property

The source code is under the Apache License 2.0. See [LICENSE](LICENSE).

**The licence does not cover the brand.** The names Brand Works Media,
BWM and BWM SMS Gateway, the Brand Works Media logo, and the Kuby mascot
(name, design and all artwork, including the app icon) belong to Brand
Works Media LLC. All rights reserved.

You are welcome to download, build and use the app as it is. If you
publish a modified version or reuse the code elsewhere, replace the name,
the logo and Kuby with your own first. Do not present your version as
made or endorsed by Brand Works Media. The full terms and the list of
files are in [NOTICE](NOTICE).
