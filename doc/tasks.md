# RoundTube task list

Status of each task. "Tested" means tried on an Android 11 emulator; nothing
has been tried on the real head unit yet. Landscape was tried at 1280x720,
853x480 and 1280x480 dp, the sizes head units commonly have.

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

## Written, not tested

- [ ] Download of a long video, and its progress display
- [ ] Download continuing while another app is in front
- [ ] Retry of a failed or interrupted download, continuing the partial file
- [ ] Playlist page and "Play all"
- [ ] Subtitles (CC button)
- [ ] Live stream playback
- [ ] Pasting a YouTube link into the search box
- [ ] Opening YouTube links and "Share" from other apps

## To do

- [ ] Install and try on the real head unit
- [ ] Check playback while the reverse and 360-degree cameras are shown
- [ ] Check whether the head unit stops the app in the background; add a
      battery-optimisation exemption if it does
- [ ] Check 720p playback smoothness on the head unit's decoder
- [ ] Setting to respect audio focus (pause for phone calls)
- [ ] Remember and resume the position of a video
- [ ] Add a video to the queue from a list
- [ ] Release build with a signing key
- [ ] Subtitles for downloaded videos
- [ ] Show how much storage the downloads use

## Not possible

- Google account login: personal home feed, likes, writing comments, and sync
  of subscriptions and history with YouTube. The extractor has no login.
