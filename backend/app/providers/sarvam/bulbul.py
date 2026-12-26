"""Request-scoped Bulbul streaming and its opt-in synthetic preflight."""

from __future__ import annotations

import asyncio
import io
import os
import time
import wave
from collections.abc import AsyncGenerator, Callable
from contextlib import aclosing
from dataclasses import dataclass

import httpx
from dotenv import load_dotenv

from app.providers.sarvam.chat import ProviderError, client_for
from app.schemas.settings_guidance import (
    FONT_SIZE_INSTRUCTION,
    OUTPUT_CHUNK_BYTES,
    OUTPUT_MAX_BYTES,
)

START_SECONDS = 5
STALL_SECONDS = 2
TOTAL_SECONDS = 12
RATE = 16_000
SPEAKERS = {"bulbul:v4-flash": "simran_en_customer", "bulbul:v3": "shubh"}
SpeechStream = Callable[[str], AsyncGenerator[bytes, None]]


@dataclass(frozen=True)
class BulbulConfig:
    model: str
    speaker: str
    language: str

    @classmethod
    def from_env(cls) -> BulbulConfig:
        model = os.getenv("SAHAJ_BULBUL_MODEL", "bulbul:v4-flash").strip()
        speaker = os.getenv("SAHAJ_BULBUL_SPEAKER", SPEAKERS.get(model, "")).strip()
        language = os.getenv("SAHAJ_BULBUL_LANGUAGE", "en-IN").strip()
        if model not in SPEAKERS or not speaker or language not in {"en-IN", "hi-IN"}:
            raise ValueError("Invalid Bulbul model, speaker, or language configuration.")
        return cls(model, speaker, language)


@dataclass
class SarvamBulbul:
    http: httpx.AsyncClient
    config: BulbulConfig

    async def pcm(self, text: str) -> AsyncGenerator[bytes, None]:
        pending = bytearray()
        total = 0
        async with aclosing(self.body(text, "linear16", "audio/pcm")) as response:
            async for data in response:
                total += len(data)
                if total > OUTPUT_MAX_BYTES:
                    raise ProviderError("audio_limit")
                pending.extend(data)
                offset = 0
                while len(pending) - offset >= OUTPUT_CHUNK_BYTES:
                    end = offset + OUTPUT_CHUNK_BYTES
                    yield bytes(pending[offset:end])
                    offset = end
                del pending[:offset]
        if not total or len(pending) % 2:
            raise ProviderError("invalid_pcm")
        if pending:
            yield bytes(pending)

    async def body(self, text: str, codec: str, media_type: str) -> AsyncGenerator[bytes, None]:
        payload = {
            "text": text,
            "model": self.config.model,
            "speaker": self.config.speaker,
            "language_code": self.config.language,
            "speech_sample_rate": RATE,
            "output_audio_codec": codec,
        }
        try:
            async with self.http.stream(
                "POST",
                "/text-to-speech/stream",
                json=payload,
                headers={"Accept-Encoding": "identity"},
            ) as response:
                if not response.is_success:
                    raise ProviderError(f"provider_http_{response.status_code}")
                content_type = response.headers.get("content-type", "").split(";", 1)[0]
                if content_type.strip().lower() != media_type:
                    raise ProviderError("invalid_media_type")
                async for data in response.aiter_bytes():
                    if data:
                        yield data
        except httpx.RequestError:
            raise ProviderError("transport_error") from None


async def preflight(key: str, config: BulbulConfig) -> None:
    from array import array
    from sys import byteorder

    async with client_for(key) as http:
        provider = SarvamBulbul(http, config)
        print(
            f"Bulbul preflight model={config.model} speaker={config.speaker} "
            f"language={config.language}"
        )
        for name, text in (
            ("synthetic", "The window opens in the morning."),
            ("approved", FONT_SIZE_INSTRUCTION),
        ):
            started = time.monotonic()
            async with asyncio.timeout(TOTAL_SECONDS), aclosing(provider.pcm(text)) as pcm:
                first = await asyncio.wait_for(anext(pcm), START_SECONDS)
                first_ms = round((time.monotonic() - started) * 1000)
                raw = bytearray(first)
                while chunk := await asyncio.wait_for(anext(pcm, b""), STALL_SECONDS):
                    raw.extend(chunk)
            total_ms = round((time.monotonic() - started) * 1000)
            if raw[:4] in (b"RIFF", b"RIFX", b"OggS", b"fLaC"):
                raise ProviderError("unexpected_container")
            # A WAV control makes channel count, sample width and sample rate observable.
            async with (
                asyncio.timeout(TOTAL_SECONDS),
                aclosing(provider.body(text, "wav", "audio/wav")) as wav_chunks,
            ):
                control = bytearray()
                async for chunk in wav_chunks:
                    control.extend(chunk)
                    if len(control) > OUTPUT_MAX_BYTES + 4096:
                        raise ProviderError("wav_limit")
            with wave.open(io.BytesIO(control), "rb") as wav:
                if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) != (1, 2, RATE):
                    raise ProviderError("unexpected_wav_format")
                wav_frames = len(wav.readframes(OUTPUT_MAX_BYTES // 2)) // 2
            samples = array("h")
            samples.frombytes(raw)
            if byteorder != "little":
                samples.byteswap()
            little_delta = sum(abs(a - b) for a, b in zip(samples, samples[1:], strict=False))
            samples.byteswap()
            swapped_delta = sum(abs(a - b) for a, b in zip(samples, samples[1:], strict=False))
            if (
                not 0 < little_delta < swapped_delta
                or not 0.67 < len(samples) / max(1, wav_frames) < 1.5
            ):
                raise ProviderError("unverified_pcm_layout")
            print(
                f"Bulbul {name} first_pcm_ms={first_ms} total_ms={total_ms} pcm_ms={len(raw) // 32}"
            )
        async with aclosing(provider.pcm(FONT_SIZE_INSTRUCTION)) as pcm:
            await asyncio.wait_for(anext(pcm), START_SECONDS)
        print("Bulbul early response close passed")


def main() -> None:
    load_dotenv()
    key = os.getenv("SARVAM_API_KEY", "").strip()
    if not key:
        raise SystemExit("Bulbul preflight requires the local Sarvam key.")
    try:
        asyncio.run(preflight(key, BulbulConfig.from_env()))
    except ProviderError as error:
        raise SystemExit(f"Bulbul preflight failed: {error}") from None
    except (TimeoutError, EOFError, StopAsyncIteration, ValueError, wave.Error) as error:
        raise SystemExit(f"Bulbul preflight failed: {type(error).__name__}") from None


if __name__ == "__main__":
    main()
