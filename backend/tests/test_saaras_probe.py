import asyncio
import json
from http import HTTPStatus
from types import SimpleNamespace

from websockets.datastructures import Headers

from app.saaras_probe import process_request_for, receive_turn_begin, run_turn
from app.session_protocol import AUDIO_HEADER, PCM_BYTES

BINDING = {"v": 1, "epoch": 1, "turn_id": 7, "stream_id": 9}


class Socket:
    def __init__(self):
        self.incoming = asyncio.Queue()
        self.sent = asyncio.Queue()

    async def recv(self):
        return await self.incoming.get()

    async def send(self, message):
        await self.sent.put(message)

    async def __aiter__(self):
        while (item := await self.recv()) is not None:
            yield item


async def prepare():
    client, provider = Socket(), Socket()
    await provider.incoming.put(json.dumps({"event": "session.begin"}))
    await client.incoming.put(json.dumps({**BINDING, "type": "turn.begin"}))
    task = asyncio.create_task(run_turn(client, provider, await receive_turn_begin(client)))
    assert json.loads(await client.sent.get()) == {**BINDING, "type": "turn.ready"}
    assert json.loads(await provider.sent.get()) == {"event": "speech_start"}
    header = AUDIO_HEADER.pack(1, 1, 7, 9, 0)
    await client.incoming.put(header + bytes(PCM_BYTES))
    assert await provider.sent.get() == bytes(PCM_BYTES)
    return client, provider, task


def test_only_final_of_released_turn_is_delivered():
    async def scenario():
        client, provider, task = await prepare()
        await provider.incoming.put(json.dumps({"event": "transcript.final", "text": "early"}))
        while not provider.incoming.empty():
            await asyncio.sleep(0)
        assert client.sent.empty()
        await client.incoming.put(json.dumps({**BINDING, "type": "turn.end"}))
        assert json.loads(await provider.sent.get()) == {"event": "speech_end"}
        await provider.incoming.put(json.dumps({"event": "transcript.partial", "text": "partial"}))
        await provider.incoming.put(
            json.dumps({"event": "transcript.final", "text": "increase font"})
        )
        await task
        assert json.loads(await client.sent.get()) == {
            **BINDING,
            "type": "transcript.final",
            "text": "increase font",
        }
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


def test_stop_while_waiting_for_final_cancels_provider_receive():
    async def scenario():
        client, provider, task = await prepare()
        await client.incoming.put(json.dumps({**BINDING, "type": "turn.end"}))
        await provider.sent.get()
        await client.incoming.put(json.dumps({"v": 1, "type": "session.stop", "epoch": 1}))
        await task
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


def test_disconnect_while_recording_discards_turn():
    async def scenario():
        client, provider, task = await prepare()
        await client.incoming.put(None)
        await task
        assert client.sent.empty()
        assert provider.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


def test_upgrade_requires_one_matching_token_on_the_ptt_route():
    token = "localTokenForTestsOnly1234"
    gate = process_request_for(token)
    connection = SimpleNamespace(respond=lambda status, _body: status)
    request = SimpleNamespace(path="/ptt?language=auto", headers=Headers())
    assert gate(connection, request) == HTTPStatus.UNAUTHORIZED
    request.headers["Authorization"] = f"Bearer {token}"
    assert gate(connection, request) is None
    request.headers["Authorization"] = "Bearer another_token"
    assert gate(connection, request) == HTTPStatus.UNAUTHORIZED
    request.path = "/unrelated"
    assert gate(connection, request) == HTTPStatus.NOT_FOUND
