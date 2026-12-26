from __future__ import annotations

import asyncio
from collections.abc import Callable

from websockets.exceptions import ConnectionClosed

from app.providers.sarvam.chat import DEADLINE_SECONDS, ProviderError
from app.reasoning.settings_guidance import Complete, classify_intent, propose_guidance
from app.schemas.settings_guidance import Binding, Guidance, Intent, Request
from app.session_protocol import ProtocolError


async def run_guidance(client, complete: Complete, log: Callable[[str], None] = print) -> None:
    """One authenticated socket, one active request, no retained transcript."""
    job: asyncio.Task | None = None
    current: Binding | None = None
    supported_goal: tuple[int, int, int] | None = None
    acknowledgement: Binding | None = None

    async def cancel_work() -> None:
        nonlocal job
        if job is not None:
            if not job.done():
                log("105B inference cancelled")
                job.cancel()
            await asyncio.gather(job, return_exceptions=True)
            job = None

    async def infer(request: Request) -> None:
        nonlocal supported_goal, acknowledgement
        binding = request.binding
        log(f"105B inference started type={request.kind}")
        try:
            async with asyncio.timeout(DEADLINE_SECONDS):
                if request.kind == "intent.request":
                    decision = await classify_intent(complete, request.evidence.pop("text"))
                    if current != binding:
                        return
                    supported_goal = binding.goal if decision == Intent.INCREASE_FONT_SIZE else None
                    await client.send(binding.reply("intent.result", decision=decision))
                else:
                    result = await propose_guidance(complete, request.evidence)
                    if current != binding:
                        return
                    if result["decision"] == Guidance.INCREASE_ONE_STEP:
                        acknowledgement = binding
                    await client.send(binding.reply("guidance.result", **result))
        except (TimeoutError, ProtocolError, ProviderError):
            log("105B inference unavailable")
            if current == binding:
                await client.send(binding.reply("guidance.error"))
        except ConnectionClosed:
            return

    try:
        async for raw in client:
            request = Request.parse(raw)
            binding = request.binding
            if current is not None and binding.session_id != current.session_id:
                raise ProtocolError("wrong_guidance_session")
            if request.kind in ("guidance.accepted", "guidance.rejected"):
                if binding == acknowledgement == current:
                    acknowledgement = None
                    log(f"105B {request.kind}")
                continue
            if current is not None and (
                binding.generation <= current.generation
                or binding.screen_revision < current.screen_revision
                or any(new < old for new, old in zip(binding.goal, current.goal, strict=True))
            ):
                continue
            current = binding  # Retire results before attempting cancellation.
            acknowledgement = None
            if supported_goal != binding.goal or request.kind == "intent.request":
                supported_goal = None
            await cancel_work()
            if request.kind == "guidance.cancel":
                continue
            if request.kind == "guidance.request" and supported_goal != binding.goal:
                await client.send(binding.reply("guidance.error"))
                continue
            job = asyncio.create_task(infer(request))
    except ProtocolError:
        await client.close(1008, "invalid_guidance_message")
    except ConnectionClosed:
        pass
    finally:
        current = None
        await cancel_work()
        log("105B guidance connection closed")
