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
| Android versions | minSdk 24 (Android 7), targetSdk 34, compileSdk 37 |

## Structure

| File | Role |
| --- | --- |
| `App.kt` | Starts the extractor and the local store |
| `OkHttpDownloader.kt` | HTTP transport for the extractor |
| `YouTube.kt` | All calls to YouTube: feeds, search, channel, playlist, comments, stream lookup |
| `Store.kt` | History, saved videos, subscriptions, settings and how far each video was watched, on the device |
| `PlaybackService.kt` | The player, the queue, autoplay, retry after errors, waiting for the connection |
| `Downloads.kt` | Offline downloads: the list, the file transfer, the download service |
| `MainActivity.kt` | Activity, navigation tabs, top bar, search |
| `Browse.kt` | Home, subscriptions, downloads, library, result lists, video cards |
| `Watch.kt` | Watch page (player, details, up next, comments) and the mini player |
| `Paging.kt` | Page-by-page loading and the offline and error messages |
| `Net.kt` | Whether the device is connected, and a signal when the connection returns |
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

## Risks

- Background playback and reading YouTube's pages are against YouTube's terms
  of service. The app is for personal use and cannot go on the Play Store.
  YouTube Premium is the official way to get background playback.
- YouTube changes its pages often, which breaks the extractor. The fix is to
  raise the NewPipeExtractor version and build again.
- Head units from Chinese platforms may stop background apps to save memory.
  A battery-optimisation exemption may be needed on the real device.

## Install

1. Build: `./gradlew assembleDebug` with `JAVA_HOME` pointing at JDK 17 or newer.
2. Copy `app/build/outputs/apk/debug/app-debug.apk` to a USB stick.
3. Open it with the head unit's file manager and allow installing from
   unknown sources.
4. To open YouTube links from other apps in RoundTube while the YouTube app
   is installed: system settings, Apps, RoundTube, "Open by default", and
   allow the supported links. "Share" to RoundTube works without this.
