# Lan Pad

Lan Pad sends a Bluetooth or USB controller from an Android phone to an Xbox on the same Wi-Fi. The TV keeps the picture and the sound. The phone does not play either.

The phone has to stay on the controller screen. After 30 seconds without a touch, that screen goes black and the brightness drops. Touch it to bring the controls back. Button presses keep working while it is black.

## Install

Android 8 or newer. Download `lanpad-1.0.apk` from the [releases](https://github.com/xero00000/lanpad/releases) page and open it. Android will ask you to allow the install.

The published APK is signed with the debug key, so a later install replaces the copy already on the phone and keeps the saved sign-in.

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

The controller's Xbox button normally leaves the app and opens the Android home screen. On the connected screen, tap **Keep the Xbox button here** and turn the Lan Pad accessibility shortcut on. That shortcut only catches the Xbox button from a controller. It does not read what is on screen.

## Build

The project uses JDK 17 and Android SDK 36.

```sh
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

`gradle.properties` sets `org.gradle.java.home` to a JDK 17 install on this machine. Point that at your own JDK 17 if the path is different. `local.properties` holds the Android SDK path and is not in git.
