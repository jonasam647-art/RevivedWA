# RevivedWA

An unofficial WhatsApp **linked-device** client for old Android phones (Android 2.3 and up), written in Java.

**This app is VIBECODED:** the code was written by AI (Claude) from my ideas, feedback and testing.

> **Warning.** RevivedWA is not affiliated with, endorsed by or supported by WhatsApp or Meta. WhatsApp’s Terms of Service do not allow unofficial apps, so your account may be restricted or banned. Use it at your own risk.

## Features
- No need for a server just install, connect, and enjoy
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

## Screenshots

<img width="600" height="1024" alt="Tablet_Welcome_Dark" src="https://github.com/user-attachments/assets/2ad60490-63bc-4f79-a7e8-7d1de776d4a7" />
<img width="600" height="1024" alt="Tablet_Settings_Light" src="https://github.com/user-attachments/assets/6c9f2387-bf3c-456a-9898-ca8111b60e08" />
<img width="600" height="1024" alt="Tablet_Settings_Dark" src="https://github.com/user-attachments/assets/ea9e5767-9d32-4fe1-81a7-aa09c8ac3c0e" />
<img width="600" height="1024" alt="Tablet_QRcode_Dark" src="https://github.com/user-attachments/assets/7d691c8e-a540-4490-b2cc-fb6a3c0bf708" />
<img width="600" height="1024" alt="Tablet_PhoneNumber_Dark" src="https://github.com/user-attachments/assets/6b68d94c-c5e8-486b-9c7f-2a632bb3d08a" />
<img width="600" height="1024" alt="Tablet_Home_Light" src="https://github.com/user-attachments/assets/011acfe7-2ac0-49d2-bd14-269db8614ec5" />
<img width="600" height="1024" alt="Tablet_Home_Dark" src="https://github.com/user-attachments/assets/10cb3404-f174-464f-b5cc-fcece5e406bd" />
<img width="600" height="1024" alt="Tablet_Chat_Light" src="https://github.com/user-attachments/assets/f773be06-e64d-4dcc-ab64-dbcb4749ed37" />
<img width="600" height="1024" alt="Tablet_Chat_Dark" src="https://github.com/user-attachments/assets/1dcb814f-7193-4f8c-8e42-5d15fb68893d" />
<img width="600" height="1024" alt="Tablet_Advanced_Dark" src="https://github.com/user-attachments/assets/5ee8c5d3-8d04-4fe0-8f96-24b1be3d745c" />
<img width="600" height="1024" alt="Tablet_About_Light" src="https://github.com/user-attachments/assets/3d62aa5a-0974-4cef-afca-a8b4b83b1532" />
<img width="480" height="800" alt="Mobile_Welcome_Dark" src="https://github.com/user-attachments/assets/d1fc5c5d-3841-4b31-a661-8fcd543aea4b" />
<img width="480" height="800" alt="Mobile_Sttings_Dark" src="https://github.com/user-attachments/assets/4df7f410-ca54-4605-bd15-31d1bf88a2cc" />
<img width="480" height="800" alt="Mobile_QRCode_Dark" src="https://github.com/user-attachments/assets/49c3fb65-c587-4bb7-9e6b-265eacc63d68" />
<img width="480" height="800" alt="Mobile_PhoneNumber_Dark" src="https://github.com/user-attachments/assets/970354ba-8d2e-42fd-9842-a7d696d5ecdf" />
<img width="480" height="800" alt="Mobile_Home_Light" src="https://github.com/user-attachments/assets/8694a40a-fce0-430b-9075-1c783ec7bc08" />
<img width="480" height="800" alt="Mobile_Home_Dark" src="https://github.com/user-attachments/assets/2daf1df3-4e70-46ea-9201-8a31de28c10d" />
<img width="480" height="800" alt="Mobile_Chat_light" src="https://github.com/user-attachments/assets/aef6a88c-d83d-4b9f-bc3f-2ed8bce0d44b" />
<img width="480" height="800" alt="Mobile_Chat_Dark" src="https://github.com/user-attachments/assets/3696b6ae-a909-4427-9b2d-118be75043c5" />
<img width="480" height="800" alt="Mobile_Advanced_Dark" src="https://github.com/user-attachments/assets/89c37a3c-a0e2-4523-8b3c-3f6bdaf4c44d" />
<img width="480" height="800" alt="Mobile_About_Light" src="https://github.com/user-attachments/assets/7a343a07-011a-4136-bdd6-a3b8741b8c90" />
<img width="480" height="800" alt="Mobile_About_Dark" src="https://github.com/user-attachments/assets/acae102f-f0a7-44f0-8c05-94cb9bd90383" />
