# Sahaj

Someone who knows exactly which photo they want to send may still need help finding it in WhatsApp. A family member on the phone might say, “Tap the paperclip,” then spend the next few minutes trying to work out which screen is open.

Sahaj is a multilingual voice assistant being designed for older adults and people with limited digital literacy. The idea is to let someone ask for help in their own words, hear one step at a time and see which control the instruction refers to. The person holding the phone makes every choice and performs every action.

**Project status** — Sahaj is in the design stage. This repository currently contains only this README. The interactions and architecture below describe the intended Android experience.

## Why screen context matters

A set of instructions can become confusing after a single unexpected tap. A menu opens in a different place, two contacts have the same name, or a shopping app shows several nearly identical packs. Following a written guide now requires figuring out where the instructions and the screen diverged.

Sahaj’s goal is to help people recognize what happened, recover and gradually feel comfortable doing the task on their own.

## How a session would work

Imagine shopping for flour. You tap Help and speak in Hinglish.

> **You** — “Mujhe 5 kilo atta chahiye, 350 rupaye tak.”
>
> **Sahaj** — “Look for the 5 kg pack. I’ve highlighted it.”

You open the similar-looking 10 kg pack. Once the product page shows the selected weight, Sahaj can compare it with your request without waiting for you to ask again.

> **Sahaj** — “This pack is 10 kg. Tap the size selector to look for 5 kg.”
>
> **You** — “Actually, make it 2 kg.”
>
> **Sahaj** — “Okay, 2 kg. Your limit is still ₹350.”

If the selected pack and price are visible, the next step can refer to that specific item. If the price is unclear, Sahaj should say so. You decide whether to add the item to the cart. Guidance ends before checkout.

## Planned capabilities

- **Intent Guard** compares visible selections with the current goal. A wrong recipient calls for a correction. Two contacts with the same name call for a question.
- **Explain Why** keeps routine steps short and adds context on request or when a choice has consequences. For example, Sahaj could explain that microphone access lets it hear a spoken request, then leave the permission decision to you.
- **Adaptive guidance** starts with a hint, highlights a visible control when possible and offers another route if a step keeps failing. You can interrupt, repeat, pause, resume or stop.
- **Learn & Fade** is an optional later feature. After repeated verified successes, you could choose fewer prompts and switch back whenever you like. Only workflow counts and your assistance preference would be stored locally for this feature.

Initial language targets are Hindi, English and Hinglish. The intended scope is deliberately narrow.

| Area | Example and boundary |
| --- | --- |
| Communication | Choose a photo or document in WhatsApp and check the recipient. You send it. |
| Android settings | Adjust font size or troubleshoot Wi-Fi. Prewritten local steps could remain available during a connection loss. |
| Maps | Confirm a destination and preview directions before travelling. |
| Shopping | Check the variant, quantity and stated budget before adding an item to the cart. |
| Digital payments | Explain a visible status in a labelled test example. Read-only guidance excludes payment initiation and authentication. |

## System architecture

The proposed design keeps time-sensitive decisions on the phone. If you interrupt a sentence or leave a screen, the device needs to stop speaking or remove the highlight immediately, even on a slow connection.

```mermaid
flowchart TD
    subgraph Phone[Android phone]
        UI[Flutter interface] <-->|Commands and status| K[Kotlin session controller]
        A[Accessibility events] --> G[Local eligibility and privacy checks]
        G -->|Filtered screen context| K
        M[Microphone] -->|Active session only| K
        K --> O[Spoken guidance and highlights]
        K --> L[Local connectivity steps]
    end
    K <-->|Secure WebSocket| B[Async FastAPI backend]
    B <-->|Speech recognition| S[Saaras v4 Realtime]
    B <-->|Structured guidance| R[Sarvam 105B]
    B <-->|Speech synthesis| T[Bulbul]
    B -.->|Optional verification| P[Sarvam Prism]
```

**Flutter** presents language selection, permission explanations, a large Help button and session controls. It displays the session state supplied by Android.

**Kotlin** owns the active session, including the floating shortcut, microphone, playback, screen checks and visual cues. It can reject obsolete guidance before anything is spoken or highlighted.

**FastAPI** coordinates speech and reasoning asynchronously in one backend deployment. Each session keeps a bounded conversation and task state in memory. The initial design requires no application database.

### Sarvam AI integration

| Planned integration | Purpose |
| --- | --- |
| Saaras v4 Realtime | Stream multilingual speech recognition. Final utterances drive decisions so partial phrases do not trigger instructions. |
| Sarvam 105B | Interpret the request alongside recent dialogue and eligible screen context. Propose a structured next step and the expected outcome. |
| Bulbul | Stream natural spoken guidance once the device accepts the proposed instruction. |
| Sarvam Prism | Optionally check ambiguous decisions. Deterministic safety rules remain authoritative. |

### Engineering approach

The session responds to events such as a finished utterance, a changed screen or an interruption. Android accessibility events can expose labels, roles and selection states on supported screens. This lets the runtime look for a control by meaning without relying on fixed tap coordinates.

Each instruction belongs to a particular turn, goal and screen. A change invalidates outdated advice and queued audio. Before advancing, the assistant looks for the expected result or asks for confirmation. If the app exposes too little information, guidance should pause or ask for clarification.

## Privacy and user control

The following boundaries are part of the design and still require device testing.

- Start explicitly from Help or a floating shortcut, with the visible app as a fallback. Explain permissions and remote processing first. No microphone capture or screen observation while idle.
- Observe only eligible screens during an active session. Filter unrelated and sensitive content on the device. The initial design excludes screenshots and screen recording.
- Pause on sensitive or unsupported screens, device lock, permission loss or inactivity. Keep a manual stop control available.
- Cloud speech processing receives streamed audio. Pausing cannot recall audio already sent. Avoid retaining raw audio, private messages or screen content by default.
- Never automate taps, send messages, grant permissions, place orders or authorize payments. Never ask for a password, OTP or UPI PIN.

## Planned technology stack

| Layer | Technologies |
| --- | --- |
| Mobile interface | Flutter, Dart, Material 3, Riverpod |
| Android runtime | Kotlin, coroutines, AccessibilityService, AudioRecord, AudioTrack, DataStore |
| Communication | Flutter platform channels, OkHttp, secure WebSockets |
| Backend | Python 3.12, FastAPI, asyncio, Pydantic, Uvicorn |
| Packaging and tests | Docker, Flutter Test, JUnit, pytest |

## Repository structure

```text
sahaj/
└── README.md
```

## Getting started

Open this file on GitHub or in a Markdown viewer. GitHub can render the Mermaid diagram directly. Reading the design requires no SDK, configuration or API credentials.

There is no Android project, backend entry point, dependency manifest or installable build in this checkout. No build, run or test commands are available yet.

## Development status

| Stage | Scope |
| --- | --- |
| Available today | Public product overview and proposed system design. |
| In development | Design and specification work. No executable features are present in this repository. |
| Planned | Android activation, spoken guidance, screen verification, bounded workflows and connectivity recovery. |
| Optional later work | Learn & Fade, user-reviewed troubleshooting summaries for family members and Prism verification. |

Device compatibility, provider integrations, latency and task completion have yet to be verified.

## Acknowledgements

Sahaj is being designed for the Sarvam Year-End AI Hackathon. The proposed multilingual voice and reasoning pipeline uses Sarvam AI’s speech and language models.
