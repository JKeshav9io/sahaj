"""Accepted state for a single v2 Settings session."""

import json
from dataclasses import replace
from pathlib import Path

from app.reasoning.conversation import Task
from app.reasoning.planner import plan
from app.schemas.assistance import TARGETS, Proposal, Screen
from app.schemas.settings_guidance import Binding, Request

PHRASES = json.loads(
    (Path(__file__).parents[1] / "reasoning" / "phrases" / "assistance.json").read_text(
        encoding="utf-8"
    )
)


class AssistanceSession:
    def __init__(self):
        self.task = Task()
        self.pending_task: Task | None = None
        self.revision = 0
        self.paused = False
        self.last_turn = 0
        self.font_verified = False

    def admits(self, request: Request) -> bool:
        binding = request.binding
        if binding.goal_revision != self.revision:
            return False
        if request.kind == "conversation.turn":
            return not self.paused and binding.turn_id > self.last_turn
        return binding.turn_id == self.last_turn

    def commit(self, decision: Proposal) -> None:
        assert self.pending_task is not None
        self.task, self.pending_task = self.pending_task, None
        self.revision = decision.next_goal_revision
        self.font_verified = False

    def propose(self, request: Request) -> Proposal | None:
        self.pending_task = None
        if request.kind == "session.pause":
            self.paused = True
        elif request.kind == "session.resume":
            self.paused = False
        if self.paused or request.kind not in {"conversation.turn", "screen.updated"}:
            return None
        screen: Screen = request.evidence["screen"]
        text = None
        if request.kind == "conversation.turn":
            self.last_turn = request.binding.turn_id
            text = request.evidence.pop("text")
        if (
            request.kind == "screen.updated"
            and screen.context == "settings"
            and (screen.fact == "increased" and self.task.goal == "font" and not self.font_verified)
        ):
            # The client has already retired this goal from local font-scale evidence.
            # Keep the wire revision until a proposal is accepted.
            self.font_verified = True
            self.pending_task = replace(self.task, goal="none", question=None)
            template = "increased"
        else:
            task = (
                replace(self.task, goal="none", question=None) if self.font_verified else self.task
            )
            self.pending_task, template = plan(task, screen, text)
        return self.decision(
            request.binding, self.pending_task.goal, template, self.pending_task.language
        )

    def decision(self, binding: Binding, goal: str, template: str, language="en") -> Proposal:
        target, outcome = TARGETS.get(template, (None, None))
        result = Proposal(
            goal, self.revision + (goal != self.task.goal), template, language, target, outcome
        )
        result.check(binding, PHRASES)
        return result
