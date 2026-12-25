# Sahaj

Someone who knows exactly which photo they want to send may still need help finding it in WhatsApp. A family member on the phone might say, "Tap the paperclip," then spend the next few minutes trying to work out which screen is open.

Sahaj is a multilingual voice assistant being designed for older adults and people with limited digital literacy. It helps people ask in their own words, hear one step at a time and see which control an instruction refers to. The person holding the phone makes every choice and performs every action.

**Project status** ? The Python backend foundation and Flutter Android foundation are in place. The Sarvam 105B smoke test has succeeded locally. Product workflows and screen-aware assistance are not implemented yet.

## Why screen context matters

A set of instructions can become confusing after a single unexpected tap. A menu opens in a different place, two contacts have the same name, or a shopping app shows several nearly identical packs. Following a written guide now requires figuring out where the instructions and the screen diverged.

Sahaj's goal is to help people recognize what happened, recover and gradually feel comfortable doing the task on their own.

## How a session could work

Imagine shopping for flour. You tap Help and speak in Hinglish.

> **You** ? "Mujhe 5 kilo atta chahiye, 350 rupaye tak."
>
> **Sahaj** ? "Look for the 5 kg pack. I've highlighted it."

You open the similar-looking 10 kg pack. Once the product page shows the selected weight, Sahaj could compare it with your request without waiting for you to ask again.

> **Sahaj** ? "This pack is 10 kg. Tap the size selector to look for 5 kg."
>
> **You** ? "Actually, make it 2 kg."
>
> **Sahaj** ? "Okay, 2 kg. Your limit is still Rs 350."

If the selected pack and price are visible, the next step can refer to that item. If the price is unclear, Sahaj should say so. You decide whether to add the item to the cart. Guidance ends before checkout.

## Planned capabilities

Intent Guard would compare visible selections with the current goal. Explain Why would add context when requested or when a choice needs it. Adaptive guidance would offer a hint, highlight or another route. Learn & Fade is a later, voluntary option for reducing routine prompts.

The intended domains are WhatsApp and communication, Android settings, Maps, shopping and restricted read-only payment assistance. These workflows are planned, not implemented.

## System design

```mermaid
flowchart TD
    U[User] --> F[Flutter Android interface]
    F <-->|Platform channels| K[Kotlin Android runtime]
    A[Android accessibility events] --> K
    K -->|Filtered context and active-session audio| B[Async FastAPI backend]
    K --> O[Local controls and visual cues]
    K --> L[Bundled offline guidance]
    B --> S[Saaras v4 Realtime - planned]
    B --> R[Sarvam 105B - smoke-tested]
    B --> T[Bulbul - planned]
    B -. optional .-> P[Sarvam Prism - planned]
```

Flutter presents the app. Kotlin is intended to own activation, screen eligibility and interruptible audio. FastAPI will coordinate temporary session state. The current Flutter screen and backend smoke test are foundations only. Saaras, Bulbul, screen observation and task orchestration remain planned.

## Privacy and storage direction

No login or registration is planned for the MVP. No observation or recording outside an explicitly active session. Raw audio, screenshots and conversation transcripts are not intended for persistent storage. P0 preferences are planned for Android DataStore, with Room/SQLite for selected P1 local data after core stability. Offline troubleshooting guides are planned as bundled JSON. Backend session context is temporary RAM state. No cloud database or authentication is planned for the MVP.

## Technology

- Flutter 3.35.3 and Dart 3.9.2 for the Android interface, with Kotlin runtime integration planned.
- Python 3.11 backend foundation with Ruff, pytest and a pinned requirements lock file.
- Sarvam 105B conversations model has a locally verified smoke test. Saaras and Bulbul integration is planned.
- GitHub Actions workflows exist for backend and mobile checks. Their hosted CI results have not been verified here.

## Repository structure

```text
sahaj/
|-- .github/
|   `-- workflows/
|       |-- backend-ci.yml
|       `-- mobile-ci.yml
|-- backend/
|   |-- app/ (package areas, currently empty)
|   |-- scripts/sarvam_smoke_test.py
|   |-- tests/test_smoke_script.py
|   |-- pyproject.toml
|   `-- requirements-lock.txt
|-- contracts/README.md
|-- docs/README.md
|-- evaluations/README.md
|-- mobile/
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
Copy-Item ..\.env.example .env
```

Set `SARVAM_API_KEY` in `backend/.env`. Run the smoke test only when you intend to make a live request:

```powershell
python scripts/sarvam_smoke_test.py
python -m ruff check .
python -m ruff format --check .
python -m pytest -q
```

### Flutter Android foundation

Use Flutter 3.35.3 and Dart 3.9.2. From the repository root:

```powershell
cd mobile
flutter pub get
flutter analyze
flutter test
```

## Development status and limitations

| Present in the repository | Planned or not implemented |
| --- | --- |
| Flutter Android shell and widget smoke test; backend tooling and credential-free test; local Sarvam 105B smoke test. | Voice capture, Saaras and Bulbul, screen awareness, guidance workflows, DataStore preferences, Room/SQLite, bundled offline guides and session orchestration. |

The mobile foundation is not yet a usable assistant. Device compatibility, hosted CI results, provider latency and workflow reliability have not been established.

## Acknowledgements

Sahaj is being developed for the Sarvam Year-End AI Hackathon, using Sarvam AI services.
