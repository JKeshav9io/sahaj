"""USB-only authenticated Saaras PTT gateway for the debug milestone."""

from __future__ import annotations

import asyncio
import json
import os
import secrets
from collections.abc import Callable
from dataclasses import replace
from http import HTTPStatus
from urllib.parse import urlencode

from dotenv import load_dotenv
from websockets.asyncio.client import connect
from websockets.asyncio.server import ServerConnection, serve
from websockets.exceptions import ConnectionClosed, InvalidStatus

from .orchestration.assistance_session import AssistanceSession
from .orchestration.guidance_session import run_guidance
from .providers.sarvam.bulbul import BulbulConfig, SarvamBulbul
from .providers.sarvam.chat import MODELS, ProviderError, SarvamChat, client_for
from .schemas.settings_guidance import MAX_MESSAGE_BYTES
from .session_protocol import ClientFrames, ProtocolError

LANGUAGES = frozenset({"auto", "hi-IN", "en-IN"})
PORT = 8765
FIRST_FRAME_SECONDS = 5
TURN_SECONDS = 25
FINAL_SECONDS = 6
MAX_AUDIO_FRAMES = 1000


async def receive_turn_begin(client) -> ClientFrames:
    frames = ClientFrames()
    first = await asyncio.wait_for(client.recv(), FIRST_FRAME_SECONDS)
    if not isinstance(first, str) or frames.control(first) != "turn.begin":
        raise ProtocolError("expected_turn_begin")
    return frames


async def run_turn(client, provider, frames: ClientFrames) -> None:
    binding = {
        "v": 1,
        "epoch": frames.epoch,
        "turn_id": frames.turn_id,
        "stream_id": frames.stream_id,
    }

    async def send_provider(kind: str) -> None:
        await provider.send(json.dumps({"event": kind}))

    async def receive_ready() -> None:
        first_event = json.loads(await provider.recv())
        if first_event.get("event") != "session.begin":
            raise ProtocolError("provider_not_ready")
        await send_provider("speech_start")
        await client.send(json.dumps({**binding, "type": "turn.ready"}))

    released = asyncio.Event()

    async def input_frames() -> None:
        async for message in client:
            if isinstance(message, bytes):
                if frames.next_sequence >= MAX_AUDIO_FRAMES:
                    raise ProtocolError("audio_limit")
                await provider.send(bytes(frames.audio(message)))
                continue
            event = frames.control(message)
            if event in ("turn.cancel", "session.stop"):
                return
            if event != "turn.end":
                raise ProtocolError("one_press_per_connection")
            if frames.next_sequence == 0:
                raise ProtocolError("empty_turn")
            released.set()
            await send_provider("speech_end")

    async def one_final() -> str:
        async for message in provider:
            event = json.loads(message)
            if event.get("event") == "error" and event.get("is_fatal") is True:
                raise ProtocolError("provider_error")
            if event.get("event") == "transcript.final" and released.is_set():
                text = event.get("text")
                if isinstance(text, str) and 0 < len(text.strip()) <= 1024:
                    return text.strip()
                raise ProtocolError("empty_or_invalid_final")
        raise ProtocolError("provider_closed")

    async with asyncio.timeout(TURN_SECONDS):
        await receive_ready()
        tasks = [
            asyncio.create_task(input_frames()),
            asyncio.create_task(one_final()),
            asyncio.create_task(released.wait()),
        ]
        try:
            receive, final, release = tasks
            done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            if release in done and receive not in done and final not in done:
                done, _ = await asyncio.wait(
                    (receive, final), timeout=FINAL_SECONDS, return_when=asyncio.FIRST_COMPLETED
                )
                if not done:
                    raise ProtocolError("final_timeout")
            # A cancellation or disconnect that completed with the result wins.
            if receive in done:
                receive.result()
                return
            text = final.result()
            await client.send(json.dumps({**binding, "type": "transcript.final", "text": text}))
        finally:
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)


def process_request_for(token: str) -> Callable:
    def process_request(connection, request):
        if request.path not in {
            "/guidance",
            "/guidance/v2",
            *(f"/ptt?language={lang}" for lang in LANGUAGES),
        }:
            return connection.respond(HTTPStatus.NOT_FOUND, "Unsupported route\n")
        authorization = request.headers.get_all("Authorization")
        if len(authorization) != 1 or not secrets.compare_digest(
            authorization[0].encode(), f"Bearer {token}".encode()
        ):
            return connection.respond(HTTPStatus.UNAUTHORIZED, "Authorization required\n")
        return None

    return process_request


async def relay_saaras(client, key: str, language: str) -> None:
    params = urlencode(
        {
            "model": "saaras:v4",
            "language_code": language,
            "mode": "codemix" if language == "auto" else "transcribe",
            "encoding": "linear16",
            "sample_rate": 16000,
            "endpointing": "manual",
            "stream_type": "fast",
        }
    )

    async def relay(frames: ClientFrames) -> None:
        if disconnected.done():
            return
        opened = False
        try:
            async with connect(
                "wss://api.sarvam.ai/speech-to-text-realtime/ws?" + params,
                additional_headers={"api-subscription-key": key},
                open_timeout=5,
                close_timeout=1,
                max_size=16384,
                max_queue=4,
            ) as provider:
                opened = True
                print("Saaras provider stream opened", flush=True)
                await run_turn(client, provider, frames)
        finally:
            if opened:
                print("Saaras provider stream ended", flush=True)

    begin = asyncio.create_task(receive_turn_begin(client))
    disconnected = asyncio.create_task(client.wait_closed())
    turn = None
    try:
        done, _ = await asyncio.wait((begin, disconnected), return_when=asyncio.FIRST_COMPLETED)
        if disconnected in done:
            return
        turn = asyncio.create_task(relay(begin.result()))
        done, _ = await asyncio.wait((turn, disconnected), return_when=asyncio.FIRST_COMPLETED)
        if turn in done:
            turn.result()
    except TimeoutError:
        if turn is None:
            await client.close(1008, "first_frame_timeout")
        else:
            await client.close(1011, "turn_failed")
    except ProtocolError:
        if turn is None:
            await client.close(1008, "invalid_turn")
        else:
            await client.close(1011, "turn_failed")
    except ConnectionClosed:
        pass
    except InvalidStatus as error:
        print(f"Saaras handshake declined status={error.response.status_code}", flush=True)
        await client.close(1011, "provider_unavailable")
    except Exception:
        # Provider exceptions can contain URLs or payloads. Report a fixed reason only.
        await client.close(1011, "turn_failed")
    finally:
        tasks = (begin, disconnected) if turn is None else (begin, disconnected, turn)
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        print("Saaras probe connection closed", flush=True)


async def relay_guidance(
    client,
    key: str,
    model: str,
    bulbul: BulbulConfig,
    admit: Callable[[], bool] = lambda: True,
    *,
    v2: bool = False,
) -> None:
    async with client_for(key) as http:
        chat, speech = SarvamChat(http, model), SarvamBulbul(http, bulbul)

        async def complete(*args):
            if not admit():
                raise ProviderError("demo_usage_limit")
            return await chat.complete(*args)

        def synthesize(text):
            if not admit():
                raise ProviderError("demo_usage_limit")
            return speech.pcm(text)

        def speak_assistance(text, language):
            if not admit():
                raise ProviderError("demo_usage_limit")
            config = replace(bulbul, language="en-IN" if language == "en" else "hi-IN")
            return SarvamBulbul(http, config).pcm(text)

        await run_guidance(
            client,
            complete,
            lambda marker: print(marker, flush=True),
            synthesize=synthesize,
            assistance=AssistanceSession() if v2 else None,
            speak_assistance=speak_assistance if v2 else None,
        )


async def serve_probe(key: str, token: str, model: str, bulbul: BulbulConfig) -> None:
    active = False
    guidance_active = False

    async def handler(client: ServerConnection) -> None:
        nonlocal active, guidance_active
        if client.request.path in {"/guidance", "/guidance/v2"}:
            if guidance_active:
                await client.close(1013, "guidance_busy")
                return
            guidance_active = True
            try:
                options = {"v2": True} if client.request.path == "/guidance/v2" else {}
                await relay_guidance(client, key, model, bulbul, **options)
            finally:
                guidance_active = False
            return
        if active:
            await client.close(1013, "session_busy")
            return
        active = True
        language = client.request.path.split("=", 1)[1]
        try:
            await relay_saaras(client, key, language)
        finally:
            active = False

    async with serve(
        handler,
        "127.0.0.1",
        PORT,
        process_request=process_request_for(token),
        compression=None,
        max_size=MAX_MESSAGE_BYTES,
        max_queue=4,
        close_timeout=1,
    ) as server:
        print(f"Saaras probe listening on loopback port {PORT}", flush=True)
        await server.serve_forever()


def main() -> None:
    load_dotenv()
    key = os.getenv("SARVAM_API_KEY", "").strip()
    token = os.getenv("SAHAJ_PTT_TOKEN", "")
    if not key or not 24 <= len(token) <= 128 or not token.isascii() or not token.isalnum():
        raise SystemExit("Set SARVAM_API_KEY and a 24-128 character alphanumeric SAHAJ_PTT_TOKEN.")
    model = os.getenv("SAHAJ_GUIDANCE_MODEL", "sarvam-105b-conversations")
    if model not in MODELS:
        raise SystemExit("Set SAHAJ_GUIDANCE_MODEL to a supported 105B model.")
    try:
        bulbul = BulbulConfig.from_env()
    except ValueError as error:
        raise SystemExit(str(error)) from None
    asyncio.run(serve_probe(key, token, model, bulbul))


if __name__ == "__main__":
    main()
