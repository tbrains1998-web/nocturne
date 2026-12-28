# Nocturne

A dark, gothic screen recorder for Android, made for reaction videos.

Nocturne records your screen together with the phone's sound and your
microphone, and can show your face in a round bubble from the front camera.
You control it from the pull-down menu, and the moments where you open that
menu (or the app itself) are cut out of the video, so the finished clip shows
only what you want to show.

## Features

- **Start, pause and stop** from two quick-settings tiles (Record and Pause),
  from the recording notification, or with BEGIN in the app, which records
  right away.
- **Pause and Stop at the edge of the screen** while you record. You see them,
  but they are not in the video. Drag them to where you like them. For now on
  Android 17 only (see [Known limits](#known-limits)).
- **Automatic start cut**, made for TikTok: drag TikTok's progress line all the
  way to the left when you begin to react. After you stop, Nocturne looks for
  that moment in the first 15 seconds and cuts everything before it. If it
  finds none, it cuts nothing. "Undo cut" in the RECORDINGS tab brings the full
  video back for 24 hours. You can turn this off.
- **Quality slider** in 4 steps (Small, Medium, High, Max). It shows about how
  many MB one minute takes.
- **Clean videos:** when you pull down the menu to pause or stop, that moment
  is cut out of the video. Nocturne's own screens are cut out too.
- **Phone sound and mic** recorded together (each one can be turned off).
- **Face bubble** from the front camera, floating over other apps and recorded
  in the video:
  - drag it to move it,
  - tap it to make it big, tap again to make it small; if "Tapping the bubble
    pauses the clip" is on (it is on at first), this also pauses the clip you
    are watching and plays it again,
  - pinch it with two fingers, or use the slider in the app, to change its size,
  - it remembers where you left it.
- **Recordings tab** to play, share and delete your videos.

## Install

1. Open the [Releases](../../releases) page and download `nocturne.apk` on
   your phone.
2. Open the file. Android will ask you to allow installs from this source
   (for example your browser or file manager). Allow it, then install.
3. Google Play Protect may warn that the app is unknown, because it is not
   from the Play Store. To install it anyway, tap "More details", then
   "Install anyway".

## First run

1. **Permissions.** The first time you press BEGIN, Android asks for what
   your options need: the microphone, the camera, and (Android 13 and newer)
   notifications. Then it asks if Nocturne may record the screen. If Android
   offers a choice, pick the whole screen (not a single app), so the face
   bubble is in the video.
2. **Allow floating.** On the RECORD tab, tap "Allow floating" and turn on
   "display over other apps" for Nocturne. Without this, there is no face
   bubble and no Pause and Stop at the edge of the screen.
3. **Turn on menu hiding.** Tap "Open Accessibility settings" and turn on
   **Nocturne menu hiding**. This is how Nocturne knows exactly when the
   pull-down menu is open, so it can cut that moment out. It only looks at the
   size and type of the windows on the screen, never at what they show (see
   [Privacy](#privacy)).
   Without it, Nocturne guesses and cuts about 1.5 seconds around each pause
   and stop.
4. **Add the tiles.** Tap "Add tiles" (Android 13 and newer) and accept both.
   On older Android, pull down the menu twice, tap the pencil (edit) and drag
   the Record and Pause tiles in.

## Where are my videos?

In the `Movies/Nocturne` folder on your phone. They also show up in the
RECORDINGS tab and in your gallery.

## Requirements

- Android 10 or newer (minSdk 29). Phone sound recording needs Android 10.
- A front camera for the face bubble (optional).

## Known limits

- **Phone sound** can only be recorded from apps that allow it. Some apps
  (often music or video apps with copy protection, and calls) block it. Their
  sound will be missing from the video; your mic still works.
- **Pausing the clip** when the bubble grows uses the standard media pause
  key. It only works with apps that have a media session (most video and
  music players do; some apps and web pages do not).
- Without "Nocturne menu hiding" turned on, the cuts are a guess and may cut a
  little too much or too little.
- **Pause and Stop at the edge of the screen** only show on Android 17. They
  are kept out of the video with an unofficial Android trick, and that is the
  only version it was tried on. They also stay away while a screen reader is on.
  On other versions, use the tiles or the notification.
- **The start cut** needs Android 11 or newer and about 2 GB of free space on
  top of the size of the video. It was tested with a test clip that copies
  TikTok's line. Keep the face bubble off the left end of that line.
- On Android 10 the bubble can be dragged over the status bar and the
  navigation bar.

## Privacy

- Nocturne has **no internet permission**. It cannot send anything anywhere.
- Your videos stay on your phone until you share them yourself.
- The accessibility service ("Nocturne menu hiding") only checks the size and
  type of on-screen windows to see if the pull-down menu is open. It does not
  read text or anything else shown on the screen, and it does not log which
  app is in front.
- Android calls the permission behind this "retrieve window content".
  Nocturne uses it only to list windows and their sizes; Android does not
  give a service the list of windows without it.
- For the start cut, Nocturne looks at the pictures of your own finished
  recording, on your phone only. The full version waits in Android's trash and
  Nocturne deletes it after about 24 hours. That is why the app asks to start
  after a reboot (only for this clean-up) and to keep the phone awake (only
  while it cuts).
- The built APK also lists the "view network state" permission. It is added
  by one of the libraries (AndroidX Media3) and only lets the app see whether
  the phone is online. It cannot send data: Nocturne has no internet
  permission.

## Build from source

You need a JDK (17 or newer) and the Android SDK (with the platform for
compileSdk 37).

1. Clone this repository.
2. Create a file `local.properties` in the project folder with the path to your
   Android SDK, for example `sdk.dir=/path/to/android-sdk`
   (or set the `ANDROID_HOME` environment variable).
3. Run the tests and build:

   ```
   ./gradlew testDebugUnitTest assembleDebug
   ```

   On Windows use `gradlew.bat` instead of `./gradlew`.
4. The APK is in `app/build/outputs/apk/debug/`.

`./gradlew assembleRelease` builds a release APK signed with your own local
debug key. Because the key is different from the one used for the APK on the
Releases page, uninstall that one first before installing your own build.

## License

MIT, see [LICENSE](LICENSE). Third-party libraries are listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
