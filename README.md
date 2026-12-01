# Codex Pocket

Codex Pocket is an independent Android companion for the Codex CLI. It can send prompts to a project on your computer, stream Codex replies, stop a turn, and reopen sessions you started from the app.

## Install and try it

Install the signed development APK on Android 8.0 or later. You can also install it through Platform Tools with `adb install Codex-Pocket.apk`. On first launch, Demo mode uses sample replies and works offline.

## Connect to a project over USB

1. On your computer, install a Codex CLI version that lists `--ws-auth` in `codex app-server --help`. Run `codex login` if needed.
2. Unzip the source bundle and run the following command from the extracted folder. Replace the project path with yours.

   ```sh
   python3 host/start.py --workspace /path/to/your/project
   ```

   On Windows, use `py -3` if your Python installation provides that command. Leave the launcher running.

3. Enable USB debugging on the phone, plug it in, and accept the computer’s debugging prompt. With Android Platform Tools installed, run this in a second terminal.

   ```sh
   adb reverse tcp:8765 tcp:8765
   ```

4. On the phone, tap **Demo mode**, leave the address at `ws://127.0.0.1:8765`, paste the pairing token printed on the computer, and tap **Connect**.

The launcher generates a new token each time. To keep the same pairing and session history across host restarts, pass `--token-file /path/to/private-token`. The launcher creates it if needed. Use a separate token file for each project and keep it outside version control.

The Android app also accepts a trusted `wss://` endpoint if you already have a private TLS tunnel to the computer. The launcher binds only to loopback. The pairing token grants access to your app server. Inside Codex Pocket, turns use Codex’s workspace-write sandbox with approval prompts disabled. Codex can edit files in the project.

## Build the APK

Open this folder in Android Studio with JDK 17 or later and Android SDK Platform 35 installed, then build the debug variant. From a terminal, run `./gradlew :app:assembleDebug` or `gradlew.bat :app:assembleDebug` on Windows. The result is `app/build/outputs/apk/debug/app-debug.apk`.

Session transcripts stay in app-private storage on the phone. Live Codex sessions are also stored by your host CLI. The app stores its pairing token using Android Keystore encryption.
