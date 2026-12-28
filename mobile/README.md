# Sahaj Android

## Text-only Settings check

Use an English-language test phone with USB debugging enabled, Android SDK platform-tools on PATH and JDK 21. From `mobile`, run the following in PowerShell with one phone connected.

```powershell
flutter pub get
flutter build apk --debug
adb -d install -r build/app/outputs/flutter-apk/app-debug.apk
adb -d shell am start -n com.sahaj.mobile/.MainActivity
adb -d logcat -T 1 -v time 'SahajProbe:I' '*:S'
```

1. Enable Sahaj accessibility, microphone and notification access. The debug service requires these permissions. **Start text-only test** uses a sample request and captures no audio. No gateway or API key is needed.
2. Choose **Start text-only test**, then long-press and release **Hold, then release to submit**. Choose **Open Display Settings** and open **Display size & text**.
3. Check that the cyan outline surrounds **Font size** and leaves the control touchable. With Auto-rotate enabled, turn the phone to landscape and back. Check alignment once the control is fully visible in each orientation.
4. Increase Font size one step yourself, check completion and restore the original value. In a separate session, changing only Display size should leave the goal pending. Restore that value too. End each session with notification **Stop**.

## Shared screen observation

In debug builds, `SettingsProbe` runs a local comparison on eligible Font size scans. The existing Settings code owns navigation checks, highlights, audio and completion. The shared observer only reports diagnostic differences and counts. No shared snapshot is sent to the gateway.

The Android adapter checks window ownership and restricted fields before reading semantic evidence. A bounded scan skips safe hidden subtrees and produces an immutable snapshot of classified roles, relationships, state and geometry. It retains no raw screen strings or Android nodes. The Settings adapter resolves a unique range or associated container. Clipping, occlusion, ambiguous evidence and stale observations prevent a shared target. Matching independent scans must span at least 200 ms. Losing eligibility invalidates the evidence.

An unknown window immediately clears the highlight and allows one second for recovery. A confirmed orientation change allows up to five seconds from the start of that transition, including time already spent recovering. Repeated callbacks cannot renew the budget. A fresh eligible scan and alignment check are required to verify the target again. Active System UI pauses the test. Persistent obstruction can end it. Stop is terminal.

## M1 verification

On a Pixel 8 Pro running Android 17, the text-only checks covered Font size completion, wrong-control protection, interruption, Stop and correct outline placement in portrait and landscape. Across 449 observations, the observer recorded 322 target matches and 11 transitional differences. Samples also include settling and scans without a shared target. These counts do not measure accuracy across apps. See `shadow samples` for interval summaries and `shadow diff` for classified disagreements.

The verified build passed 156 Kotlin tests including the optional private replay, 47 backend tests and 6 Flutter tests. Flutter analysis and Ruff passed. Android lint still reports 14 pre-existing errors and 13 warnings. No new findings appeared against the pre-M1 baseline. See [regression checks](#regression-checks) for the public test procedure.

## Settings feasibility test

From this directory, use Flutter 3.35.3 and build a debug APK.

```powershell
flutter pub get
flutter build apk --debug
```

For a USB retest with only the test phone connected, use two PowerShell terminals. In the first, from this directory, run the following.

```powershell
flutter run -d (adb -d get-serialno)
```

In the second, start a filtered log before activating the test.

```powershell
adb -d logcat -T 1 -v time 'SahajProbe:I' '*:S'
```

Use English system labels. Confirm accessibility, microphone and notification access after installation. Tap **Start test** and expand the LOW importance notification to confirm **Stop** is available. Close the shade before **Open Display Settings**. If the notification is missing, stop in Sahaj and check app and channel settings. Android's active notification list cannot prove actual visibility.

Open **Display size & text** under **Display & touch**. Confirm the cyan outline surrounds only **Font size** and leaves its controls touchable. Speak for five seconds, increase Font size one step, wait for verification, then restore the original value. Expand the notification and tap **Stop**. Return to Sahaj and check both counters and change detection.

Look for `notification active with Stop`, `method=semantic-container` or `method=range`, `fontScale baseline established`, `overlay attached`, `target verified`, `AudioRecord first frames`, `font size change detected` and a final `session stop` summary. Frame counts indicate successful mono reads and do not establish speech quality. No audio is saved.

A compact accessibility tree can expose the title and both buttons without their slider frame. If a complete scan finds this pattern on the verified Font page, Sahaj temporarily requests layout nodes and checks a fresh tree. Look for `structure layouts=false`, then `structure layouts=true` with classified counts. The target still requires a unique semantic association and live bounds. Leaving the page resets the layout flag.

Android may hide silent notification icons from the status bar. Pull down the unlocked notification shade and expand **Sahaj Settings test** to reach **Stop**. No banner is expected. An active notification record does not confirm that the user can locate the action.

The two-minute session allows five seconds for notification startup and five for launch. The [window recovery rules](#shared-screen-observation) apply during navigation. A confirmed unsupported page or application ends the session. Use a fresh test for each safety check.

| Check | Expected result |
| --- | --- |
| Stop in Sahaj before opening Settings, then repeat with notification Stop during navigation | The test ends, Stop disappears and subsequent navigation cannot restart it. |
| Open Settings before starting the test | No highlight or microphone activity. From a fresh launch the counters remain at zero. |
| Open the Font size screen during the test | The outline surrounds the slider and leaves it tappable. Moving the slider sets **Font size change detected** in Sahaj. Restore the original value afterward. |
| Speak briefly while the slider is highlighted | Android shows microphone activity. The audio frame counter increases. |
| Increase Font size one step, wait for `font size change detected`, restore it, then stop the session | The outline follows the control after relayout. Both counters are positive and change detection reads Yes. Results stay in memory until the next Start or process exit. |
| In a separate run, adjust only Display size and restore it | The outline stays on Font size and change detection remains No. |
| Open the notification shade and tap **Stop** | Opening system controls suspends capture and clears the outline. Stop ends the session. |
| Lock the phone, leave Settings, or revoke a permission in separate runs | Capture and observation cease, the highlight clears, and returning to Settings does not restart the test. |

Record the phone model, Android version, and each observed result. If the target cannot be identified from accessibility information, report that screen as unsupported. The probe uses local diagnostics and discards audio immediately.

## USB Saaras voice test

Start `.\.venv\Scripts\python.exe -m app.saaras_probe` from `backend` using PowerShell with `SARVAM_API_KEY` in the local `.env` and `SAHAJ_PTT_TOKEN` set locally in that terminal. The token must contain 24 to 128 ASCII letters or digits. Keep both values out of logs and screenshots. Use `adb reverse tcp:8765 tcp:8765` for the USB test device.

In Sahaj, enter the token and tap **Start Saaras voice test**. Hold **Hold to talk** until **Listening** appears, speak a sample request, then release. Check for one final transcript. In a fresh run, open the notification shade while holding the press. Expand **Sahaj Settings test**, then tap **Stop**. Check for recorder release and `Stop tapped in notification` in Android logs, `Saaras provider stream ended` followed by `Saaras probe connection closed` in the backend terminal, and an empty transcript after returning to Sahaj.

## USB voice-to-voice Settings test

Use one USB-connected Android test device and the debug APK built above. From `mobile/`, run `adb install -r build/app/outputs/flutter-apk/app-debug.apk` with the Android SDK's ADB. Open Sahaj, enable its accessibility service, and grant microphone and notification access. Keep Android Settings in English for the tested path.

From the repository root, launch the gateway in PowerShell after installing the backend dependencies. Set \`SARVAM_API_KEY\` in the local \`backend/.env\` to your own key. Replace the token placeholder locally with a disposable token of 24 to 128 ASCII letters or digits. Keep both values private.

\`\`\`powershell
cd backend
$env:SAHAJ_PTT_TOKEN = '<YOUR_LOCAL_USB_TOKEN>'
$env:SAHAJ_GUIDANCE_MODEL = 'sarvam-105b-conversations'
$env:SAHAJ_BULBUL_MODEL = 'bulbul:v4-flash'
$env:SAHAJ_BULBUL_SPEAKER = 'simran_en_customer'
$env:SAHAJ_BULBUL_LANGUAGE = 'en-IN'
.\.venv\Scripts\python.exe -m app.saaras_probe
\`\`\`

In a second terminal, run \`adb reverse tcp:8765 tcp:8765\` using the Android SDK's ADB for the connected phone. This forwards the app's loopback connection to the gateway on the development machine.

1. Enter the same token in Sahaj's masked field and tap **Start 105B guidance test**.
2. Hold **Hold to talk** until the panel says **Listening**, say “Please make the font size bigger,” then release. To test clarification first, try “Make it bigger” and check that **Open Display Settings** stays disabled until you make an explicit Font size request.
3. Tap **Open Display Settings**, then open **Display size & text** under **Display & touch**. Expect a highlight on the Font size control and the spoken instruction “Increase Font size one step.” The microphone stays off in Settings.
4. Move the Font size control one step yourself and check the completion caption. Restore the original size. Open the notification shade, expand **Sahaj Settings test**, and tap **Stop**.
5. In a fresh session, open the shade while guidance is speaking. Check that opening the shade interrupts speech before the Stop tap and that the old audio stays silent.

To run separate live provider checks from `backend`, use `.\.venv\Scripts\python.exe -m scripts.benchmark_105b` and `.\.venv\Scripts\python.exe -m app.providers.sarvam.bulbul` with the local Sarvam key configured.

### Assistance v2 Settings check

Enable **Assistance v2** before starting the debug guidance session. Ask “Make it bigger,” then clarify “Just the letters.” Try Why, Repeat or a language preference in the Sahaj panel before opening Display Settings. v1 remains the default when the switch is off.

On the Font size screen, **Stop assistance** ends guidance. After a verified increase, **Done** ends the session and **Need more help** returns to Sahaj for an explicit new request. Restoring the original size does not reopen the completed goal. A brief notification shade interruption clears the outline and allows pending guidance to recover from fresh Settings evidence. Notification Stop remains available. These checks cover the Settings workflow.

## Day 2 Pixel results

**Day 2 USB voice-to-voice Settings workflow verified on Pixel 8 Pro, Android 17.** See the [hosted result](#hosted-settings-debug-build) for the separate cellular run.

The physical acceptance runs took place on 26 December 2026 on Android API 37.

| Scenario | Tester observation and retained evidence |
| --- | --- |
| Intent and navigation | The tester confirmed transcription, clarification with navigation disabled, and navigation enabled after an explicit Font size request. Android logged accepted finals and the corresponding clarification and Font size decisions. |
| Guidance and playback | The tester saw the highlight and heard the approved instruction, with the microphone off in Settings. Android logged guidance rendered after live target validation and normal playback draining. |
| Display size mismatch and completion | An earlier Pixel run showed “Display size changed. Increase Font size.” while the goal remained pending. The consolidated run separately recorded verified Font size increasing from 1.0 to 1.15 and restoration to 1.0. |
| Interruption and teardown | The tester observed the shade interrupting speech before notification **Stop**. Leaving the target screen also flushed playback. Retained logs show a playback flush during target loss and no restart of old playback. Android also logged normal in-app Stop and lock teardown. |
| Gateway restart | Stopping the gateway after intent acceptance ended the old session. After restart, a fresh request was accepted in a new session. Android logged guidance rendering, playback draining and notification Stop. |

Prior live checks reported that \`sarvam-105b-conversations\` passed all 10 fixtures, including both clarification fixtures, and Bulbul v4 Flash with \`simran_en_customer\` passed preflight. In the gateway restart run, the backend reported first usable PCM at 172 ms. Android separately logged playback starting 261 ms after guidance acceptance. End-of-speech to audible latency was not measured by either event.

Prior USB regression verification reported 38 Python tests, 33 Kotlin tests and passing Ruff checks. The debug APK install and physical Pixel run were verified separately. See the latest Flutter results under [Regression checks](#regression-checks). An unexpected Saaras script under automatic language detection remains a follow-up.

## Hosted Settings debug build

The hosted Settings workflow passed on a Pixel 8 Pro running Android 17 over cellular, with ADB reverse removed and USB unplugged. The tester confirmed notification Stop and successful guidance in a fresh session after mobile data was restored. Dedicated Wi-Fi coverage and hosted clarification remain unverified. Build with the approved service's exact TLS origin:

```powershell
flutter build apk --debug --dart-define=SAHAJ_HOSTED_ORIGIN=wss://<APPROVED_HOST>
```

The origin is public configuration. Enter the separately issued invite only in Sahaj's masked field. Select **Hosted Wi-Fi** and **Start hosted Settings test**, then follow the Font size and Stop checks. The current **Hosted Wi-Fi** control also works over cellular. After a disconnect, reconnect, start a fresh session, and make a new request. The USB option remains available.

## Regression checks

For the hosted remediation working tree, the tester used the original Flutter SDK from normal PowerShell. `flutter analyze --no-pub` found no issues (3.8 seconds), and `flutter test --no-pub` passed all 6 widget tests. The SDK cache permission issue was specific to the Codex sandbox. No SDK copy was required.

From this directory run the following with the existing Flutter toolchain and JDK 21.

```powershell
flutter analyze
flutter test
# Optional, only with an authorized private fixture outside the repository
# $env:SAHAJ_PIXEL_XML = (Resolve-Path ..\..\sahaj_window.xml).Path
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --rerun-tasks
Pop-Location
```

Omit the environment variable if the private capture is unavailable. The sanitized XML fixture always runs. Only the extra full replay is skipped. Keep full device dumps out of Git. JVM tests exercise decisions and ownership. Actual window delivery, Stop routing, audio hardware, configuration updates and touch-through require a physical test.
