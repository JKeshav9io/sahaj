# Sahaj

Someone who knows exactly which photo they want to send may still need help finding it in WhatsApp. A family member on the phone might say, "Tap the paperclip," then spend the next few minutes trying to work out which screen is open.

Sahaj is a multilingual voice assistant being designed for older adults and people with limited digital literacy. It helps people ask in their own words, hear one step at a time and see which control an instruction refers to. Planned Form Assist would explain browser forms. Optional Document Assist would answer questions about a PDF the user chooses. The user stays in control.

**Project status** — The Python backend and Flutter Android foundations are in place. The debug Settings probe and USB Saaras push-to-talk were tested on a Pixel 8 Pro. The Sarvam 105B smoke test succeeded separately. Product workflows remain planned.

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

The intended domains are WhatsApp and communication, Android settings, Maps, shopping and a restricted, read-only synthetic payment demonstration. These workflows are planned, not implemented.

- **Form Assist** is planned after the first working Android Settings voice workflow. It would explain visible fields, errors and upload requirements in Google Forms event registration and two fictional examples, a scholarship application and a residence certificate application. Sahaj would pause on unverified pages and in file pickers, requiring explicit resume. Users review, choose files, upload and submit.
- **Document Assist** is a stretch goal. Users would select a non-sensitive PDF and separately consent to remote processing before asking for a summary, checklist, eligibility criteria or deadlines with page or section references where available. Answers would use extracted evidence, flag gaps and leave personal eligibility undecided. Viewing a PDF in another app would give Sahaj no access.

## Planned system design

```mermaid
flowchart TD
    U[User] --> F[Flutter Android interface]
    F <-->|Platform channels| K[Kotlin Android runtime]
    A[Active AccessibilityService events] --> K
    K <-->|Filtered context and session audio| B[Async FastAPI backend]
    K --> O[Local controls and visual cues]
    K --> L[Bundled offline guidance]
    B --> S[Saaras v4 Realtime - planned]
    B --> R[Sarvam 105B - smoke-tested]
    B --> T[Bulbul - planned]
    B -.->|Optional| P[Sarvam Prism - planned]
    K -.->|Selected PDF with consent| B
    B -.->|Planned PDF parsing| D[Sarvam Document AI]
```

Flutter presents the app. Kotlin owns activation, screen eligibility and local audio capture in the Settings probe. The debug voice test relays held microphone input to Saaras via a USB loopback gateway. FastAPI session coordination, Bulbul, production screen observation and task orchestration remain planned. Form Assist would reuse Saaras for speech recognition, Sarvam 105B for guidance and Bulbul for speech. Document Assist would add Sarvam Document AI for parsing and use 105B for answers grounded in the selected PDF.

## Privacy and storage direction

The MVP would require no login or registration. Microphone capture and semantic screen observation would run only during a visibly active session. No screenshots or screen recording. Local safety checks would pause assistance on lock, permission loss or sensitive or unsupported screens, immediately cancelling obsolete guidance and audio.

The only planned device write is optional confirmed dictation. Users start it in a selected, editable, non-sensitive field and confirm the exact text and field label. Kotlin would recheck the unchanged target, insert once and verify locally. Any uncertainty means manual entry. No automatic taps, declarations, uploads or submissions.

Android DataStore would hold optional display name, language, speech speed, guidance, onboarding, consent and personalization preferences. Android permissions would be checked separately. Users could opt out and delete personalization. Optional Room/SQLite storage would hold workflow counts for Learn & Fade and user-configured trusted contacts. Offline troubleshooting would use bundled JSON.

The backend would use short-lived demo tokens, rate limits, bounded sessions and temporary RAM only. No cloud database, embedded secrets, raw personal logs or persistent audio, transcripts or PDF content. Document Assist depends on verifying provider processing and retention limits first.

## Technology

- Flutter 3.35.3 and Dart 3.9.2 for the Android interface, with Kotlin runtime integration planned.
- Python 3.11 backend foundation with Ruff, pytest and a pinned requirements lock file.
- Saaras v4 Realtime runs in the debug USB test. Sarvam 105B has a separate local smoke test. Bulbul is planned.
- GitHub Actions workflows exist for backend and mobile checks. Their hosted CI results have not been verified here.

## Repository structure

```text
sahaj/
|-- .github/
|   `-- workflows/
|       |-- backend-ci.yml
|       `-- mobile-ci.yml
|-- backend/
|   |-- scripts/sarvam_smoke_test.py
|   |-- tests/test_smoke_script.py
|   |-- pyproject.toml
|   `-- requirements-lock.txt
|-- contracts/README.md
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

The optional live Sarvam smoke test and USB Saaras gateway need a key. From `backend/`, create `.env` if missing, then set `SARVAM_API_KEY` there.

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

See the [debug Settings test instructions](mobile/README.md) for APK build steps and physical-device checks.

## Development status and limitations

| Present in the repository | Planned or not implemented |
| --- | --- |
| Flutter Android shell and widget tests, debug Settings probe and USB Saaras push-to-talk, backend tooling and credential-free tests, and the local Sarvam 105B smoke test. | Form Assist, confirmed dictation, Document Assist, Bulbul, production screen awareness and guidance, DataStore preferences, Room/SQLite, bundled offline guides and session orchestration. |

Device evidence covers one Pixel 8 Pro. Broader Android compatibility, hosted CI results, provider latency and product workflow reliability remain unverified. See the [physical verification results](mobile/README.md#day-2-pixel-results).

## Acknowledgements

Sahaj is being developed for the Sarvam Year-End AI Hackathon, using Sarvam AI services.
