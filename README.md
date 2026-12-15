# Crash Guard

Car crash detection for Android, built for the Samsung Galaxy S26 (Android 16). Turn on **Driving mode**. If the phone senses a crash and you don't tap **I'M OK** in time, it texts your emergency contacts your location and then **phones them one after another on speaker** until someone stays on the line.

> **Disclaimer: Crash Guard is not a certified safety or emergency device.** It is a personal, unaudited, sideloaded app. It can miss real crashes and raise false alarms. It depends on sensors, GPS, mobile signal, battery and Android permissions that can fail or be revoked. Its thresholds were tuned on synthetic sensor traces, not real crash data. Don't rely on it as your only way to get help, and never interact with it while driving.

## What's new in 0.1.2

- **Pulling in and taking the phone out of its mount no longer looks like a rollover.** On 7 Dec, 0.1.1 fired after 55 km/h slowed to 7 km/h to turn into a parking spot, because the rollover check used the fastest speed of the previous 10 s. A rollover now needs vehicle speed (25 km/h) at the last GPS fix before the event, and stopping from under 12 km/h no longer counts as a crash-sized speed drop.
- **A phone flipped over and knocked while the car crawls is no longer a crash.** On 9 Dec a 5.5 g knock at 1.5 km/h, with the phone flipped about 276°, fired an alert. Now half a turn (180°) or more of the phone turning over, with no vehicle speed, counts as a handled phone and never fires, whichever way up it ends. A rollover also needs a real hit of at least 2.5 g.
- **Driving on afterwards stops an alert.** If the car is doing 20 km/h or more afterwards, nothing fires, on any sensitivity.
- **Less battery when the phone is still.** Driving mode used to keep high-accuracy GPS on while parked, because pausing it waited for Activity Recognition to say "still". Now the accelerometer decides: stopped and still for 1 minute pauses location; stopped but being carried uses low-power location. After 30 s still, sensor batches stretch to up to 8 s. Any motion brings everything back at once. The event log also appends instead of rewriting itself for every candidate.
- **Lighter driving mode.** While driving, the gyro runs at 50 Hz (was 100) and the barometer at 10 Hz (was 25), and sensor batches last 4 s (was 2), so the processor wakes half as often. The accelerometer stays at 200 Hz, and GPS is unchanged. Plugged in, the quicker settings are kept.
- **Quick Settings tile.** A Crash Guard tile in Quick Settings turns Driving mode on or off, even with the app closed. It shows Off, On, or On · Idle, follows changes made in the app or by auto trip detection, and opens the app if precise location isn't granted yet. On a locked phone it asks you to unlock first. After a tap the tile changes straight away, and while the panel is open it follows Driving mode even when the app shortcut or auto trip detection changes it. To add it: swipe down twice from the top, tap the pencil (edit), and drag **Crash Guard** into your panel.
- **App shortcut.** Long-press the Crash Guard icon to see one shortcut, **Driving mode · On/Off**. Tap it to switch Driving mode the other way; the same shortcut turns it on and off, and it can be pinned to the home screen. It works without opening the app (the app opens if precise location isn't granted yet), shows a short "Driving mode on" or "Driving mode off" message, and its label follows the real state where the launcher allows. Its icon is the Crash Guard logo on the app's dark background, like the app icon: a filled mint shield when Driving mode is on, and a muted outline when it is off.

**Trade-offs**
- A rollover at parking pace (under 25 km/h when it starts) is not detected as a rollover.
- A hard hit on a crawling or stopped car that also flips an unmounted phone over half a turn won't alert.
- A jolt can wait up to about 4 s instead of 2 s before its batched sensor data arrives, so the countdown can start a little later.

## What's new in 0.1.1

- **No alerts while you're on foot.** An alert now needs real vehicle speed: 25 km/h or more on accurate GPS in the last 90 s (3 min while Activity Recognition still says you're in a vehicle). Footsteps, a walking or running rhythm, or Activity Recognition seeing you walk or run cancel a possible crash below 30 km/h, and a phone spinning in your hand or pocket without vehicle speed is a tumble, not a rollover (0.1.1 only caught tumbles that ended upright). This fixes the false alerts from running for a bus and from pocketing the phone after getting off.
- **U-turns no longer set off an alert.** Rotation is split into the car turning (yaw) and the phone rolling or pitching, and a candidate needs a genuine sharp impact plus independent corroboration.
- **Trip detection fixes.** Walking (even briskly, or with GPS drift) no longer starts Driving mode, Driving mode ends sooner after you get out (walking away, 2 min standing still, or the car Bluetooth disconnecting), and running after getting out no longer keeps it on.
- **No leftover trip notification.** The Driving mode notification disappears when a trip ends, and there's no "Trip ended" note any more.

## How detection works

The design is original and based on publicly described principles of phone crash detection: multi-sensor fusion, a context gate and a scored classifier. No vendor code or models are used.

1. **Sensors, batched in the sensor hub.** Driving mode watches the raw accelerometer (200 Hz), gyroscope (100 Hz) and barometer (25 Hz), batched by the sensor hub so the main CPU can sleep. On a possible hit it switches to the fastest rate (see *Battery design* below). It keeps several seconds in ring buffers. It also reads location at an adaptive interval (Fused Location when Play services is present, otherwise raw GPS), Activity Recognition's in-vehicle state, and, optionally, the microphone (off by default). From the mic it keeps only loudness and band-energy numbers, never audio. If a sensor is missing, its features count as unknown and add nothing to the score.
2. **Trigger.** A linear-acceleration spike of at least 2.5 g, or fast **roll/pitch** (about 150° within a second), opens a *candidate*. Turning (yaw, rotation about gravity) never opens one.
   - **Gravity follows the phone.** Around a candidate the gyro carries the gravity direction through every rotation. A phone tipping or sliding in a cupholder isn't read as linear acceleration, and rotation splits into **yaw** (the car turning) and **roll/pitch** (rollover).
3. **Features** are computed over windows from 1.5 s before the trigger to 3 s after it:

   | Feature | What it captures |
   |---|---|
   | Peak g, jerk, pulse duration | How hard and how long the hit was. Crash pulses last tens of ms or more; drops onto a hard floor are a few ms. |
   | Delta-v | Linear acceleration integrated over the pulse, i.e. the velocity change. |
   | Horizontal fraction | Crashes push sideways or lengthways. Potholes and speed bumps are vertical. |
   | Lateralness / direction | Impact direction against the car's long axis. Crash Guard learns that axis while you speed up and brake, so it can label a hit front, rear or side. |
   | Rotation (roll/pitch only), orientation change | Rollover: degrees rolled or pitched (gyro, yaw excluded) and how far the phone ended up tilted. |
   | Yaw, turn match | Degrees turned about gravity. When the GPS bearing change agrees with it, and the hit was under 4 g with little roll, it's an ordinary turn. That counts against a crash, and the heading change then adds nothing. |
   | Barometer rise | A cabin pressure spike from airbag deployment or crushed bodywork. The S26 has a barometer. |
   | Loudness, sound shape | A sharp bang well above the background, with crash-like low thump or high glass energy (FFT). |
   | Speed at impact, speed drop, heading change | From GPS / Fused Location before and after the impact, including spinning. |
   | Stillness after | Time stopped (GPS), or motionless by the IMU when GPS is lost (tunnels). |
   | Secondary impacts | Further hits within the same event. |
   | **Guards:** free fall before the hit, still driving afterwards | Strong negative weights: a dropped or tossed phone, or a bump the car drove through. |

4. **Context gate: a vehicle, not your feet.** A candidate can only fire if the GPS showed **vehicle speed (25 km/h or more, on two accurate fixes no more than 15 s apart) in the last 90 s**, or in the last **3 min** while Activity Recognition still says you're in a vehicle. Running for a bus reaches 15–20 km/h, so a lower bar can't tell a sprint from a car. Activity Recognition's "in a vehicle" now ends the moment it says walking, running or on foot, instead of waiting for an exit event that can come minutes late.
   - **On-foot veto.** Below 30 km/h, a candidate is dropped if the accelerometer shows a **walking or running rhythm** in the 6 s before it (regular footfalls, 1.25–4 steps/s), the step detector counted **4 or more steps in the 20 s before** or **6 or more after**, or Activity Recognition said walking or running since the vehicle last moved (within 2 min).
   - **Vehicle speed for rotation.** Rotation, rollover, speed drop and "stopped afterwards" only count when the vehicle was doing 25 km/h or more in the 10 s before. Below that, half a turn or more of roll/pitch (180°) is a **phone being handled or tumbling** in a hand, pocket or on a seat, and is dropped outright, wherever it ends up.
5. **Genuine impact required.** Before any score counts, the hit must be a short, sharp pulse: peak at least **3 g on Low** or **2.5 g on Normal and High**, with a minimum jerk (80 / 60 / 50 g/s). The only exception is a **confirmed rollover**: at least 150° of roll/pitch and a tilt of 60° or more that is still there at decision time, at vehicle speed, meaning 25 km/h or more at the last GPS fix before the trigger (not just in the 10 s before: a car that has already slowed to a crawl is parking). A car that goes on at 20 km/h or more afterwards is never an alert. A rollover also needs a peak of at least 2.5 g.
6. **Corroboration.** Independent signals must back the impact: a speed drop of half or more, being stopped 2 s or more, a pressure rise, a crash-like bang, delta-v of 8 km/h or more, further hits, or 90° of roll/pitch. **Low needs two**, Normal and High one.
7. **Score.** A logistic model: `p = sigmoid(bias + Σ weight × ramp(feature))`. The weights are hand-tuned, and every weight, ramp, window and threshold is in `detection/DetectionConfig.kt`. The alert fires if `p` reaches the **Sensitivity** setting: Low 85 %, Normal 70 %, High 50 %. Speed at impact is the last fix before the trigger, not the fastest of the last few seconds, so slowing for a turn doesn't look like a crash-sized speed drop.
8. **Decision timing.** The verdict comes once the car has stayed stopped for 5 s, as soon as it is clearly driving on (20 km/h or more), or at most 15 s after the trigger.

Every candidate, fired or not, is saved on the phone with all its features and each term's contribution to the score. The **Events** screen shows them (tap a card for the full breakdown), and **Export** shares the log as JSON for tuning. Up to 300 events are kept, and nothing leaves the phone unless you share it.

### Scenarios covered by tests (synthetic traces)

These fire: frontal crash at 40 and 50 km/h (with or without mic, and with accelerometer only), rear impact, rollover, side impact while stopped at a light, a side impact in the middle of a turn (on Low), severe impact after slowing from 40 to 18 km/h, a side impact after a minute at a red light, a full roll at 60 km/h, crash in a tunnel with no GPS after impact, and a phone thrown off its mount.

These never fire, on Low, Normal or High: a slow U-turn (15–25 km/h, 180° in 3–5 s), a **quick U-turn with a pause to check traffic while the phone tips, swivels and knocks its holder at 2.6–3.2 g** (a 0.1.0 false alarm, which fired even on Low), a U-turn with the phone sliding in the cupholder and 1.5–2 g bumps, a U-turn then parking at the kerb, a three-point turn, a roundabout, and a sharp turn then stopping.

These don't fire: mild bump at 15 km/h, phone dropped while parked, phone dropped in a parked car, phone dropped while driving, phone tossed on the seat, pothole, speed bump followed by stopping at a signal, hard braking (doesn't even open a candidate), impact followed by driving on, slowing gradually long after an impact, and anything more than 90 s after the last drive (3 min while Activity Recognition says vehicle), or in a trip that never reached 25 km/h.

**On foot never fires, on any level:** running for a bus straight after a ride with the phone flipping in your hand and knocking your fingers at 3.5–4 g, sprinting with the phone in a pocket, the phone dropped while running (free fall, 9 g, tumble), jogging, and getting off and pocketing the phone (130° flip, 6.5 g knock) with a walk before it or steps after it.

**Recorded false alarms.** All 14 alerts in real exported logs (from 0.1.0, a pre-release test build and 0.1.1), plus three logged near misses, are replayed through the current decision, and **all 123 candidates logged by 0.1.1 and its test build (7–9 Dec) are replayed as well**: none fires, on any level. They include running for a bus (6 Dec, 19:02), getting off and pocketing the phone (6 Dec, 10:52), pulling into a parking spot and taking the phone out of its mount (7 Dec, 17:59) and the phone flipping over in a crawling car (9 Dec, 11:55).

Every scenario runs three ways: at 400 Hz with GPS every second; at the **watch rates** (200 Hz accel, 50 Hz gyro, 10 Hz baro, 4 s batches, adaptive GPS, burst after a 0.5 s delay); and at the **100 Hz floor** used on phones with a small sensor FIFO. All fire / no-fire results are the same at watch rates. For the frontal crash, the features and score at watch rates are checked against 400 Hz (score within 5 points). At the 100 Hz floor, the 8 ms phone drops on a hard floor no longer even open a candidate, which is still a no-alarm result.

## Battery design

The goal: as little battery as possible without weakening detection.

- **Sensor hub batching.** Crash Guard uses the *wake-up* accelerometer and asks the sensor hub to hold samples for up to 4 s (`maxReportLatency`; 2 s while charging). The CPU sleeps and wakes about 15 times a minute to read a batch, instead of staying awake. It checks the FIFO size, and if the hub can't hold 2 s for all three sensors, it lowers the watch rate (never below 100 Hz accel / 50 Hz gyro / 10 Hz baro).
- **No permanent wake lock.** Earlier debug builds held one all drive. This release takes a 30 s wake lock only during a candidate, alert or call chain, renewed while busy. Phones with no wake-up accelerometer or no FIFO fall back to the old always-awake mode (shown in Settings › Battery as *CPU kept awake*).
- **Watch → burst.** A spike in the watch stream flushes the FIFO and adds a fastest-rate, unbatched listener until 5 s after the event ends. The 1.5 s before the trigger comes from the watch rate.
- **Adaptive location.** 1 s during a burst, 2 s when speed is changing, 5 s at steady cruise, low-power location every 2 s when stopped. Paused entirely once the accelerometer has shown no motion for 1 min *and* speed is ~0 (or no fix is arriving). The passive provider (other apps' fixes) is always used for free. The passive provider (other apps' fixes) is always used for free.
- **Mic off by default.** If you turn it on, it records loudness continuously, because the bang happens at the moment of impact and can't be captured afterwards.
- **Two stages while Driving mode is on.** *Vehicle*: full detection, as before. *Idle*: the phone has been still, location is paused and sensor batches are longer. Motion switches back to vehicle mode straight away, so detection is not delayed when a drive resumes; a crash into a parked, still car is still seen by the accelerometer at the watch rate.
- **No polling.** A 1 s timer runs only during a burst. The UI stops collecting state when the app is in the background.
- **Auto trip detection** uses Activity Recognition, passive location and the step detector, which cost almost nothing while you're not driving. A short GPS speed check runs only on a vehicle hint.

**Expected drain (estimates, not measured on the S26).** These come from public component figures, not a power meter. The real numbers depend on the phone, signal and screen.

| | Earlier debug builds | 0.1.0 and later |
|---|---|---|
| CPU | Awake all drive (wake lock) | Asleep between 2 s batches |
| Sensor samples handled | ~1,000/s | ~325/s (burst only on a candidate) |
| GPS fixes at cruise | 60/min | 12/min |
| Rough drain while driving | ~8–12 %/hour | ~3–6 %/hour, mostly GPS |
| Driving, 0.1.2 (estimate) | — | GPS unchanged and still the biggest part; sensors and CPU wake-ups lower, so a little less than above, perhaps ~2.5–5 %/hour |
| Not driving, auto trip on | negligible (AR transitions) | well under 1 %/hour (AR updates, passive location, step detector; the trip watcher adds about nothing). Each GPS speed check costs up to 3 min of GPS. |
| Driving mode left on while parked and still (estimate) | — | before 0.1.2: high-accuracy GPS every 2 s all the time, roughly 2–5 %/hour. In 0.1.2: location paused and 8 s batches, well under 1 %/hour |

Settings › Battery shows the live mode (sensor hub batching, or CPU kept awake), the watch rates and the location tier.

### What the battery work costs detection

- Pulse shape and peak are measured at the watch rate (200 Hz, 100 Hz on small-FIFO phones). At 100 Hz, impulses under ~10 ms are blurred, which mostly affects drops, not crashes.
- The alert can start up to ~2 s later because of batching.
- Between fixes at cruise there are 5 s gaps, so the speed-at-impact window is 6 s, and GPS goes to 1 s right after a jolt.
- The mic cue is off unless you turn it on.

## Auto trip detection

**Settings › Auto trip detection: starts and stops Driving mode for you.** When it's on, trip detection takes priority: it also stops a Driving mode you started by hand once the trip ends. When it's off, Driving mode only starts and stops when you tap.

**Start (aim: under a minute).** Any of these:

- your **car Bluetooth** connects. Pick it under Settings › Car Bluetooth (needs *Nearby devices*). Only that device counts: earbuds and watches never do. Instant.
- **Android Auto / car mode** turns on. Instant.
- **GPS confirms vehicle travel.** Only fixes accurate to ±20 m count, and a fix's own speed counts only when its speed accuracy is good. Over the last 30 s:
  - the **median** speed is at least 22 km/h,
  - the straight-line distance covered is at least 200 m,
  - and that distance matches the speed.

  A single 30 km/h jitter spike can't move a median, and GPS wandering round one spot covers no ground. If a bicycle was seen in the last 3 min, the bar is 35 km/h.
- **Activity Recognition plus GPS.** Activity Recognition never starts a trip on its own. It must be sure (IN_VEHICLE at 85 % or more, or IN_VEHICLE in consecutive updates spanning a minute) *and* GPS must show at least 15 km/h over 120 m.

**Walking veto.** If Activity Recognition said walking, on foot or running in the last 2 min, or the phone's **step detector** counted steps in the last minute, only a sustained 30 km/h can start a trip. Car Bluetooth and car mode are exempt. Every held-back start goes in the trip log with its reason (for example *steps in the last minute · 24 km/h median, need 30 km/h*). During a trip, speed under 25 km/h while you're on foot (steps or walking/running) doesn't count as the trip still moving, so running for a bus after getting out lets Driving mode end.

A vehicle hint (Activity Recognition ≥ 30 %, or speed ≥ 12 km/h) turns on a **GPS speed check**: high accuracy every 5 s, for up to 3 min, ending as soon as a trip starts. After one check, weak hints wait 5 min before the next. In tests, a real car start begins Driving mode about 40 s after pulling away. A bus starts once it's moving and you've stopped walking, which is allowed.

**Stop.** Never during a candidate, alert or call chain; it waits until they end. Otherwise any of:

- **steps** after the vehicle stopped, and no movement for 60 s.
- IN_VEHICLE **exit** followed by walking, or 2 min with no driving.
- **walking** (confidence ≥ 70) and no movement for 90 s.
- **still**: Activity Recognition says still since the stop, with no in-vehicle reading at all since, and no movement for 2 min. This applies whether GPS is paused or not.
- car Bluetooth **disconnects** and no movement for 45 s.
- **stationary for 4 min**. This becomes 10 min while the car Bluetooth is connected, or after a manual start that never moved and has no other signal.

The first five are ignored while the car Bluetooth is connected.

Red lights and traffic don't stop it:
- Crawling counts as moving, but only on accurate fixes (±20 m). Indoor GPS that wanders at 3–10 km/h isn't crawling.
- Any in-vehicle reading from Activity Recognition resets the clock, and blocks the still rule.

A saved "car connected" is checked against Android when the app starts, when the trip watcher starts, every 5 min in Driving mode, and when you change the car. A missed disconnect can't keep Driving mode on. Each stop's reason goes in the trip log.

**Notifications.** When Driving mode turns off, its notification simply disappears. There is no *Trip ended* note. The only notification left is the trip watcher's silent one. If you stop Driving mode yourself during a trip, auto-start waits until that trip ends.

If you stop Driving mode yourself while you aren't travelling (trying it at home, say), auto-start isn't paused at all. A pause never lasts more than 2 hours.

### Trip watcher

**Settings › Trip watcher** (on by default with auto trip detection) runs a tiny foreground service with a silent *Watching for trips* notification. It uses no location, no wake lock and no timers. Its only sensor is the hardware **step detector**: a non-wake-up sensor on the sensor hub, batched, which never wakes the phone. It needs the *Physical activity* permission that trip detection already uses. It exists so the phone treats Crash Guard as active: Samsung can otherwise put a closed app to sleep and stop delivering its Activity Recognition, Bluetooth and location broadcasts. It also re-registers those signals when it starts, and listens for car mode, which only reaches running apps. It starts again after a reboot and an app update, stays on when you swipe the app away, and Android restarts it if it's killed. When a trip starts it asks for full Driving mode as usual.

Battery cost: close to zero. A foreground service that does no work doesn't wake the CPU. The step detector draws a fraction of a milliamp on the hub, and its steps wait in the FIFO until the phone wakes for something else. The cost is the app staying in memory (tens of MB of RAM). Turn it off if you'd rather not see the notification; detection then depends on Samsung delivering broadcasts to a closed app.

### When a background start is blocked

Android limits starting Driving mode from the background. Crash Guard asks normally; if Android refuses, it retries once from an exact alarm 2 s later; if that fails too, it posts **Trip detected · tap to start Driving mode**. Every attempt and refusal goes in the trip log. With **Unrestricted battery** and **Location · all the time** allowed, background starts should go through.

### Diagnostics

- **Events › TRIP LOG** keeps every Activity Recognition, Bluetooth, car-mode and location signal the detector received, every registration, every start attempt and any error, newest first (about the last 1,000 lines). **SHARE** sends it as text.
- **Settings › Detector status** shows whether trip detection is registered and when, the last signal and when it came, anything missing (permissions, unrestricted battery) and whether the trip watcher runs.
- Trip detection re-registers when the app opens, at every app start (at most hourly), on boot, after an update, when the trip watcher starts, and every 6 hours from an inexact alarm.

Caveats:
- The speed check and passive location need *Location · all the time* and Play services. Starting from the background needs **Unrestricted battery**.
- Without the trip watcher there are no steps while idle, so the walking veto relies on Activity Recognition.
- A jam stopped dead for over 4 minutes with no car Bluetooth and no vehicle signal from Activity Recognition can end the trip. So can a red light over 2 minutes where Activity Recognition reports pure *still* with no in-vehicle reading at all. Either way the trip restarts once you move.

### Honest comparison with Pixel and iPhone crash detection

| | Pixel / iPhone | Crash Guard |
|---|---|---|
| Model | Trained on large real crash datasets and crash-test footage | Hand-tuned weights checked only against synthetic traces |
| Sensors | Up to 256 g+ accelerometers (recent iPhones), barometer, gyro, GPS, mic, deep OS integration | The S26's own sensors (consumer accelerometers saturate at about 8 to 16 g), barometer, gyro, GPS, mic |
| Always on | Runs in the system | Only in Driving mode (manual or auto trip), with a foreground service |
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

## Install and first run on the Galaxy S26

1. Download `CrashGuard-0.1.2.apk` from the [latest release](https://github.com/SahilKashid/crash-guard/releases/latest) and open it. Allow installs from your browser or My Files if asked. It installs over 0.1.0, 0.1.1 and the earlier test builds and keeps your settings.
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
   - **Auto trip detection:** Allow *Physical activity*. This also turns auto trip detection on.
   - Optional: **Appear on top**, **Microphone** (loud-bang cue, uses more battery), **Nearby devices** (car Bluetooth).
4. **Settings:** set the call order, rounds, final number, countdown and Sensitivity (start with Normal). Turn on **Auto trip detection** and pick your **Car Bluetooth** if you have one.
5. Tap **TEST CRASH**, then **LOCK TEST** with the screen locked. Check that the planned call chain is right.
6. Drive with the phone in a **fixed mount**. A loose phone gives weaker and less consistent readings. Afterwards, look at **EVENTS** to see what it noticed.

## Limitations

- These are thresholds and weights tuned on synthetic traces. Real crashes, mounts and cars differ. Treat Sensitivity and the event log as your tuning tools.
- **Low-speed and long-stop trade-off.** No alert unless the vehicle did 25 km/h or more in the last 90 s (3 min if Activity Recognition says vehicle). A crash in a trip that never got that fast, or a hit after more than 3 min standing still, won't alert. Below 25 km/h at the trigger a rollover doesn't count (a car that rolls at parking pace is not detected), half a turn or more of roll/pitch there counts as a handled phone (a rear-end hit on a crawling or stopped car that also flips an unmounted phone over won't alert), and below 30 km/h a walking rhythm or steps veto the alert; very rough roads could in principle look like a gait at low speed.
- The accelerometer saturates at about 8 to 16 g, which caps the peak and delta-v the app can see in severe crashes.
- Detection only runs in Driving mode. It still uses GPS throughout the drive; on long trips keep the phone charging.
- If auto trip launches Driving mode in the background, Android withholds the microphone, so the sound cue only works when you start Driving mode from the app.
- The heading axis (which way is front or side) is learnt only after a few clear speed-ups or brakes, and resets when the phone is moved in its mount.
- For call-chain limits (answer detection, voicemail, 112), see *How the call chain decides "answered"* above. **STOP CALLS** stops further calls but doesn't hang up the current one.
- SMS goes out on the default SMS SIM. If Samsung is set to *Ask every time*, pick a default under *Settings › Connections › SIM manager*.
- If the phone is unlocked and you're in another app without *Appear on top*, the countdown shows as a heads-up notification (with the alarm) instead of taking over the screen.
- The release APK is signed with the same key as the earlier debug builds, so it installs over them. It is a sideloaded app, not from Play Store.

## Build

Requirements: JDK 17 and the Android SDK (compileSdk 37).

```sh
./gradlew testReleaseUnitTest assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

The release build is minified with R8 and resource shrinking, and signed with the Android debug keystore so it upgrades a debug install in place.

- applicationId: `dev.sahilkashid.crashguard`
- minSdk 29, targetSdk 37
- Latest release 0.1.2 (versionCode 12). 0.1.1 was versionCode 7 and 0.1.0 was versionCode 4; the other versionCodes were pre-release test builds.
