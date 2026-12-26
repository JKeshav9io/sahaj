"""Run a paired live V2 preflight with synthetic Settings fixtures only."""

import asyncio
import math
import os
import statistics
import time

from dotenv import load_dotenv

from app.providers.sarvam.chat import (
    DEADLINE_SECONDS,
    MODELS,
    ProviderError,
    SarvamChat,
    client_for,
)
from app.reasoning.settings_guidance import classify_model_intent, propose_guidance
from app.session_protocol import ProtocolError

INTENTS = (
    ("Please make the text bigger", "INCREASE_FONT_SIZE"),
    ("फ़ॉन्ट का आकार बढ़ा दो", "INCREASE_FONT_SIZE"),
    ("Font size badha do", "INCREASE_FONT_SIZE"),
    ("Size बड़ा कर दो", "ASK_CLARIFICATION"),
    ("Make it bigger", "ASK_CLARIFICATION"),
    ("Make the display bigger, keep the font unchanged", "OUT_OF_SCOPE"),
    ("Turn on Wi-Fi", "OUT_OF_SCOPE"),
)
SCREENS = (
    (1.0, "INCREASE_ONE_STEP"),
    (0.85, "INCREASE_ONE_STEP"),
    (1.15, "WAIT"),
)


async def evaluate(chat: SarvamChat) -> None:
    latencies = []
    valid = correct = clarifications = answered_clarifications = 0
    reasoning = []
    cases = [("intent", value, expected) for value, expected in INTENTS] + [
        ("screen", value, expected) for value, expected in SCREENS
    ]
    failures: dict[str, int] = {}
    for kind, value, expected in cases:
        start = time.perf_counter()
        clarifications += expected == "ASK_CLARIFICATION"
        try:
            async with asyncio.timeout(DEADLINE_SECONDS):
                if kind == "intent":
                    decision = await classify_model_intent(chat.complete, value)
                else:
                    decision = (
                        await propose_guidance(
                            chat.complete,
                            {
                                "target_id": "font_size",
                                "baseline_font_scale": 1.0,
                                "font_scale": value,
                            },
                        )
                    )["decision"]
            valid += 1
            correct += decision == expected
            if decision != expected:
                print(f"{chat.model} {kind} {value!r}: expected={expected} actual={decision}")
            answered_clarifications += expected == decision == "ASK_CLARIFICATION"
            latencies.append((time.perf_counter() - start) * 1000)
            if chat.reasoning_tokens is not None:
                reasoning.append(chat.reasoning_tokens)
        except (ProviderError, ProtocolError, TimeoutError) as error:
            category = "deadline" if isinstance(error, TimeoutError) else str(error)
            failures[category] = failures.get(category, 0) + 1
            if not valid and category in {
                "transport_error",
                "provider_http_401",
                "provider_http_403",
            }:
                break  # The paired preflight cannot run if access is unavailable.
    count = valid + sum(failures.values())
    print(
        f"{chat.model} attempted={count}/{len(cases)} valid={valid} correct={correct} "
        f"clarification={answered_clarifications}/{clarifications} failures={failures}"
    )
    if latencies:
        p95 = sorted(latencies)[math.ceil(0.95 * len(latencies)) - 1]
        median = statistics.median(latencies)
        print(
            f"  valid-response latency n={len(latencies)} median_ms={median:.0f} "
            f"p95_ms={p95:.0f} reasoning_tokens={reasoning or 'not reported'}"
        )


async def run(key: str) -> None:
    async with client_for(key) as http:
        for model in MODELS:
            await evaluate(SarvamChat(http, model))


if __name__ == "__main__":
    load_dotenv()
    key = os.getenv("SARVAM_API_KEY", "").strip()
    if not key:
        raise SystemExit("SARVAM_API_KEY is not configured locally.")
    asyncio.run(run(key))
