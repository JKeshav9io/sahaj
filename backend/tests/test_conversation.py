import json

import pytest

from app.orchestration.assistance_session import AssistanceSession
from app.reasoning.conversation import Task
from app.reasoning.planner import plan
from app.schemas.assistance import Screen, parse

HOME = Screen("home", frozenset(), "none")
FONT = Task("font")


@pytest.mark.parametrize(
    ("initial", "text", "goal", "template"),
    [
        (Task(), "make it bigger", "size", "ask_size"),
        (Task("size", "ask_size"), "just the letters", "font", "open_settings"),
        (Task(), "font size", "size", "ask_direction"),
        (Task("size", "ask_direction"), "yes", "font", "open_settings"),
        (Task("size", "ask_size"), "what?", "size", "ask_size"),
        (Task("size", "ask_size"), "repeat", "size", "ask_size"),
        (Task(), "अक्षर बड़े करो", "font", "open_settings"),
        (Task(), "text bada karo", "font", "open_settings"),
        (Task(), "फ़ॉन्ट size बढ़ाओ", "font", "open_settings"),
        (FONT, "don't increase the text", "none", "cancel"),
        (FONT, "no, display size", "none", "unsupported"),
        (FONT, "decrease text size", "none", "unsupported"),
        (Task(), "not the display but increase font size", "font", "open_settings"),
        (FONT, "why", "font", "why_font"),
        (FONT, "repeat", "font", "open_settings"),
        (FONT, "done", "font", "reported"),
    ],
)
def test_settings_dialogue(initial, text, goal, template):
    task, step = plan(initial, HOME, text)
    assert (task.goal, step) == (goal, template)


@pytest.mark.parametrize(
    "screen",
    [
        Screen("chat", frozenset({"attach"}), "verified_chat"),
        Screen("menu", frozenset({"document"}), "verified_chat"),
    ],
)
def test_unadmitted_whatsapp_facts_cannot_enable_settings_planner(screen):
    assert plan(FONT, screen, None) == (FONT, "wait")
    assert plan(FONT, screen, "increase font size") == (FONT, "wait")


def test_repeat_rechecks_projection_and_language_preference_is_sticky():
    task, _ = plan(FONT, HOME, "in Hindi")
    assert task.language == "hi"
    assert plan(task, Screen("settings", frozenset(), "unavailable"), "repeat") == (task, "wait")
    settings = Screen("settings", frozenset({"font_size"}), "none")
    assert plan(task, settings, "repeat") == (task, "font")
    assert plan(task, settings, "done") == (task, "reported")


def turn_wire(text, number, revision=0):
    return json.dumps(
        {
            "v": 2,
            "type": "conversation.turn",
            "session_id": "17",
            "epoch": 1,
            "turn_id": number,
            "goal_revision": revision,
            "screen_revision": 0,
            "generation": number,
            "text": text,
            "context": "home",
            "candidates": [],
            "fact": "none",
        }
    )


def turn(text, number, revision=0):
    return parse(turn_wire(text, number, revision))


def test_only_accepted_questions_and_preferences_affect_follow_up():
    session = AssistanceSession()
    proposal = session.propose(turn("make it bigger", 1))
    assert proposal.template == "ask_size"
    assert session.task == Task()
    session.commit(proposal)
    assert session.task.question == "ask_size"
    assert not session.admits(turn("letters", 1, 1))
    assert session.admits(turn("letters", 2, 1))
    proposal = session.propose(turn("letters", 2, 1))
    assert proposal.next_goal_revision == 2
    session.commit(proposal)
    preference = session.propose(turn("Hindi please", 3, 2))
    assert preference.language == "hi"
    assert preference.next_goal_revision == 2
    assert session.task.language == "en"
    session.commit(preference)
    why = session.propose(turn("why", 4, 2))
    assert (why.language, why.template, why.next_goal_revision) == ("hi", "why_font", 2)


@pytest.mark.parametrize("accept_completion", [False, True])
def test_verified_font_goal_retires_with_language_even_if_confirmation_is_interrupted(
    accept_completion,
):
    session = AssistanceSession()
    session.commit(session.propose(turn("increase font size", 1)))
    session.commit(session.propose(turn("Hindi please", 2, 1)))
    update = json.loads(turn_wire("done", 3, 1))
    update.pop("text")
    update.update(
        type="screen.updated",
        context="settings",
        screen_revision=1,
        turn_id=2,
        fact="increased",
    )
    completion = session.propose(parse(json.dumps(update)))
    assert (completion.goal, completion.template, completion.language) == (
        "none",
        "increased",
        "hi",
    )
    if accept_completion:
        session.commit(completion)
    repeat = session.propose(turn("repeat", 3, session.revision))
    assert (repeat.goal, repeat.template, repeat.language) == ("none", "unsupported", "hi")
    session.commit(repeat)
    fresh = session.propose(turn("increase font size", 4, session.revision))
    assert (fresh.goal, fresh.template, fresh.language) == ("font", "open_settings", "hi")
