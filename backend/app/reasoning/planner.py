"""Rule-first patches bound to the current task and screen."""

from dataclasses import replace

from app.reasoning.capabilities import SETTINGS_CONTEXTS, settings_step
from app.reasoning.conversation import Act, Task, classify
from app.schemas.assistance import Screen


def plan(task: Task, screen: Screen, text: str | None) -> tuple[Task, str]:
    if screen.context not in SETTINGS_CONTEXTS or screen.fact == "unavailable":
        return task, "wait"
    if text is None:
        return task, settings_step(task.goal, screen) if task.goal == "font" else "wait"
    turn = classify(text, task)
    if turn.act == Act.CANCEL:
        return Task(language=task.language), "cancel"
    if turn.act == Act.DISPLAY:
        return Task(language=task.language), "unsupported"
    if turn.act == Act.FONT or (turn.act == Act.YES and task.question == "ask_direction"):
        return replace(task, goal="font", question=None), settings_step("font", screen)
    if turn.act in {Act.SIZE, Act.DIRECTION}:
        question = "ask_size" if turn.act == Act.SIZE else "ask_direction"
        return replace(task, goal="size", question=question), question
    if turn.act == Act.WHY:
        if task.goal == "font":
            return task, "why_font"
        return task, task.question or "unsupported"
    if turn.act == Act.REPORTED:
        return task, "reported"
    if turn.act == Act.PREFERENCE:
        task = replace(task, language=turn.language or task.language)
    if turn.act in {Act.PREFERENCE, Act.REPEAT}:
        return task, task.question or settings_step(task.goal, screen)
    return task, task.question or "unsupported"
