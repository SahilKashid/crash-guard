# Crash Guard

Car crash detection for Android, built for the Samsung Galaxy S26 (Android 16). Turn on **Driving mode**. If the phone senses a crash and you don't tap **I'M OK** in time, it texts your emergency contacts your location and then **phones them one after another on speaker** until someone stays on the line.

> **Disclaimer: Crash Guard is not a certified safety or emergency device.** It is a personal, unaudited, sideloaded app. It can miss real crashes and raise false alarms. It depends on sensors, GPS, mobile signal, battery and Android permissions that can fail or be revoked. Its thresholds were tuned on synthetic sensor traces, not real crash data. Don't rely on it as your only way to get help, and never interact with it while driving.

## How detection works (v0.2)

The design is original and based on publicly described principles of phone crash detection: multi-sensor fusion, a context gate and a scored classifier. No vendor code or models are used.

1. **Sensors, at the fastest rate the phone allows.** Driving mode streams the raw accelerometer, gyroscope and barometer (`SENSOR_DELAY_FASTEST` with `HIGH_SAMPLING_RATE_SENSORS`) into ring buffers covering several seconds. It also reads location once a second (Fused Location when Play services is present, otherwise raw GPS), Activity Recognition's in-vehicle state, and, optionally, the microphone. From the mic it keeps only loudness and band-energy numbers, never audio. If a sensor is missing, its features count as unknown and add nothing to the score.
2. **Trigger.** A linear-acceleration spike of at least 2.5 g, or fast rotation (about 150° within a second), opens a *candidate*.
3. **Features** are computed over windows from 1.5 s before the trigger to 3 s after it:

   | Feature | What it captures |
   |---|---|
   | Peak g, jerk, pulse duration | How hard and how long the hit was. Crash pulses last tens of ms or more; drops onto a hard floor are a few ms. |
   | Delta-v | Linear acceleration integrated over the pulse, i.e. the velocity change. |
   | Horizontal fraction | Crashes push sideways or lengthways. Potholes and speed bumps are vertical. |
   | Lateralness / direction | Impact direction against the car's long axis. Crash Guard learns that axis while you speed up and brake, so it can label a hit front, rear or side. |
   | Rotation, orientation change | Rollover: degrees turned (gyro) and how far the phone ended up tilted. |
   | Barometer rise | A cabin pressure spike from airbag deployment or crushed bodywork. The S26 has a barometer. |
   | Loudness, sound shape | A sharp bang well above the background, with crash-like low thump or high glass energy (FFT). |
   | Speed at impact, speed drop, heading change | From GPS / Fused Location before and after the impact, including spinning. |
   | Stillness after | Time stopped (GPS), or motionless by the IMU when GPS is lost (tunnels). |
   | Secondary impacts | Further hits within the same event. |
   | **Guards:** free fall before the hit, still driving afterwards | Strong negative weights: a dropped or tossed phone, or a bump the car drove through. |

4. **Context gate.** A candidate can only fire if Activity Recognition says you're in a vehicle, or you've driven at 15 km/h or more within the last minute. This covers being stopped at a light.
5. **Score.** A logistic model: `p = sigmoid(bias + Σ weight × ramp(feature))`. The weights are hand-tuned, and every weight, ramp, window and threshold is in `detection/DetectionConfig.kt`. The alert fires if `p` reaches the **Sensitivity** setting: Low 85 %, Normal 70 %, High 50 %.
6. **Decision timing.** The verdict comes once the car has stayed stopped for 5 s, as soon as it is clearly driving on (20 km/h or more), or at most 15 s after the trigger.

Every candidate, fired or not, is saved on the phone with all its features and each term's contribution to the score. The **Events** screen shows them (tap a card for the full breakdown), and **Export** shares the log as JSON for tuning. Up to 300 events are kept, and nothing leaves the phone unless you share it.

### Scenarios covered by tests (synthetic 400 Hz traces)

These fire: frontal crash at 40 and 50 km/h (with or without mic, and with accelerometer only), rear impact, rollover, side impact while stopped at a light, severe impact at 18 km/h, crash in a tunnel with no GPS after impact, and a phone thrown off its mount.

These don't fire: mild bump at 15 km/h, phone dropped while parked, phone dropped in a parked car, phone dropped while driving, phone tossed on the seat, pothole, speed bump followed by stopping at a signal, hard braking (doesn't even open a candidate), impact followed by driving on, slowing gradually long after an impact, and anything more than a minute after the last drive.

### Honest comparison with Pixel and iPhone crash detection

| | Pixel / iPhone | Crash Guard |
|---|---|---|
| Model | Trained on large real crash datasets and crash-test footage | Hand-tuned weights checked only against synthetic traces |
| Sensors | Up to 256 g+ accelerometers (recent iPhones), barometer, gyro, GPS, mic, deep OS integration | The S26's own sensors (consumer accelerometers saturate at about 8 to 16 g), barometer, gyro, GPS, mic |
| Always on | Runs in the system | Only in Driving mode (manual or auto-start), with a foreground service and wake lock |
| Emergency call | Calls emergency services directly | Android blocks normal apps from auto-dialling 112, so Crash Guard calls your contacts and only opens the dialler for 112 |
| Validation | Real-world and lab validation | None beyond unit tests and your own test runs |

Expect more misses and false alarms than the built-in systems. Check the Events screen after drives and adjust Sensitivity.

## The alert

1. **Countdown.** A full-screen alert over the lock screen, a loud alarm at full alarm volume, strong vibration, a 30 s countdown (adjustable from 10 to 120 s) and a huge **I'M OK** button.
2. **SMS first, as a written record.** Each contact gets the time, a Google Maps link to the newest location (with its accuracy and age), and a note that calls are coming.
3. **Then the call chain.** Calls are the primary alert, because contacts often have mobile data off or SMS muted.
   - Crash Guard calls your contacts **in priority order** on speakerphone. Set the order in Settings with ▲ ▼.
   - It goes through the list up to **N rounds** (default 3; you can choose 1, 2, 3 or 5).
   - Optionally it finishes with the **final number** (default 112).
   - It stops as soon as a call **stays connected for 20 s**. You can also tap **STOP CALLS** (result screen or notification) or **I'M OK**.
   - Each call's outcome shows live on the result screen and in the notification.
4. **Dry runs.** **TEST CRASH** runs the alarm and countdown, then shows the exact SMS and the planned call chain without sending or dialling anything. **LOCK TEST** does the same after 10 s, so you can try it with the phone locked.

### How the call chain decides "answered"

Android doesn't tell normal apps when an outgoing call is answered. The phone is "off-hook" from the moment it starts dialling. So Crash Guard judges each call this way:

- **With the Call log permission (recommended):** after the call ends, it reads that call's talk time. If it was 20 s or more, the call counts as connected and the chain stops. Under 10 s counts as dropped, and 0 s as no answer. Either way it moves on.
- **Without it:** a call ending within 10 s counts as dropped. A call still up after 50 s (30 s ring + 20 s) counts as answered and the chain stops. Anything in between counts as unconfirmed, and it moves on to be safe.
- An unanswered call can't be hung up after 30 s, because apps can't know it is still ringing. The network ends it, usually after 30 to 60 s, and then the chain continues.
- If a contact's **voicemail** picks up, that looks like an answered call. Ask contacts to keep voicemail off, or rely on the extra rounds.
- **112 and other emergency numbers** only open the dialler with the number filled in, so that step ends the chain. To keep the chain fully automatic, put people first and 112 last.

### Tip for your contacts

Ask each emergency contact to **star you / mark you as a favourite** and allow your calls and messages through **Do Not Disturb**:

- **Samsung:** Settings › Notifications › Do not disturb › Calls and messages › Favourites only, and star you in Contacts.
- **Pixel / stock Android:** Settings › Modes / Do Not Disturb › People › Starred contacts.
- **iPhone:** add you to Favourites, then Settings › Focus › Do Not Disturb › People › Allow Calls From › Favourites. Also turn on *Allow Repeated Calls*, which helps because the chain calls again.

## Optional auto-start

**Auto-start in a car** (Settings) uses Google Play services Activity Recognition (IN_VEHICLE enter/exit) to start Driving mode when a drive begins and stop it at the end. A manual start stays on. Activity Recognition also feeds the context gate while Driving mode runs. The app works without Play services.

## Install and first run on the Galaxy S26

1. Download `CrashGuard-debug.apk` from the [`debug` prerelease](../../releases/tag/debug) and open it. Allow installs from your browser or My Files if asked. Installing over 0.1.0 keeps your settings.
2. **Allow restricted settings.** Android 13+ blocks SMS and Call log access for sideloaded apps. Open Crash Guard once, go to **Settings › Apps › Crash Guard**, tap **⋮** (top right), then **Allow restricted settings**, and confirm. If the menu item isn't there yet, try granting SMS in step 3 first (it will be refused), then come back.
3. In Crash Guard, tap **SETUP** and work down the list:
   - **Notifications:** Allow.
   - **Full-screen alerts:** turn on.
   - **Precise location:** *While using the app*, with Precise on.
   - **Location · all the time:** *Allow all the time*.
   - **SMS**, **Phone** and **Call status:** Allow.
   - **Call log** (optional, strongly recommended): Allow.
   - **Emergency contacts:** add them, then put them in calling order.
   - **Unrestricted battery:** Allow.
   - **Never sleeping apps (Samsung):** *Settings › Battery › Background usage limits › Never sleeping apps › +*, then add Crash Guard. Also check that *App info › Battery* is **Unrestricted**.
   - Optional: **Appear on top**, **Microphone** (loud-bang cue), **Physical activity** (auto-start and in-vehicle context).
4. **Settings:** set the call order, rounds, final number, countdown and Sensitivity (start with Normal).
5. Tap **TEST CRASH**, then **LOCK TEST** with the screen locked. Check that the planned call chain is right.
6. Drive with the phone in a **fixed mount**. A loose phone gives weaker and less consistent readings. Afterwards, look at **EVENTS** to see what it noticed.

## Limitations

- These are thresholds and weights tuned on synthetic traces. Real crashes, mounts and cars differ. Treat Sensitivity and the event log as your tuning tools.
- The accelerometer saturates at about 8 to 16 g, which caps the peak and delta-v the app can see in severe crashes.
- Detection only runs in Driving mode. It holds a wake lock, samples sensors at the highest rate, and uses GPS every second, which drains the battery. Keep the phone charging.
- If auto-start launches Driving mode in the background, Android withholds the microphone, so the sound cue only works when you start Driving mode from the app.
- The heading axis (which way is front or side) is learnt only after a few clear speed-ups or brakes, and resets when the phone is moved in its mount.
- For call-chain limits (answer detection, voicemail, 112), see *How the call chain decides "answered"* above. **STOP CALLS** stops further calls but doesn't hang up the current one.
- SMS goes out on the default SMS SIM. If Samsung is set to *Ask every time*, pick a default under *Settings › Connections › SIM manager*.
- If the phone is unlocked and you're in another app without *Appear on top*, the countdown shows as a heads-up notification (with the alarm) instead of taking over the screen.
- This is a debug build, signed with a debug key.

## Build

Requirements: JDK 17 and the Android SDK (compileSdk 37).

```sh
./gradlew testDebugUnitTest assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

- applicationId: `dev.sahilkashid.crashguard`
- minSdk 29, targetSdk 37
- Version 0.2.0 (versionCode 2)
