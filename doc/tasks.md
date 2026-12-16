# RoundTube task list

Status of each task. "Tested" means tried on an Android 11 emulator; what was
tried in the car is listed under "Tried on the head unit". Landscape was tried
at 1280x720, 853x480 and 1280x480 dp, the sizes head units commonly have.

## Done and tested

- [x] Gradle project, debug APK builds
- [x] Play a video from a foreground service
- [x] Playback continues when another app is opened
- [x] Picture returns when the app comes back to the front
- [x] Search with suggestions while typing
- [x] Search results with videos, channels and playlists, loading more on scroll
- [x] Home with YouTube's public feeds (Live, Gaming, Music, Movies and shows)
- [x] Video details: title, views, date, likes, channel, description
- [x] Up next with related videos
- [x] Autoplay of the next video, also while in the background; can be switched off
- [x] Comments (read only)
- [x] Channel page with its videos and a Subscribe button
- [x] Library: history, saved videos, subscriptions, kept across restarts
- [x] Quality choice, remembered
- [x] Next and previous from on-screen buttons and media keys
- [x] Landscape layout: player and details left, lists right
- [x] Automatic retry after a playback error
- [x] Close the playing video (X on the mini player)
- [x] Download a video and list it under Library, Downloads
- [x] Play a downloaded video with no internet, also after an app restart
- [x] Delete a download
- [x] YouTube-style look: dark theme, large video cards, navigation tabs
      (Home, Subscriptions, Downloads, You), search behind an icon
- [x] Watch page with details, up next and comments; mini player while browsing
- [x] Feed of new videos from subscribed channels
- [x] Friendly "You're offline" screens instead of error text, with a button
      to the downloads and automatic reload when the connection returns

- [x] Player gestures: double tap a side to skip 10 seconds (more taps skip
      further), hold for double speed, drag down to minimize
- [x] Fullscreen hides the status and navigation bars; the back key and a
      drag down leave it, a drag up on the picture enters it
- [x] Landscape: search field always in view, the selected tab highlighted,
      three or four cards across
- [x] Landscape mini player: a card in the corner with a large picture
- [x] Landscape watch page: larger picture, channel and actions on one line;
      on a wide, short screen the picture takes the full height
- [x] History, saved videos and downloads in columns on a wide screen
- [x] Turning the screen while watching does not interrupt the video

- [x] Download of a long video (170 MB), and its progress display
- [x] Download continuing while another app is in front
- [x] Retry of an interrupted download, continuing the partial file
- [x] A download waits for the connection ("Waiting for a connection") and
      continues by itself
- [x] Storage used by the downloads, free space, and the size of each download
- [x] Subtitles (CC button), also for downloaded videos without internet
- [x] Playlist page, "Play all", and starting from any video of the playlist
- [x] Live stream playback
- [x] Pasting a YouTube link (video, channel) into the search box
- [x] "Share" from other apps, and opening YouTube links. Where the YouTube
      app is installed, Android sends links to it until RoundTube is chosen
      for them in the system settings
- [x] Playback waits when the connection is missing and continues by itself
      at the same position. This includes Wi-Fi that stays connected with no
      internet behind it, a video opened without internet, and waiting with
      another app in front
- [x] A notice over the picture says why nothing plays, with "Try now" and
      "Go to downloads"
- [x] A video that cannot be played is passed over when autoplay or the next
      button reaches it
- [x] The open video comes back, where it was left, after the system stopped
      the playback service
- [x] A video starts where it was left; a red bar on its thumbnail shows how
      far it was watched
- [x] Queue from any list: "Play next", "Add to queue", "Remove from queue"
- [x] The next button stays usable on screen for every video
- [x] Settings under You: autoplay, pause for phone calls
- [x] Pause while a phone call has the sound, and play on afterwards

- [x] Search history: the last searches under the search field, to pick,
      remove or clear
- [x] Offline mode: a setting that keeps the app from using any internet, so
      that only downloads play
- [x] Search by voice. Tried with a stand-in speech app, since the emulator
      hears nothing; Google's speech app opens and listens, and a playing
      video pauses meanwhile
- [x] Import of subscriptions from a Google Takeout file (zip or
      `subscriptions.csv`), tried with 109 channels
- [x] Pictures and present names for imported channels
- [x] Subscription feed from YouTube's feeds for feed readers: under 2
      seconds for 109 channels
- [x] Release build with R8 (about 4 MB), installing over a debug build and
      the other way round without losing data
- [x] Version name at the end of You, Settings

- [x] Update from the releases on GitHub: a bar announces a newer release,
      "Update" downloads its APK and opens the system's installer. Tried from
      a build named 0.0.9 to the release 0.1.0, as a debug and as a release
      build
- [x] "Later" on that bar; "Check for updates" under You, Settings, also
      without a connection
- [x] A download that breaks off says so and can be started again

## Tried on the head unit

- [x] Installed in the car; the app works as it does on the emulator
- [x] Playback continues while the 360-degree camera is shown
- [x] In reverse gear the video pauses, and plays on by itself when the gear
      is left. This is accepted. Why it pauses is not confirmed; the head unit
      may take the sound for that time, which "pause for phone calls" answers
      with a pause

## To do

- [ ] Check whether the head unit stops the app in the background; add a
      battery-optimisation exemption if it does
- [ ] Check 720p playback smoothness on the head unit's decoder
- [ ] Check "pause for phone calls" with a real Bluetooth call and the head
      unit's voice assistant
- [ ] Check search by voice on the head unit: whether it has a speech app
- [ ] Check the import of subscriptions on the head unit: whether it has an
      app to choose a file with
- [ ] Check an update on the head unit: whether its installer opens and asks,
      and whether "Open" brings the app back

## Known problems

- Some videos are reported by YouTube as "not available" to the extractor
  although they play on youtube.com. They show a message and are passed over
  by autoplay.
- The emulator's software decoder fails now and then when the buffer runs
  empty. The automatic retry covers it; whether the head unit's decoder does
  the same is not known.

## Not possible

- Google account login: personal home feed, likes, writing comments, and sync
  of subscriptions and history with YouTube. The extractor has no login.
