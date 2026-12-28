"""Hosted Settings demo. TLS terminates at the hosting platform."""

from __future__ import annotations

import asyncio
import os
import re
import time
from collections.abc import Awaitable, Callable
from functools import partial

import uvicorn
from fastapi import FastAPI, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse
from websockets.exceptions import ConnectionClosed

from .hosted_sessions import DemoSessions
from .providers.sarvam.bulbul import BulbulConfig
from .providers.sarvam.chat import MODELS
from .saaras_probe import LANGUAGES, relay_guidance, relay_saaras
from .schemas.settings_guidance import MAX_MESSAGE_BYTES

NO_STORE = {"Cache-Control": "no-store"}


def bearer(headers) -> str:
    values = headers.getlist("authorization")
    if len(values) != 1 or not values[0].startswith("Bearer "):
        return ""
    value = values[0][7:]
    return value if re.fullmatch(r"[A-Za-z0-9_.-]{1,1024}", value) else ""


class HostedSocket:
    """Translate ASGI disconnects and keep watching while provider work is pending."""

    def __init__(self, socket: WebSocket) -> None:
        self.socket = socket
        self.inbox: asyncio.Queue[str | bytes] = asyncio.Queue(maxsize=12)
        self.closed = asyncio.Event()
        self.close_sent = False

    async def receive(self) -> None:
        try:
            while True:
                message = await self.socket.receive()
                if message["type"] == "websocket.disconnect":
                    self.close_sent = True
                    return
                data = message.get("bytes")
                if data is None:
                    data = message["text"]
                size = len(data.encode()) if isinstance(data, str) else len(data)
                if size > MAX_MESSAGE_BYTES or self.inbox.full():
                    await self.close(1009, "input_limit")
                    return
                self.inbox.put_nowait(data)
        finally:
            self.closed.set()

    async def recv(self) -> str | bytes:
        return await self.inbox.get()

    async def wait_closed(self) -> None:
        await self.closed.wait()

    async def __aiter__(self):
        while True:
            yield await self.recv()

    async def send(self, data: str | bytes) -> None:
        if self.close_sent:
            raise ConnectionClosed(None, None)
        try:
            if isinstance(data, str):
                await self.socket.send_text(data)
            else:
                await self.socket.send_bytes(data)
        except (WebSocketDisconnect, OSError):
            raise ConnectionClosed(None, None) from None

    async def close(self, code: int = 1000, reason: str = "") -> None:
        if not self.close_sent:
            self.close_sent = True
            try:
                await self.socket.close(code, reason)
            except (WebSocketDisconnect, OSError):
                pass

    async def run(
        self, work: Callable[[], Awaitable[None]], *, closing: Callable[[], None] | None = None
    ) -> None:
        await self.socket.accept()
        reader = asyncio.create_task(self.receive())
        job = asyncio.create_task(work())
        close_code = 1000
        try:
            done, _ = await asyncio.wait((reader, job), return_when=asyncio.FIRST_COMPLETED)
            if reader in done:
                reader.result()
            if job in done:
                job.result()
        except ConnectionClosed:
            pass
        except Exception:
            # Exceptions from a provider can carry request or response contents.
            close_code = 1011
            print("Hosted transport failed", flush=True)
        finally:
            if closing is not None:
                closing()
            for task in (reader, job):
                task.cancel()
            await asyncio.gather(reader, job, return_exceptions=True)
            await self.close(close_code)


async def deny(socket: WebSocket, status: int) -> None:
    if "websocket.http.response" in socket.scope.get("extensions", {}):
        await socket.send_denial_response(JSONResponse({"error": "denied"}, status, NO_STORE))
    else:
        await socket.close(code=1008)


def create_app(sessions: DemoSessions, guidance, saaras) -> FastAPI:
    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)

    @app.get("/health")
    @app.get("/ready")
    async def health():
        return {"status": "ok"}

    @app.post("/v1/auth/demo")
    async def exchange(request: Request):
        status, token = sessions.exchange(bearer(request.headers))
        body = {"token": token} if token else {"error": "denied"}
        return JSONResponse(body, status, NO_STORE)

    @app.websocket("/guidance/v2")
    @app.websocket("/guidance")
    async def guide(socket: WebSocket):
        item = sessions.lookup(bearer(socket.headers))
        if item is None:
            await deny(socket, 401)
            return
        if socket.query_params:
            await deny(socket, 400)
            return
        if not sessions.claim(item):
            await deny(socket, 409)
            return
        transport = HostedSocket(socket)
        revoked = False

        def revoke() -> None:
            nonlocal revoked
            if not revoked:
                revoked = True
                sessions.revoke(item)

        def admit() -> bool:
            if revoked or item.decisions >= 18 or not sessions.reserve_work():
                return False
            item.decisions += 1
            return True

        try:
            async with asyncio.timeout(max(0, item.deadline - time.monotonic())):
                options = {"v2": True} if socket.url.path == "/guidance/v2" else {}
                await transport.run(
                    lambda: guidance(transport, admit=admit, **options), closing=revoke
                )
        except TimeoutError:
            pass
        finally:
            revoke()
            await sessions.retire(item)
            print("Hosted guidance session ended", flush=True)

    @app.websocket("/ptt")
    async def ptt(socket: WebSocket):
        item = sessions.lookup(bearer(socket.headers))
        if item is None or sessions.owner is not item:
            await deny(socket, 401)
            return
        values = list(socket.query_params.multi_items())
        if len(values) != 1 or values[0][0] != "language" or values[0][1] not in LANGUAGES:
            await deny(socket, 400)
            return
        if item.press is not None:
            await deny(socket, 409)
            return
        if item.presses >= 6 or not sessions.reserve_work():
            await deny(socket, 429)
            return
        item.presses += 1
        transport = HostedSocket(socket)
        press = asyncio.create_task(transport.run(lambda: saaras(transport, language=values[0][1])))
        item.press = press
        try:
            await press
        except asyncio.CancelledError:
            if asyncio.current_task().cancelling():
                raise
        finally:
            if item.press is press:
                item.press = None

    return app


def main() -> None:
    digest = os.environ.get("SAHAJ_HOSTED_INVITE_SHA256", "")
    signing_key = os.environ.get("SAHAJ_HOSTED_SIGNING_KEY", "")
    key = os.environ.get("SARVAM_API_KEY", "").strip()
    model = os.environ.get("SAHAJ_GUIDANCE_MODEL", "sarvam-105b-conversations")
    if not key or not re.fullmatch(r"[0-9a-f]{64}", digest) or len(signing_key) < 32:
        raise SystemExit("Hosted credentials are missing or invalid.")
    if model not in MODELS:
        raise SystemExit("Hosted guidance model is invalid.")
    try:
        bulbul = BulbulConfig.from_env()
        port = int(os.environ["PORT"])
    except (KeyError, ValueError):
        raise SystemExit("Hosted voice configuration or PORT is invalid.") from None
    if not 1 <= port <= 65535:
        raise SystemExit("Hosted PORT is invalid.")
    app = create_app(
        DemoSessions(digest, signing_key),
        partial(relay_guidance, key=key, model=model, bulbul=bulbul),
        partial(relay_saaras, key=key),
    )
    uvicorn.run(
        app,
        host="0.0.0.0",
        port=port,
        workers=1,
        access_log=False,
        log_level="warning",
        ws="websockets",
        ws_max_size=MAX_MESSAGE_BYTES,
        ws_max_queue=4,
        ws_ping_interval=5,
        ws_ping_timeout=5,
        ws_per_message_deflate=False,
        timeout_graceful_shutdown=10,
        proxy_headers=False,
    )


if __name__ == "__main__":
    main()
