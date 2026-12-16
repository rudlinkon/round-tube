# RoundTube

A YouTube player for Android car head units. It keeps playing when another
app takes the screen, such as the 360-degree camera or the map.

The YouTube app pauses as soon as it leaves the screen, unless the account has
YouTube Premium. In a car that happens with every indicator that opens the
360-degree camera and every switch to another app. RoundTube plays from a
foreground service instead, so the sound continues and the picture is back
when the app returns to the front.

In reverse gear playback pauses, and plays on by itself when the gear is left.

RoundTube is not affiliated with YouTube or Google.

Website: [rt.rex.bd](https://rt.rex.bd/), with a download button for the
latest APK. The page is the folder `site` of this repository.

## What it does

- Plays YouTube videos, live streams and playlists without a Google account.
- Keeps playing with another app in front.
- Home feeds, search with suggestions, the last searches, and search by voice.
- Subscriptions kept on the device, with a feed of their new videos. The
  subscriptions of a YouTube account can be imported from a Google Takeout
  file.
- Watch page with details, up next, comments and subtitles. A mini player
  while browsing, and fullscreen.
- Queue and autoplay. Next and previous from the screen, the notification and
  media keys.
- Offline downloads, and an offline mode that uses no internet at all, for a
  hotspot whose data must last.
- History and saved videos. A video starts where it was left.
- A layout for the wide, short screen of a head unit. It works on a phone as
  well.
- Tells when a newer release is out, downloads it and hands it to the
  system's installer.

## Limits

- There is no login. So there is no personal home feed, no liking, no writing
  of comments, and no sync with a YouTube account.
- While another app is in front, only the sound plays.
- The app does not give way to other music apps; it has to be paused by hand.
  It pauses for phone calls, which a setting switches off.

[doc/plan.md](doc/plan.md) describes how the app works and why. The state of
each feature, and what was tried on a real head unit, is in
[doc/tasks.md](doc/tasks.md).

## Install

RoundTube needs Android 7 or newer.

1. Download the APK from [rt.rex.bd](https://rt.rex.bd/) or from the
   [latest release](https://github.com/rudlinkon/round-tube/releases/latest).
2. Copy it to a USB stick.
3. Open it with the head unit's file manager and allow installing from
   unknown sources.

Later releases need no USB stick: the app offers them itself.

## Build

The build needs JDK 17 or newer and the Android SDK.

```sh
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

Both builds are signed with the debug key of the computer that builds them.
Android installs an update only over a build signed with the same key, so a
build of your own does not install over a released APK without an uninstall,
and cannot be updated to a release from within the app.

The workflow in `.github/workflows/release.yml` builds the releases of this
repository. In a fork it needs a signing key of the fork in the secret
`SIGNING_KEYSTORE_BASE64`, and that key's certificate in the workflow's
`CERTIFICATE` value. [doc/plan.md](doc/plan.md#release-build) has the details.

## YouTube's terms

RoundTube reads YouTube's pages with
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) and uses
no API key. Background playback and reading the pages this way are against
YouTube's terms of service. YouTube Premium is the official way to get
background playback. YouTube changes its pages often; when playback or search
stops working, a newer NewPipeExtractor is usually the fix.

## Licence

Copyright (C) 2026 Linkon Miyan

RoundTube is free software: you can redistribute it and/or modify it under the
terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version.

RoundTube is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR
A PARTICULAR PURPOSE. See the [GNU General Public License](LICENSE) for more
details.
