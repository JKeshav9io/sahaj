"""Make a single authenticated Sarvam chat-completion smoke test."""

from __future__ import annotations

import os
import sys
from pathlib import Path

from dotenv import load_dotenv
from sarvamai import SarvamAI


def main() -> int:
    """Run one chat request and print its reply without exposing credentials."""
    load_dotenv(Path(__file__).resolve().parents[1] / ".env")
    api_key = os.environ.get("SARVAM_API_KEY", "").strip()
    if not api_key:
        print("FAIL: SARVAM_API_KEY is missing from backend/.env.", file=sys.stderr)
        return 1

    try:
        client = SarvamAI(api_subscription_key=api_key)
        response = client.chat.completions_v2(
            model="sarvam-105b-conversations",
            messages=[
                {
                    "role": "user",
                    "content": "Reply with exactly: Sarvam connection successful.",
                }
            ],
        )
        reply = response.choices[0].message.content
        if not isinstance(reply, str) or not reply.strip():
            print("FAIL: Sarvam returned an empty reply.", file=sys.stderr)
            return 1
    except Exception as exc:  # SDK/provider errors may vary by release.
        print(f"FAIL: Sarvam request failed ({type(exc).__name__}).", file=sys.stderr)
        return 1

    print(reply.strip())
    print("SUCCESS: Sarvam chat completion received.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
