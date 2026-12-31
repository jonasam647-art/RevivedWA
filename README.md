# RevivedWA

An unofficial WhatsApp **linked-device** client for old Android phones (Android 2.3 and up), written in Java.

**This app is VIBECODED:** the code was written by AI (Claude) from my ideas, feedback and testing.

> **Warning.** RevivedWA is not affiliated with, endorsed by or supported by WhatsApp or Meta. WhatsApp’s Terms of Service do not allow unofficial apps, so your account may be restricted or banned. Use it at your own risk.

## Features
- Tablet UI: in landscape, the chat list sits on the left and the open chat on the right
- Link with a QR code or your phone number (your main phone stays the primary device)
- Text, photos, video, voice notes, documents, stickers, emoji and reactions
- Groups, replies, read receipts, delete for me or everyone
- Notifications, chat sounds, dark mode, classic 2014-inspired look

## Coming in later updates
RevivedWA is actively developed. Planned:
- Voice calls
- More languages (Spanish, Hindi, Russian, Chinese, Arabic and others)
- Full contact names and chat history
- Voice note pause and preview, chat search, in-app camera and a home screen widget
- Contact info and blocking, group members and communities

**Not available yet in v1.0.0:** calls (incoming calls only show a notice) and languages other than English. Chat history and contact names are partial.

## Good to know
- The **first message takes the longest to send**. After that, sending is fast.
- After linking, **give it a minute or two to load your messages**.

## Install
1. Download the APK from **Releases** and allow installs from unknown sources.
2. Open it, then on your main phone go to **Linked devices** and link it.

## Reporting bugs
Open an issue with your phone model, Android version and steps. Attach `RevivedWA-crash.txt` if there is one, and remove phone numbers and messages first.

## Building
Needs JDK 8, aapt, dalvik-exchange, the Android API 23 platform and zipalign. Run `./build.sh`. To sign with your own key, set `KEYSTORE`, `KEYSTORE_PASS` and `KEY_ALIAS`; otherwise a temporary key is created.

## License
The source code is under the MIT License (see `LICENSE`). The artwork and sounds made for RevivedWA are CC0. Third-party components keep their own licenses (see `THIRD-PARTY-NOTICES.txt`). WhatsApp is a trademark of its owner; RevivedWA is not affiliated with it.
