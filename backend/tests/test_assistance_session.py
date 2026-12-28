import asyncio
import json
from pathlib import Path

import pytest
from test_settings_guidance import GuidanceSocket

from app.orchestration.assistance_session import AssistanceSession
from app.orchestration.guidance_session import run_guidance
from app.schemas.assistance import parse
from app.session_protocol import ProtocolError

FIXTURES = dict(
    line.split("=", 1)
    for line in (Path(__file__).parents[2] / "contracts/assistance-v2.properties")
    .read_text(encoding="utf-8")
    .splitlines()
)


@pytest.mark.parametrize("name", ["bad_screen", "duplicate_turn"])
def test_invalid_client_fixtures(name):
    with pytest.raises(ProtocolError):
        parse(FIXTURES[name])


def test_acceptance_audio_and_retirement():
    async def scenario():
        client = GuidanceSocket()
        first_pcm = asyncio.Event()
        cancelled = asyncio.Event()

        async def complete(*args):
            pytest.fail("v2 Settings must use the rule planner")

        async def speak(text):
            assert text
            try:
                yield bytes(640)
                first_pcm.set()
                await asyncio.Future()
            finally:
                cancelled.set()

        async with asyncio.TaskGroup() as tasks:
            tasks.create_task(
                run_guidance(client, complete, synthesize=speak, assistance=AssistanceSession())
            )
            for name in ("turn", "proposal", "accept", "screen", "step", "play"):
                if name in {"proposal", "step"}:
                    assert await client.sent.get() == json.loads(FIXTURES[name])
                else:
                    await client.incoming.put(FIXTURES[name])
            await client.incoming.put(FIXTURES["play"])
            assert (await client.sent.get())["v"] == 2
            assert isinstance(await client.sent.get(), bytes)
            await first_pcm.wait()
            await client.incoming.put(FIXTURES["cancel"])
            await cancelled.wait()
            await client.incoming.put(FIXTURES["play"])
            await client.incoming.put(None)
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 3))
