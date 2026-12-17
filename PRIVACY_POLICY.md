# Project Media Pro — Privacy Policy


**Effective:** December 2026
**Summary:** Project Media Pro is an offline-first video editor. Your media never leaves your device.


## What we collect
**Nothing.** Project Media Pro has no accounts, no analytics, no telemetry, no crash
reporting, no advertising identifiers, and no background network activity. We do not
collect, transmit, sell, or share any personal data.


## Your media and projects
All imported video, audio, images, fonts, recorded voiceover, generated captions, templates,
and exports are stored in the app's private storage on your device. Nothing is uploaded.
Deleting a project deletes its media. `.pmp.zip` backups are written only where you choose.


## Microphone
`RECORD_AUDIO` is requested at runtime **only** when you tap Record in the Voiceover tool.
Audio is written directly into app-private storage and is never transmitted. You can deny
or revoke this permission at any time; the rest of the app continues to work.


## The only optional network activity
The app's only optional network feature is downloading offline AI models (Open Whisper,
Parakeet/SenseVoice/Omnilingual ASR, Silero VAD, forced aligner, Spleeter 2-Stem, or
UVR MDX-Net vocal isolation) when **you** explicitly tap Download in Settings.


- It is never automatic and never runs in the background.
- It uses **HTTPS only**; plain HTTP and HTTPS→HTTP downgrades are rejected.
- The downloaded file is verified against a pinned **SHA-256** checksum. A mismatched or
  incomplete file is deleted immediately and never used.
- The request goes to the model host (huggingface.co). No user data, media, identifiers,
  or project information is sent — it is a plain file GET.
- Once downloaded, **all transcription runs 100% on-device**. Your audio is never uploaded.
- You can delete the model at any time from Settings.


If you never download a model, the app makes **zero** network requests.


## Sharing and saving
"Save to Gallery" and "Share" use Android's own MediaStore and share sheet, initiated by you.
Sharing sends the exported file to the app you pick, under your control — not to us.


## Backups
Android cloud backup and device transfer are disabled for this app
(`allowBackup="false"` with explicit exclusion rules). Portable `.pmp.zip` backups are
created only when you ask, and stay wherever you save them.


## Children
The app collects no data from anyone, including children.


## Changes
Any change to this policy will be published in this file and in the app's Settings screen.
Because the app collects nothing, meaningful changes would only ever accompany a new,
explicitly opt-in feature.


## Contact
Questions about this policy can be raised through the project's issue tracker.
