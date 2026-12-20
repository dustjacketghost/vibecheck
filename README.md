# VibeCheck

Speed-listen through a Spotify playlist. VibeCheck plays each song for a set number of seconds, then skips it, unless you decide to keep it.

- **Pick a playlist** and VibeCheck starts it in the Spotify app on your phone.
- **Choose how long to listen** (5–60 seconds) and **where each song starts**: the beginning, 25% in, or the middle.
- Each song shows up as a card with its album art and a countdown ring. **Swipe right to keep it, left to skip it.**
- **Keep** stops the countdown so the song plays through.
- **Like** saves the song to your Liked Songs. **Add to…** adds it to any of your playlists. Both also keep the song.
- **Skip now** moves on right away.
- It keeps working with the screen off. A notification shows the countdown and has **Keep**, **Like** and **Skip** buttons, so you can decide from the lock screen.
- Pausing Spotify pauses the countdown too.

## What you need

- An Android phone running Android 8.0 or later, with the Spotify app installed
- **Spotify Premium**. Spotify only lets other apps control playback for Premium accounts.
- A free Spotify developer app. VibeCheck walks you through this the first time you open it, and the steps are below too.

## One-time Spotify setup

Each person who uses VibeCheck connects it to a Spotify developer app. No passwords or secrets are built into VibeCheck.

1. Go to the [Spotify developer dashboard](https://developer.spotify.com/dashboard) and log in with your Spotify account.
2. Click **Create app**. Any name and description work.
3. Under **Redirect URIs**, add exactly `vibecheck://callback`.
4. Tick **Web API**, agree to the terms and save.
5. Open VibeCheck on your phone, paste the app's **Client ID**, and tap **Connect Spotify**.

Spotify's free developer tier lets the app owner plus up to 5 other people use one developer app. To share yours with a friend, add their Spotify email under **User Management** in the dashboard. They can also create their own developer app.

Spotify asks you to log in again every 6 months.

## Installing the app

GitHub builds the APK every time code is pushed to `main`.

1. Open the repository's **Actions** tab, then the latest **Build APK** run.
2. Download the **VibeCheck** file under **Artifacts** and unzip it to get `VibeCheck.apk`.
3. Open the APK on your phone. Android will ask you to allow installs from that app the first time.

To publish a version on the **Releases** page instead, push a tag that starts with `v`, for example `v0.1.0`. The APK will be attached to that release.

### Updating without uninstalling (recommended)

Android only installs an update if it's signed with the same key as the version already on your phone. Without a saved key, each GitHub build gets a new throwaway key, so you'd have to uninstall VibeCheck (and log in again) before every update.

To fix that, make a signing key once on your computer:

```bash
keytool -genkeypair -v -keystore vibecheck.jks -alias vibecheck -keyalg RSA -keysize 2048 -validity 10000
```

Then, in the GitHub repository, open **Settings → Secrets and variables → Actions** and add these 4 repository secrets:

| Secret | Value |
| --- | --- |
| `VIBECHECK_KEYSTORE_BASE64` | The output of `base64 -i vibecheck.jks` |
| `VIBECHECK_KEYSTORE_PASSWORD` | The keystore password you chose |
| `VIBECHECK_KEY_ALIAS` | `vibecheck` |
| `VIBECHECK_KEY_PASSWORD` | The key password you chose (the same as the keystore password unless you set a different one) |

Store `vibecheck.jks` and its password somewhere safe, and never commit them. The `.gitignore` already excludes `.jks` files. If the key is lost, the next update will need an uninstall.

## How it works

- Logging in uses Spotify's Authorization Code flow with PKCE, so the app holds no client secret. Login tokens are stored only on your phone.
- VibeCheck controls the Spotify app on your phone through the Spotify Web API. It starts the playlist, jumps into each song if you chose that, and skips when time runs out.
- It checks what's playing every few seconds, not every second, to stay well within Spotify's request limits. It checks once more right before skipping, so it never skips a song you've already moved past.
- A foreground service and a partial wake lock keep the timer running while the screen is off. Both are released when the session ends.
- If Spotify moves away from the playlist, for example because the playlist ended or you started something else, VibeCheck stops on its own.

## Project layout

```
app/src/main/java/app/vibecheck/
├── MainActivity.kt          Entry point and Spotify login redirect
├── MainViewModel.kt         Screen state: login, playlists, settings
├── data/Prefs.kt            Settings and tokens saved on the phone
├── spotify/SpotifyAuth.kt   PKCE login
├── spotify/SpotifyClient.kt Spotify Web API calls
├── session/SkipRunner.kt    The listen → decide → skip loop
├── session/SessionService.kt Background service and notification buttons
├── ui/SessionScreen.kt      The swipe card, ring timer and buttons
└── ui/                      Other screens and the theme
```

Built with Kotlin, Jetpack Compose, OkHttp and Coil (for album art).

To build on your own computer, you need the Android SDK (Android Studio installs it) and JDK 17:

```bash
./gradlew assembleDebug
```

The APK ends up in `app/build/outputs/apk/debug/`.

## Credits

- [Space Grotesk](https://github.com/floriankarsten/space-grotesk) by Florian Karsten, used under the SIL Open Font License 1.1. Its license ships in the app at `app/src/main/assets/licenses/SpaceGrotesk-OFL.txt`.
