# Crash Guard

Car crash detection for Android, built for the Samsung Galaxy S26 (Android 16). Turn on **Driving mode**. If the phone senses a crash and you don't tap **I'M OK** in time, it texts your emergency contacts your location and then calls a number you choose.

> **Disclaimer: Crash Guard is not a certified safety or emergency device.** It is a personal, unaudited, sideloaded app. It can miss real crashes and can raise false alarms. It depends on sensors, GPS, mobile signal, battery and Android permissions that can fail or be revoked. Don't rely on it as your only means of getting help, and never interact with it while driving.

## How detection works

Driving mode runs as a foreground service with a persistent notification. It combines several signals, and every threshold is in `detection/CrashThresholds.kt`:

| Signal | Default |
|---|---|
| Impact spike (linear acceleration, 100 Hz) | ≥ 4 g (adjustable from 2.5 to 8 g in Settings) |
| Loud bang (optional, mic peak level only, nothing is recorded) | ≥ −3 dBFS within 1.5 s of the jolt. The impact bar then drops to 3 g. |
| Moving before the impact (GPS) | ≥ 25 km/h at some point in the 10 s before it |
| Sudden stop (GPS) | ≤ 5 km/h within 8 s after the impact |
| Stationary afterwards | Stays ≤ 5 km/h for 6 s |

All of these must hold before the alert starts. A phone dropped while parked fails the "moving" rule. A phone dropped while driving fails the "sudden stop" rule. Hard braking with no impact never starts the alert. An impact followed by driving on is cancelled.

The decision logic is a pure state machine (`detection/CrashDetector.kt`) with unit tests in `app/src/test`.

## The alert

1. A full-screen alert appears over the lock screen. It uses a full-screen-intent notification, plays a loud alarm on the alarm stream at full volume, vibrates hard, and runs a 30 s countdown (adjustable from 10 to 120 s) with a huge **I'M OK** button. The notification also has an **I'm OK** action.
2. If nobody taps it, the app sends an SMS through `SmsManager` to each emergency contact. The SMS includes the time and a Google Maps link to the newest known location, with its accuracy and its age if it is old.
3. Then the app calls the call number on speakerphone. The default is **112**. See *Limitations* for how Android handles emergency numbers.

**TEST CRASH** runs the whole alert as a dry run. You get the real alarm and countdown, then a preview of the exact SMS, the recipients and the call. Nothing is sent and no call is made. **LOCK TEST** does the same after 10 s, so you can lock the phone and see the lock-screen alert.

## Optional auto-start

In Settings, turn on **Auto-start in a car**. It uses Google Play services Activity Recognition (IN_VEHICLE enter/exit) to start Driving mode when a drive begins and stop it when the drive ends. A manual start stays on. The app works without Play services; only this toggle is disabled.

## Install and first run on the Galaxy S26

1. Download `CrashGuard-debug.apk` from the [`debug` prerelease](../../releases/tag/debug) and open it. Allow your browser or My Files to install unknown apps when asked.
2. **Allow restricted settings** (Android 13+ blocks SMS access for sideloaded apps). Open Crash Guard once. Then go to **Settings › Apps › Crash Guard**, tap the **⋮** menu (top right), then **Allow restricted settings**, and confirm with your PIN or fingerprint. If you don't see that menu item yet, try to grant SMS in step 3 first (it will be refused), then come back.
3. In Crash Guard, tap the **SETUP** chip and work down the list. Tap each row:
   - **Notifications:** Allow.
   - **Full-screen alerts:** turn on *Allow full screen notifications*.
   - **Precise location:** *While using the app*, with *Precise* on.
   - **Location · all the time:** choose *Allow all the time*. This is needed for auto-start and for sending location while the screen is off.
   - **SMS** and **Phone:** Allow.
   - **Emergency contacts:** opens Settings. Tap **+ ADD CONTACT** and pick each person.
   - **Unrestricted battery:** Allow.
   - **Never sleeping apps (Samsung):** *Settings › Battery › Background usage limits › Never sleeping apps › +*, then add Crash Guard. Also check that *Settings › Apps › Crash Guard › Battery* is **Unrestricted**.
   - Optional: **Appear on top**, so the alert opens even while you're in another app. **Microphone**, for the loud-bang cue. **Physical activity**, for auto-start.
4. **Settings:** check the call number, countdown and impact threshold. Turn on *Loud-bang cue* and *Auto-start* if you want them.
5. Tap **TEST CRASH**, then **LOCK TEST** with the screen locked. Check that the alarm is loud, that the alert appears over the lock screen, and that the preview shows the right contacts.
6. Before a drive, tap the big **DRIVE** orb, or rely on auto-start. Keep the phone in a mount or cup holder, not loose.

## Limitations

- **Emergency numbers can't be auto-dialled by normal apps.** Android only lets the system dialler call 112, 100, 108 and similar numbers directly. With the default 112, Crash Guard opens the dialler with 112 filled in and someone has to tap call. To get a fully automatic call on speaker, set a family member's number as the call number. The SMS still goes to all contacts either way.
- Detection needs a GPS fix. In tunnels, garages or with location off, the speed rules can't be met, so no alert fires.
- Phone accelerometers saturate at about 8 to 16 g, and a loose phone moves differently from the car. Low-speed bumps under the thresholds are not detected.
- Driving mode holds a partial wake lock and uses GPS at 1 Hz, which drains the battery. Keep the phone charging in the car.
- When auto-start launches Driving mode from the background, Android doesn't give the service the microphone, so the loud-bang cue only works when you start Driving mode from the app.
- SMS goes out on the default SMS SIM. If Samsung is set to *Ask every time*, pick a default SMS SIM under *Settings › Connections › SIM manager*.
- If the phone is unlocked and you're in another app without *Appear on top*, the alert shows as a heads-up notification with an **I'm OK** button, together with the alarm, instead of taking over the screen.
- This is a debug build, signed with a debug key.

## Build

Requirements: JDK 17 and the Android SDK (compileSdk 37).

```sh
./gradlew testDebugUnitTest assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

- applicationId: `dev.sahilkashid.crashguard`
- minSdk 29, targetSdk 37
- Version 0.1.0 (versionCode 1)
