"""Process-local admission and ownership for one hosted demo at a time."""

from __future__ import annotations

import asyncio
import hashlib
import secrets
import time
from collections import deque
from dataclasses import dataclass

import jwt

AUDIENCE = "sahaj-settings-demo"


@dataclass
class DemoSession:
    deadline: float
    presses: int = 0
    decisions: int = 0
    press: asyncio.Task | None = None


class DemoSessions:
    def __init__(self, invite_digest: str, signing_key: str) -> None:
        self.invite_digest = invite_digest
        self.signing_key = signing_key
        self.issued: dict[str, DemoSession] = {}
        self.owner: DemoSession | None = None
        self.exchanges: deque[float] = deque()
        self.work_starts: deque[float] = deque()

    @staticmethod
    def _reserve(events: deque[float], limit: int, now: float) -> bool:
        while events and now - events[0] >= 60:
            events.popleft()
        if len(events) >= limit:
            return False
        events.append(now)
        return True

    def exchange(self, invite: str) -> tuple[int, str | None]:
        now = time.monotonic()
        # One global attempt budget avoids trusting client-controlled proxy headers.
        if not self._reserve(self.exchanges, 20, now):
            return 429, None
        digest = hashlib.sha256(invite.encode("ascii")).hexdigest()
        if not secrets.compare_digest(digest, self.invite_digest):
            return 401, None
        self.issued = {
            key: item
            for key, item in self.issued.items()
            if item is self.owner or item.deadline > now
        }
        if len(self.issued) >= 8:
            return 429, None
        identity = secrets.token_hex(16)
        self.issued[identity] = DemoSession(now + 600)
        return 200, jwt.encode(
            {"aud": AUDIENCE, "exp": int(time.time()) + 600, "jti": identity},
            self.signing_key,
            algorithm="HS256",
        )

    def lookup(self, token: str) -> DemoSession | None:
        try:
            data = jwt.decode(
                token,
                self.signing_key,
                algorithms=["HS256"],
                audience=AUDIENCE,
                options={"require": ["exp", "aud", "jti"]},
            )
        except jwt.InvalidTokenError:
            return None
        item = self.issued.get(data["jti"])
        return item if item and item.deadline > time.monotonic() else None

    def claim(self, item: DemoSession) -> bool:
        if self.owner is not None:
            return False
        item.deadline = min(item.deadline, time.monotonic() + 120)
        self.owner = item
        return True

    def reserve_work(self) -> bool:
        return self._reserve(self.work_starts, 30, time.monotonic())

    def revoke(self, item: DemoSession) -> None:
        self.issued = {key: value for key, value in self.issued.items() if value is not item}
        if item.press is not None:
            item.press.cancel()

    async def retire(self, item: DemoSession) -> None:
        # Hold the slot until provider cleanup is complete.
        try:
            if item.press is not None:
                await asyncio.gather(item.press, return_exceptions=True)
        finally:
            if self.owner is item:
                self.owner = None
