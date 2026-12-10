# Lan Pad

Lan Pad sends a Bluetooth or USB controller from an Android phone to an Xbox on the same Wi-Fi. The TV keeps the picture and the sound. The phone does not play either.

The phone has to stay on the controller screen. After 30 seconds without a touch, that screen goes black and the brightness drops. Touch it to bring the controls back. Button presses keep working while it is black.

## Install

Android 8 or newer. Lan Pad is not in the Play Store or F-Droid. Download the latest APK from the [releases](https://github.com/xero00000/lanpad/releases) page and open it.

Android asks you to allow installs from the app that opened the file, such as Chrome or Files. Play Protect then scans the APK. It often warns because this package does not come from the Play Store. The warning can be stronger if you later turn on the Xbox-button shortcut, because that shortcut is an accessibility service. The service only catches the controller Xbox button while Lan Pad is connected. It does not read the screen.

If Play Protect blocks the install, open the warning and choose **More details**, then **Install anyway**. Compare the installed app with the certificate below if you want to confirm the file.

Releases from 1.0.1 on are signed with Lan Pad's release key. 1.0.2 installs over 1.0.1 and keeps the saved sign-in. The certificate name is `CN=Lan Pad, O=xero00000`, and its SHA-256 fingerprint is `b4893d3424efb656cd8a8d178fa266a15ec485c7545fedcf4cfc7fca3acaee33`.

The 1.0 APK was signed with a debug key. Uninstall that copy before installing 1.0.2, then sign in again. Android will not replace a debug-signed install with the release.

## Set up the Xbox

1. On the Xbox, open **Settings → Devices & connections → Remote features** and turn on **Enable remote features**.
2. Set the power mode to **Sleep** if you want the phone to wake the console.
3. Put the phone and the Xbox on the same Wi-Fi.

If the TV goes quiet while Lan Pad is connected, the console is treating the link like a headset. On the Xbox, open **Settings → General → Volume & audio output → Additional options** and turn off **Mute speaker audio when headset attached**.

## Use the phone

1. Open Lan Pad and sign in with the Microsoft account that is on the Xbox. Enter the code at [microsoft.com/link](https://www.microsoft.com/link).
2. Pair the controller in Android settings, or plug it in with a data USB cable.
3. Choose the console and tap **Connect**.
4. Leave Lan Pad open.

A DualSense or DualSense Edge on a data cable plays adaptive trigger rumble. This is in 1.0.2. The phone asks permission the first time that controller is plugged in. Xbox remote play sends trigger-motor strength, and Lan Pad turns that strength into the DualSense vibration effect, so the trigger buzzes while the game rumbles it. Bluetooth controllers keep working as analog triggers.

On that USB controller, Cross is A, Circle is B, Square is X, and Triangle is Y. Create is View, Options is Menu, and the PS button is the Xbox button.

The controller's Xbox button normally leaves the app and opens the Android home screen. On the connected screen, tap **Keep the Xbox button here** and turn the Lan Pad accessibility shortcut on. That shortcut only catches the Xbox button from a controller. It does not read what is on screen.

## Build

The project uses JDK 17 and Android SDK 36.

```sh
./gradlew assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. It is signed with the debug key on your machine, so it does not update a phone that already has the public release.

`local.properties` is not in git. Create it with the Android SDK path:

```
sdk.dir=/path/to/Android/Sdk
```

If `java` on your PATH is newer than 17, set the JDK in `~/.gradle/gradle.properties`:

```
org.gradle.java.home=/path/to/jdk-17
```

That file stays in your home directory. Android's `local.properties` does not choose the Gradle JDK.

`./gradlew assembleRelease` signs the APK when `keystore.properties` is present in the project root. That file is not in git. Without it, the release APK is unsigned.
