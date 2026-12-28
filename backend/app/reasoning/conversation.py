"""Bounded Settings dialogue. Only accepted structured state survives a turn."""

import unicodedata
from dataclasses import dataclass
from enum import StrEnum


class Act(StrEnum):
    FONT = "font"
    SIZE = "size"
    DIRECTION = "direction"
    YES = "yes"
    DISPLAY = "display"
    CANCEL = "cancel"
    WHY = "why"
    REPEAT = "repeat"
    REPORTED = "reported"
    PREFERENCE = "preference"
    UNKNOWN = "unknown"


@dataclass(frozen=True)
class Task:
    goal: str = "none"
    question: str | None = None
    language: str = "en"


@dataclass(frozen=True)
class Turn:
    act: Act
    language: str | None = None


TEXT = {"font", "fonts", "text", "letters", "akshar", "अक्षर", "फ़ॉन्ट", "फॉन्ट", "टेक्स्ट"}
GROW = {"increase", "larger", "bigger", "enlarge", "badhao", "bada", "बढ़ाओ", "बड़ा", "बड़े"}
SHRINK = {"smaller", "decrease", "reduce", "chhota", "छोटा", "घटाओ"}
DISPLAY = {"display", "screen", "स्क्रीन", "डिस्प्ले"}
NEGATIVE = {"not", "don't", "no", "nahi", "mat", "नहीं", "मत"}
PREFERENCES = {
    "in english": "en",
    "english please": "en",
    "in hindi": "hi",
    "hindi please": "hi",
    "हिंदी में": "hi",
    "in hinglish": "hinglish",
    "hinglish please": "hinglish",
}


def classify(text: str, task: Task) -> Turn:
    normalized = unicodedata.normalize("NFKC", text).casefold().replace("’", "'")
    words = "".join(
        char if char == "'" or unicodedata.category(char)[0] in "LMN" else " "
        for char in normalized
    ).split()
    phrase = " ".join(words)
    terms = set(words)
    if phrase in PREFERENCES:
        return Turn(Act.PREFERENCE, PREFERENCES[phrase])
    if phrase in {"why", "why font size", "why font size instead of display size", "kyun", "क्यों"}:
        return Turn(Act.WHY)
    if phrase in {"repeat", "say that again", "repeat that", "phir se", "फिर से", "दोबारा"}:
        return Turn(Act.REPEAT)
    if phrase in {"done", "i did it", "ho gaya", "हो गया"}:
        return Turn(Act.REPORTED)
    if phrase in {"cancel", "stop this task", "रद्द करो"}:
        return Turn(Act.CANCEL)
    if len(words) > 24 or not words:
        return Turn(Act.UNKNOWN)

    # A negation can cancel or correct. Only the explicitly positive suffix can
    # authorize a replacement, and never a display or decrease instruction.
    if terms & NEGATIVE:
        for index in range(len(words) - 1, -1, -1):
            if words[index] in {"but", "instead", "बल्कि"}:
                terms = set(words[index + 1 :])
                break
        else:
            # Handle a leading correction such as "no, bigger letters".
            correction = set(words[1:])
            explicit_font = correction & TEXT and correction & GROW
            if words[0] == "no" and (explicit_font or correction & DISPLAY):
                terms = correction
            else:
                return Turn(Act.CANCEL)
        if terms & NEGATIVE:
            return Turn(Act.CANCEL)
    if terms & SHRINK or terms & DISPLAY:
        return Turn(Act.DISPLAY)
    if terms & TEXT:
        if terms & GROW or task.question == "ask_size":
            return Turn(Act.FONT)
        return Turn(Act.DIRECTION)
    if phrase in {"yes", "haan", "हाँ", "हां"}:
        return Turn(Act.YES)
    if terms & GROW:
        return Turn(Act.FONT if task.question == "ask_direction" else Act.SIZE)
    if terms & {"size", "आकार"}:
        return Turn(Act.SIZE)
    return Turn(Act.UNKNOWN)
