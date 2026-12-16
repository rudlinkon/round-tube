# RoundTube plan

## Problem

The car has a Nakamichi Android head unit. The YouTube app stops playing as
soon as it leaves the screen: when the reverse camera or the 360-degree camera
app opens (reverse gear, indicator), and equally when any other app is opened.

The cause is the YouTube app itself. Without YouTube Premium it pauses whenever
it goes to the background. The head unit and the camera apps are not at fault.

## Goal

An Android app for the head unit that plays YouTube videos and keeps playing
when another app takes the screen. Sound continues while the other app is in
front; the picture is back when RoundTube returns to the front.

Beyond that, the app should cover as much of everyday YouTube use as is
possible without a Google account.

## Approach

- The player lives in a foreground service (`MediaSessionService`, type
  `mediaPlayback`), not in the activity. Android keeps such a service running
  when the activity goes to the background.
- The activity holds only a `MediaController`, a remote control for that
  player.
- The player does not handle audio focus (`handleAudioFocus = false`), so it
  does not pause when a camera app or another player takes the sound. The
  service asks for audio focus itself and reacts to one case only: a short
  loss, which is a phone call or a voice assistant. Then it pauses and plays
  on afterwards. A setting switches this off.
- The service chooses the next video itself, so the queue and autoplay advance
  without the activity.
- NewPipeExtractor reads YouTube's pages and returns search results, feeds,
  channel and playlist contents, comments and direct stream URLs. No API key
  and no account are involved.

## Stack

| Part | Choice |
| --- | --- |
| Language | Kotlin |
| UI | Jetpack Compose, Material 3 |
| Player | Media3 ExoPlayer, Media3 Session, Media3 UI (`PlayerView`) |
| YouTube data | NewPipeExtractor, with OkHttp as its HTTP transport |
| Images | Coil |
| Storage | `SharedPreferences` holding JSON |
| Build | Gradle 9.4.1, Android Gradle Plugin 9.2.1, JDK 17 or newer |
| Release build | R8, built by a GitHub Actions workflow |
| Android versions | minSdk 24 (Android 7), targetSdk 34, compileSdk 37 |

## Structure

| File | Role |
| --- | --- |
| `App.kt` | Starts the extractor and the local store, and sets up the loading of pictures |
| `OkHttpDownloader.kt` | HTTP transport for the extractor |
| `YouTube.kt` | All calls to YouTube: feeds, search, channel, playlist, comments, stream lookup, subscription feed |
| `Store.kt` | History, saved videos, subscriptions, earlier searches, settings and how far each video was watched, on the device |
| `Takeout.kt` | Import of the subscriptions that Google Takeout exports, and the pictures of the imported channels |
| `PlaybackService.kt` | The player, the queue, autoplay, retry after errors, waiting for the connection |
| `Downloads.kt` | Offline downloads: the list, the file transfer, the download service |
| `Update.kt` | Updates from the releases on GitHub: the check, the download of the APK, the hand-over to the installer |
| `MainActivity.kt` | Activity, navigation tabs, top bar, search with its history and voice input |
| `Browse.kt` | Home, subscriptions, downloads, library, result lists, video cards |
| `Watch.kt` | Watch page (player, details, up next, comments) and the mini player |
| `Paging.kt` | Page-by-page loading and the offline and error messages |
| `Net.kt` | Whether the app may use the internet, a signal when the connection returns, and the HTTP client that every request goes through |
| `Theme.kt` | Colours, pill buttons and extra icons |
| `Format.kt` | Number, duration and text formatting |

## Playback details

- Above 360p YouTube serves picture and sound as two streams. The service
  plays them together with a `MergingMediaSource`.
- The picture is capped at a chosen height, 720p by default, and H.264 is
  preferred, because head units have weak decoders.
- Live streams are played as HLS.
- The player holds one video at a time, since every video needs a fresh URL
  lookup. A `ForwardingPlayer` maps the next and previous commands (on-screen
  buttons, notification, steering-wheel keys) to the app's own queue. It also
  corrects the commands the player reports to its listeners; otherwise the
  next button is disabled, because the player itself has no next video.
- While the next video is looked up, the previous one stays in the player,
  paused and hidden. An empty player makes the service leave the foreground,
  and with another app in front the system then stops it.
- After a playback error the service looks the video up again and resumes at
  the same position, up to two times per video. This covers expired stream
  URLs and occasional decoder failures.
- A video that cannot be played is passed over when autoplay or the next
  button reached it, up to three in a row.
- How far a video was watched is saved every few seconds, for the last 300
  videos. A video starts there the next time, unless it was near its start or
  its end.
- "Play next" and "Add to queue" in the menu of a video put it into the queue
  from any list.
- When the system stops the service after a long pause, the open video is
  loaded again, paused where it was, as soon as the service is back.

## Offline downloads

- A download saves the picture stream and the sound stream as two files in
  the app's own folder on the device (`Android/data/com.roundtube/files/downloads`).
  They are removed when the app is uninstalled.
- The files are fetched in pieces of 8 MB with HTTP range requests, because
  YouTube slows down a download that asks for a whole file at once.
- A foreground service (`DownloadService`, type `dataSync`) keeps downloads
  going, one video at a time, while another app is in front.
- A lost connection is retried in place for as long as it takes; the
  download shows "Waiting for a connection" meanwhile. A download cut off by
  an app stop is shown as failed and can be retried; it continues its partial
  files when the same streams are on offer.
- The subtitles are saved with the video, so they work offline.
- The downloads page shows the space the downloads use, the free space, and
  the size of each download.
- The quality is the one set in the app at the time of the download.
- A downloaded video always plays from its files. With a connection the
  description and related videos are fetched as well.

## Search

- YouTube's suggestions are shown while typing.
- The last 30 searches are kept on the device. With an empty search field all
  of them are listed. While typing, up to three that fit are shown above the
  suggestions. Each one can be removed, and the list can be cleared.
- The microphone button starts a search by voice. The device's own speech app
  listens (`RecognizerIntent`), so RoundTube needs no microphone permission.
  The button is not shown on a device without such an app. A playing video
  pauses while the speech app listens, like for a phone call.
- A YouTube link pasted into the search field opens the video, channel or
  playlist.

## Subscriptions

- Subscriptions are kept on the device, since there is no account.
- The subscriptions of a YouTube account can be imported under You, Settings.
  Google Takeout (takeout.google.com) exports them: select only "YouTube and
  YouTube Music", and in it only the subscriptions. The app takes the zip
  file Takeout delivers, or the `subscriptions.csv` inside it. Channels
  already subscribed to are left as they are.
- The export names the channels and no more. Their pictures, and their names
  as they are now, are fetched afterwards, four channels at a time.
- The feed of new videos comes from the feeds YouTube publishes for feed
  readers (`youtube.com/feeds/videos.xml`), one small request for each
  channel, twelve at a time. The feed of a channel's videos without Shorts
  and live streams is used; a channel that has no such videos gives the feed
  of all its uploads. Reading each channel's page instead took 13 seconds and
  6 MB for 109 channels; the feeds take under 2 seconds and under 1 MB.
- These feeds give the time of each upload to the second, so the order is
  exact. They do not say how long a video is, so the cards of this feed show
  no duration.

## Updates

- The app asks GitHub for the latest release of its repository when it
  starts, and again when it comes to the front six hours or more later. The
  repository is public, so no account and no token are involved.
- It asks the page `github.com/rudlinkon/round-tube/releases/latest`, which
  sends on to the page of the latest release; the tag in that address is the
  version. GitHub's API is not used: it answers one internet address only 60
  times an hour, and behind a shared address, such as a phone hotspot's or an
  office's, that limit was found used up by others. The APK is fetched as
  `releases/download/v<version>/RoundTube-<version>.apk`, the name the
  release workflow gives it.
- A release with a higher version than the installed build is announced in a
  bar under the top bar, with "Update" and "Later". "Later" hides the bar
  until the app is started again. You, Settings has the update as a setting,
  and a check by hand.
- "Update" downloads the APK of the release, about 4 MB, and opens the
  system's installer with it. The installer asks before it installs: Android
  lets an app that did not come from an app store install nothing without
  that question. The first time it also asks to allow RoundTube to install
  apps. On Android 11 that permission stops the app; the installer goes on
  all the same.
- The update stops the app and the video that plays. "Open" in the installer
  starts the new version.
- A download that failed can be started again. The APK stays on the device
  until it is installed.
- Android installs an APK only over a build signed with the same key. A
  build that is not a release, one called "dev" or named after a commit, is
  therefore not told about releases. Its settings still offer the latest
  release, for a build signed with the release key.
- A fork names its own repository in `LATEST_RELEASE` in `Update.kt`.

## Screens

- The look follows YouTube's layout without using its name or logo: a dark
  theme, large video cards, pill-shaped filters, and four tabs (Home,
  Subscriptions, Downloads, You).
- Playing a video opens the watch page: the player, the video's details, up
  next and comments.
- Back, the arrow on the player, or a drag down on the picture shrinks the
  video to a mini player so browsing can continue. The X on it closes the
  video.
- Fullscreen hides the status and navigation bars. The fullscreen button, the
  back key or a drag down on the picture leaves it; a drag up enters it.

### Landscape

A head unit's screen is wide and short, so height is spent with care:

- The tabs are down the left side. The top bar has a search field that is
  always in view, a larger target than an icon.
- Feeds show three or four cards across. History, saved videos and downloads
  are listed in two or three columns.
- On the watch page the picture and the details are on the left, up next and
  comments on the right. The channel and the actions share one line. On a
  screen too short for details under the picture, such as 1920x720, the
  picture takes the full height and the details go above the lists.
- The mini player is a card in the bottom right corner, with a picture large
  enough to keep watching, instead of a bar that takes height from the page.
  Lists end with room to scroll their last rows clear of it. On a screen too
  short for the card, such as a phone on its side, it stays a bar.
- The picture is one view that is only resized between these arrangements, so
  turning the screen or going fullscreen does not interrupt the video.

## Offline mode

- A setting under You. With it on the app uses no internet at all, even with a
  connection: for a phone hotspot whose data must last.
- Every request of the app goes through one HTTP client (`Net.client`): the
  extractor, the downloads, the update and the pictures. In offline mode that
  client fails each request, and breaks off the ones under way. The player
  reads streams through a guard of its own that does the same.
- The rest of the app treats offline mode as a missing connection, so pages
  and messages behave as described under "Without a connection". The messages
  name the mode, and a bar under the top bar has a "Switch off" button.
- Only downloads play. A video that was streaming when the mode came on goes
  on from its download, or stops with a notice if it has none. The next button
  and the end of a video pass over the queue's videos that are not downloaded,
  and autoplay does not go on to a related video.
- Downloads that are running pause, and go on when the mode is off again.
- Pictures loaded once are kept on the device and shown from there however old
  they are; that holds with offline mode off as well.
- The media session gets no picture for a video started in offline mode: it
  would load that picture itself, past the app's client.
- Switching the mode off acts as a connection that returned: pages reload and
  the waiting video starts.

## Without a connection

- Pages that need the internet show "You're offline" with a Retry button and,
  where it helps, a button to the downloads. No raw error text is shown.
- A thin "No connection" bar sits under the top bar.
- Pages reload by themselves when the connection returns.
- Downloads, history and saved videos work without a connection.
- A video that loses the connection shows a notice over the picture and
  continues by itself, at the same position, when the connection is back. The
  system does not always report internet that returns behind a Wi-Fi that
  stayed connected, so the service does not wait to be told: it tries again
  after 2 seconds, then at growing intervals up to 15 seconds. "Try now" on
  the notice tries at once.
- The same holds with another app in front. The service stays in the
  foreground for up to an hour while it waits.

## Limits

- No Google account login. So there is no personal home feed, no liking, no
  writing comments, and no sync of subscriptions or history with YouTube.
  Subscriptions, saved videos and history exist only on the device.
- While another app is in front, only the sound plays.
- Because audio focus is otherwise ignored, the app keeps playing over other
  music apps; it has to be paused by hand. With "Pause for phone calls"
  switched off (You, Settings) it keeps playing during calls as well.
- Whether the head unit mutes media sound while the camera is shown is a
  firmware setting ("reverse mute") and outside this app's control.
- The subscription feed shows no video durations, and no watched bar on a
  video before it was opened once.
- Search by voice needs a speech app on the device, and the import of
  subscriptions needs an app to choose a file with. Android brings both; a
  head unit's firmware may have left them out.
- An update is not installed without the user: the system's installer asks
  each time.

## Risks

- Background playback and reading YouTube's pages are against YouTube's terms
  of service. The app is for personal use and cannot go on the Play Store.
  YouTube Premium is the official way to get background playback.
- YouTube changes its pages often, which breaks the extractor. The fix is to
  raise the NewPipeExtractor version and build again.
- Head units from Chinese platforms may stop background apps to save memory.
  A battery-optimisation exemption may be needed on the real device.

## Licence

RoundTube is free software under the GNU General Public License, version 3 or
later (`LICENSE`). NewPipeExtractor has the same licence, and the APK contains
it, so the APK could not be given out under another one. The other libraries
have licences that go together with it (Apache 2.0, BSD, MIT, MPL 2.0).

## Release build

- `./gradlew assembleRelease` builds `app/build/outputs/apk/release/app-release.apk`.
  R8 leaves out the code that is not used: the APK is about 4 MB, where the
  debug APK is about 27 MB. `app/proguard-rules.pro` holds the rules for it.
- The release build is signed with the debug key of the development computer
  (`~/.android/debug.keystore`), because the first install in the car was a
  debug build. So release and debug builds install over each other and
  nothing on the device is lost. A build signed with another key needs an
  uninstall first, which deletes the history, the subscriptions and the
  downloads. Keep a copy of that file.
- `versionCode` is 1 for every build, because Android refuses to install a
  lower one over a higher one. The version name tells builds apart. It is
  shown at the end of You, Settings; a build made by hand is called "dev".
- The workflow `.github/workflows/release.yml` builds on GitHub: Actions,
  "Release build", "Run workflow". With the version field empty, the APK is
  an artifact of the run, named after the commit. With a version such as
  0.2, the workflow also publishes the release `v0.2` with the APK attached.
  The app finds that release by itself; see "Updates". The APK is attached
  a second time as `RoundTube.apk`, the name the website's download link uses.
- The workflow needs the key as the repository secret
  `SIGNING_KEYSTORE_BASE64`:
  `base64 -i ~/.android/debug.keystore | gh secret set SIGNING_KEYSTORE_BASE64`.
  It stops if the APK is signed with another key.

## Website

- `site` is the app's web page: one static HTML file, an icon and a
  `_headers` file. It needs no build step, so it can be hosted free on
  Cloudflare Pages with `site` as the output folder.
- A push to master that changes `site` or `wrangler.jsonc` deploys the page:
  the workflow `.github/workflows/site.yml` runs `wrangler deploy` with the
  repository secrets `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`.
- Its download button points at
  `github.com/rudlinkon/round-tube/releases/latest/download/RoundTube.apk`.
  GitHub sends that to the newest release, so the page is not changed for a
  release and the APK is not copied to the host.
- The picture of the head unit is drawn with CSS, not a screenshot: a
  screenshot would show other people's thumbnails.

## Install

1. Get the APK. Either download it from the release on GitHub, or build it:
   `./gradlew assembleDebug` with `JAVA_HOME` pointing at JDK 17 or newer
   gives `app/build/outputs/apk/debug/app-debug.apk`.
2. Copy the APK to a USB stick.
3. Open it with the head unit's file manager and allow installing from
   unknown sources.
4. To open YouTube links from other apps in RoundTube while the YouTube app
   is installed: system settings, Apps, RoundTube, "Open by default", and
   allow the supported links. "Share" to RoundTube works without this.
