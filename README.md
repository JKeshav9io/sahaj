# Sahaj

Someone who knows exactly which photo they want to send may still need help finding it in WhatsApp. A family member on the phone might say, "Tap the paperclip," then spend the next few minutes trying to work out which screen is open.

Sahaj is a multilingual voice assistant being designed for older adults and people with limited digital literacy. It helps people ask in their own words, hear one step at a time and see which control an instruction refers to. Planned Form Assist would explain browser forms. Optional Document Assist would answer questions about a PDF the user chooses. The user stays in control.

**Sahaj currently guides users through increasing Font size in Android Settings.** Voice guidance passed on a Pixel 8 Pro running Android 17 over USB and hosted TLS/WSS on cellular. The [local text-only test](mobile/README.md#text-only-settings-check) also works without a gateway or provider key.

In the debug APK, hold to talk and ask for larger text. Saaras transcribes the request. The default v1 path uses Sarvam 105B for intent and guidance. The opt-in Assistance v2 path supports Settings clarification, corrections, Why, Repeat and language preferences through a rule-based planner. Kotlin validates the live Font size control and highlights it. Bulbul speaks accepted guidance, and Kotlin verifies the font-scale increase after you adjust it. A verified goal retires, and the Settings panel offers Done or a return to Sahaj for another request. Notification Stop remains available. See the [USB setup and Pixel results](mobile/README.md#usb-voice-to-voice-settings-test).

## Why screen context matters

A set of instructions can become confusing after a single unexpected tap. A menu opens in a different place, two contacts have the same name, or a shopping app shows several nearly identical packs. Following a written guide now requires figuring out where the instructions and the screen diverged.

Sahaj's goal is to help people recognize what happened, recover and gradually feel comfortable doing the task on their own.

## How a session could work

Imagine shopping for flour. You tap Help and speak in Hinglish.

> **You** — "Mujhe 5 kilo atta chahiye, 350 rupaye tak."
>
> **Sahaj** — "Look for the 5 kg pack. I've highlighted it."

You open the similar-looking 10 kg pack. Once the product page shows the selected weight, Sahaj could compare it with your request without waiting for you to ask again.

> **Sahaj** — "This pack is 10 kg. Tap the size selector to look for 5 kg."
>
> **You** — "Actually, make it 2 kg."
>
> **Sahaj** — "Okay, 2 kg. Your limit is still Rs 350."

If the selected pack and price are visible, the next step can refer to that item. If the price is unclear, Sahaj should say so. You decide whether to add the item to the cart. Guidance ends before checkout.

## Planned capabilities

Intent Guard would compare visible selections with the current goal. Explain Why would add context when requested or when a choice needs it. Adaptive guidance would offer a hint, highlight or another route. Learn & Fade is a later, voluntary option for reducing routine prompts.

The verified workflow covers increasing Font size in Android Settings. Wi-Fi troubleshooting, WhatsApp and communication, Maps, shopping and a restricted, read-only synthetic payment demonstration are planned.

- **Form Assist** is planned after the first working Android Settings voice workflow. It would explain visible fields, errors and upload requirements in Google Forms event registration and two fictional examples, a scholarship application and a residence certificate application. Sahaj would pause on unverified pages and in file pickers, requiring explicit resume. Users review, choose files, upload and submit.
- **Document Assist** is a stretch goal. Users would select a non-sensitive PDF and separately consent to remote processing before asking for a summary, checklist, eligibility criteria or deadlines with page or section references where available. Answers would use extracted evidence, flag gaps and leave personal eligibility undecided. Viewing a PDF in another app would give Sahaj no access.

## Current USB implementation

```mermaid
flowchart TD
    U[User] --> F[Flutter Android interface]
    F <-->|Platform channels| K[Kotlin Android runtime]
    A[Active AccessibilityService events] --> K
    K <-->|Authenticated ADB USB loopback| B[Python WebSocket gateway]
    K --> O[Highlight, caption and audio playback]
    B --> S[Saaras v4 Realtime]
    B --> R[Sarvam 105B Conversations]
    B --> T[Bulbul v4 Flash]
```

The debug APK connects to the Python gateway through ADB USB reverse in USB mode. In hosted mode, it connects to FastAPI over TLS/WSS using invite-based access. Both modes use separate WebSocket connections for push-to-talk and guidance. The hosted backend binds both routes to one authorized demo session. Kotlin owns activation, screen eligibility, microphone capture, playback and completion.

## Privacy and storage direction

The MVP would require no login or registration. Microphone capture and semantic screen observation would run only during a visibly active session. No screenshots or screen recording. Local safety checks would pause assistance on lock, permission loss or sensitive or unsupported screens, immediately cancelling obsolete guidance and audio.

The only planned device write is optional confirmed dictation. Users start it in a selected, editable, non-sensitive field and confirm the exact text and field label. Kotlin would recheck the unchanged target, insert once and verify locally. Any uncertainty means manual entry. No automatic taps, declarations, uploads or submissions.

Android DataStore would hold optional display name, language, speech speed, guidance, onboarding, consent and personalization preferences. Android permissions would be checked separately. Users could opt out and delete personalization. Optional Room/SQLite storage would hold workflow counts for Learn & Fade and user-configured trusted contacts. Offline troubleshooting would use bundled JSON.

The backend would use short-lived demo tokens, rate limits, bounded sessions and temporary RAM only. No cloud database, embedded secrets, raw personal logs or persistent audio, transcripts or PDF content. Document Assist depends on verifying provider processing and retention limits first.

## Technology

- Flutter 3.35.3 and Dart 3.9.2 for the interface, with a native Kotlin runtime for the debug Settings workflow.
- Python 3.11 WebSocket gateway with Ruff, pytest and a pinned requirements lock file.
- GitHub Actions workflows exist for backend and mobile checks. Their hosted CI results have not been verified here.

## Repository structure

```text
sahaj/
|-- .github/
|   `-- workflows/
|       |-- backend-ci.yml
|       `-- mobile-ci.yml
|-- backend/
|   |-- app/ (USB gateway, guidance and provider adapters)
|   |-- scripts/sarvam_smoke_test.py
|   |-- tests/test_smoke_script.py
|   |-- pyproject.toml
|   |-- requirements-runtime-lock.txt
|   `-- requirements-lock.txt
|-- contracts/ (versioned Settings voice protocol and fixtures)
|-- docs/README.md
|-- evaluations/README.md
|-- mobile/
|   |-- README.md
|   |-- android/ (Kotlin app and Gradle wrapper)
|   |-- lib/main.dart
|   |-- test/widget_test.dart
|   |-- pubspec.yaml
|   `-- pubspec.lock
|-- .editorconfig
|-- .gitattributes
|-- .env.example
|-- .gitignore
`-- README.md
```

Private requirements and planning documents are outside the public repository.

## Getting started

### Backend

From the repository root in PowerShell, use Python 3.11:

```powershell
cd backend
py -3.11 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements-lock.txt
python -m ruff check .
python -m ruff format --check .
python -m pytest -q
```

The USB voice gateway and optional live Sarvam smoke test need a key. From `backend/`, create `.env` if missing, then set `SARVAM_API_KEY` there.

```powershell
if (-not (Test-Path .env)) { Copy-Item ..\.env.example .env }
```

After setting the key, run the following only if you intend to make a live request.

```powershell
python scripts/sarvam_smoke_test.py
```

### Flutter Android foundation

Use Flutter 3.35.3 and Dart 3.9.2 with the Android SDK configured. From the repository root:

```powershell
cd mobile
flutter pub get
flutter analyze
flutter test
```

See the [USB voice-to-voice test instructions](mobile/README.md#usb-voice-to-voice-settings-test) for the debug APK, gateway and device setup.

The repository also includes a hosted FastAPI entry point for the same two routes. From `backend/`, `docker build -t sahaj-hosted:local .` builds the image with `requirements-runtime-lock.txt`. Local tests and CI use `requirements-lock.txt`, which includes the runtime lock and development tools. The hosted entry point reads `PORT`, `SARVAM_API_KEY`, `SAHAJ_HOSTED_INVITE_SHA256` (the lowercase hex SHA-256 digest of a randomly generated demo invite) and `SAHAJ_HOSTED_SIGNING_KEY` (a separate random secret of at least 32 characters). Configure credentials as runtime variables. Use a single replica and `/ready` for platform health checks. The image expects managed TLS at the host edge. The Railway Docker build and [unplugged Android test over cellular](mobile/README.md#hosted-settings-debug-build) passed.

## Development status and limitations

| Scope | Status |
| --- | --- |
| Current implementation | Debug Settings guidance with Saaras push-to-talk, 105B intent and guidance, Kotlin validation and Bulbul playback over USB or hosted TLS/WSS. |
| Completed milestones | M0 assessed cross-app feasibility. M1 added a local [shared screen observer](mobile/README.md#shared-screen-observation) in debug shadow mode. The existing Settings workflow still controls highlights and guidance. |
| Next milestone | M2 will define the shared session protocol and add an opt-in Settings path. The current voice workflow still uses v1. |
| Verified on Pixel 8 Pro | USB clarification, playback interruption and restart recovery. Hosted cellular with USB disconnected covered explicit intent, live target guidance, manual Font size adjustment, Stop and fresh-session recovery after network loss. |
| Planned | Broader app and Settings coverage, Form Assist, preferences and offline guides. Confirmed dictation and Document Assist remain optional. |

Device evidence covers one Pixel 8 Pro. Broader Android compatibility, dedicated Wi-Fi, hosted CI results, end-of-speech to audible latency and reliability beyond the tested cases remain unverified. See the [voice results](mobile/README.md#day-2-pixel-results) and [M1 results](mobile/README.md#m1-verification).

## Acknowledgements

Sahaj is being developed for the Sarvam Year-End AI Hackathon, using Sarvam AI services.
