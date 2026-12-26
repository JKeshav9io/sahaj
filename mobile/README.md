# Sahaj Android

## Settings feasibility test

From this directory, use Flutter 3.35.3 and build a debug APK.

```powershell
flutter pub get
flutter build apk --debug
```

For a USB retest with only the test phone connected, use two PowerShell terminals. In the first, from this directory, run the following.

```powershell
$adb = 'D:\Tools\Android\Sdk\platform-tools\adb.exe'
& $adb devices -l
flutter run -d (& $adb get-serialno)
```

In the second, start a filtered log before activating the test.

```powershell
$adb = 'D:\Tools\Android\Sdk\platform-tools\adb.exe'
& $adb logcat -T 1 -v time 'SahajProbe:I' '*:S'
```

Use English system labels. Confirm accessibility, microphone and notification access after installation. Tap **Start test** and expand the LOW importance notification to confirm **Stop** is available. Close the shade before **Open Display Settings**. If the notification is missing, stop in Sahaj and check app and channel settings. Android's active notification list cannot prove actual visibility.

Open **Display size & text** under **Display & touch**. Confirm the cyan outline surrounds only **Font size** and leaves its controls touchable. Speak for five seconds, increase Font size one step, wait for verification, then restore the original value. Expand the notification and tap **Stop**. Return to Sahaj and check both counters and change detection.

Look for `notification active with Stop`, `inspections=1`, `method=semantic-container` or `method=range`, `fontScale baseline=`, `overlay attached`, `target verified`, `AudioRecord first frames`, `font size change detected` and a final `session stop` summary. Frame counts indicate successful mono reads and do not establish speech quality. No audio is saved.

A compact accessibility tree can expose the title and both buttons without their slider frame. If a complete scan finds this pattern on the verified Font page, Sahaj temporarily requests layout nodes and checks a fresh tree. Look for `structure layouts=false`, then `structure layouts=true` with a slider in both button paths. The target still requires a unique semantic association and live bounds. Leaving the page resets the layout flag.

Android may hide silent notification icons from the status bar. Pull down the unlocked notification shade and expand **Sahaj Settings test** to reach **Stop**. No banner is expected. An active notification record does not confirm that the user can locate the action.

The two-minute session allows five seconds for notification startup and five for launch. After entering Settings, an unknown window clears outputs immediately. Recovery has one second (four 250 ms checks) to verify a supported page again. Repeated unknown events do not renew it. System controls pause the test until Stop or expiry. A confirmed unsupported page or application ends it. Use a fresh test for each safety check.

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

## Day 2 Pixel results

The debug APK was tested on a Pixel 8 Pro running Android 17 (API 37) on 26 December 2026.

| Check | Observed result |
| --- | --- |
| Text-only Settings | The outline marked Font size. Changing Display size alone kept the goal pending. Increasing Font size from 1.0 to 1.15 showed the completion caption. Returning Font size to 1.0 retained completion. Notification Stop ended the session with `goalComplete=true` and `frames=0`. |
| USB Saaras transcription | The tester saw “font size badhana hai.” Android logged one accepted final for the recorded turn after release. |
| USB Saaras cancellation | Opening the shade closed the voice stream and released `AudioRecord`. Notification dismissal and the explicit **Stop** action both ended their sessions. Android logged no final for those turns. After explicit Stop, the tester saw no transcript and confirmed that the backend reported the provider stream and connection closed. |

The Saaras milestone is complete. The updated debug APK matched the installed Pixel build and passed keyboard scrolling and control visibility checks at normal and increased font sizes. The tester confirmed live transcription and notification Stop. Android logged recorder release and stream closure, and the tester confirmed the backend closed the provider stream and gateway connection. ADB confirmed font scale `1.0` and physical density `360` with no override after the retest. The first of three spoken samples returned unexpected mixed script under automatic language detection. Script consistency remains under evaluation.

The updated code passed all five Flutter widget tests, including the original 800 × 600 permissions test and a 360 × 640 test with 200% text and a simulated keyboard. Flutter analysis and the debug build passed. The debug voice test connects only to Saaras. Day 2 remains in progress.

## Isolated 105B guidance test

Use the same USB tunnel, loopback gateway, and local token as the Saaras voice test. Restart the gateway after updating the backend. Set `SAHAJ_GUIDANCE_MODEL` to `sarvam-105b` or `sarvam-105b-conversations` to select a model. The conversations variant is the default until the paired live results are available. From `backend`, run `.\.venv\Scripts\python.exe -m scripts.benchmark_105b` to compare the models using synthetic requests.

Tap **Start 105B guidance test** and hold to ask for larger text. After the goal is accepted, tap **Open Display Settings** and go to **Display size & text**. Sahaj displays a caption and outlines the verified Font size control. Make the change manually. Display size changes should keep the goal pending. After increasing Font size, restore its original value and use notification **Stop**. The microphone remains off in Settings. This slice uses captions and highlights, with Bulbul disconnected.

## Regression checks

From this directory run the following with the existing Flutter toolchain and JDK 21.

```powershell
flutter analyze
flutter test
$env:SAHAJ_PIXEL_XML = (Resolve-Path ..\..\sahaj_window.xml).Path
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --rerun-tasks
Pop-Location
```

Omit the environment variable if the private capture is unavailable. The sanitized XML fixture always runs. Only the extra full replay is skipped. Keep full device dumps out of Git. JVM tests exercise decisions and ownership. Actual window delivery, Stop routing, audio hardware, configuration updates and touch-through require a physical test.
