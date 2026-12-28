"""Strict, value-free v2 screen and decision vocabulary shared with Android."""

from __future__ import annotations

from dataclasses import dataclass

from app.schemas.settings_guidance import Binding, Request
from app.session_protocol import ProtocolError

PROJECTION = {"context", "candidates", "fact"}
FIELDS = {
    "conversation.turn": {"text", *PROJECTION},
    "screen.updated": PROJECTION,
    "guidance.accepted": {"speak"},
    "guidance.rejected": set(),
    "guidance.cancel": set(),
    "session.pause": set(),
    "session.resume": set(),
    "session.stop": set(),
}
CHAT_FACTS = {"wrong_chat", "ambiguous", "verified_chat", "gallery"}
SURFACES: dict[str, tuple[set[str], set[str]]] = {
    "home": (set(), set()),
    "display": (set(), set()),
    "settings": ({"font_size"}, {"decreased", "display_changed", "increased"}),
    "generic": ({"digit", "add", "equals"}, {"preview", "final"}),
    "chat": ({"attach"}, CHAT_FACTS),
    "menu": ({"document"}, CHAT_FACTS),
}
GENERIC_GOALS = {"digit", "add", "equals", "calculate"}
GOALS = {"none", "size", "font", "attachment", "document", *GENERIC_GOALS}
LANGUAGES = {"en", "hi", "hinglish"}
TARGETS = {
    "font": ("font_size", "font_increase"),
    "decreased": ("font_size", "font_increase"),
    "display_changed": ("font_size", "font_increase"),
    "start_sum": ("digit", "screen_change"),
    "digit": ("digit", "screen_change"),
    "add": ("add", "screen_change"),
    "equals": ("equals", "final"),
    "attach": ("attach", "menu"),
    "document": ("document", "private_picker"),
}


@dataclass(frozen=True)
class Screen:
    context: str
    candidates: frozenset[str]
    fact: str

    @classmethod
    def read(cls, request: Request) -> Screen:
        data = request.evidence
        context, candidates, fact = data["context"], data["candidates"], data["fact"]
        if not isinstance(context, str) or context not in SURFACES:
            raise ProtocolError("unknown_screen")
        allowed, facts = SURFACES[context]
        if (
            (context != "home" and not request.binding.screen_revision)
            or not isinstance(fact, str)
            or fact not in {"none", "unavailable", *facts}
            or not isinstance(candidates, list)
            or len(candidates) > len(allowed)
            or any(not isinstance(c, str) or c not in allowed for c in candidates)
            or len(set(candidates)) != len(candidates)
            or (fact == "unavailable" and candidates)
        ):
            raise ProtocolError("invalid_projection")
        return cls(context, frozenset(candidates), fact)


def parse(raw: str | bytes) -> Request:
    request = Request.envelope(raw, 2, FIELDS)
    if request.kind == "guidance.accepted" and type(request.evidence["speak"]) is not bool:
        raise ProtocolError("invalid_acceptance")
    if request.kind == "conversation.turn":
        text = request.evidence["text"]
        if (
            not request.binding.turn_id
            or not isinstance(text, str)
            or not 1 <= len(text) <= 1024
            or not text.strip()
            or any(ord(c) < 32 or ord(c) == 127 or 0xD800 <= ord(c) <= 0xDFFF for c in text)
        ):
            raise ProtocolError("invalid_turn")
    if request.kind in ("conversation.turn", "screen.updated"):
        request.evidence["screen"] = Screen.read(request)
    return request


@dataclass(frozen=True)
class Proposal:
    goal: str
    next_goal_revision: int
    template: str
    language: str
    target_id: str | None
    expected_outcome: str | None

    def check(self, binding: Binding, templates: dict) -> None:
        if (
            not isinstance(self.goal, str)
            or self.goal not in GOALS
            or type(self.next_goal_revision) is not int
            or self.next_goal_revision >= 2**63
            or self.next_goal_revision - binding.goal_revision not in (0, 1)
            or not isinstance(self.template, str)
            or self.template not in templates
            or not isinstance(self.language, str)
            or self.language not in LANGUAGES
            or (self.target_id, self.expected_outcome) != TARGETS.get(self.template, (None, None))
        ):
            raise ProtocolError("invalid_proposal")
