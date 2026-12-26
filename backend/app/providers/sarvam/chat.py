from __future__ import annotations

from dataclasses import dataclass

import httpx

MODELS = ("sarvam-105b", "sarvam-105b-conversations")
DEADLINE_SECONDS = 8


class ProviderError(RuntimeError):
    """Only fixed error categories and HTTP status codes leave the adapter."""


@dataclass
class SarvamChat:
    http: httpx.AsyncClient
    model: str
    reasoning_tokens: int | None = None

    async def complete(self, name: str, schema: dict, messages: list[dict[str, str]]) -> str:
        payload = {
            "model": self.model,
            "messages": messages,
            "stream": False,
            "temperature": 0.2,
            "max_tokens": 128,
            "response_format": {
                "type": "json_schema",
                "json_schema": {"name": name, "strict": True, "schema": schema},
            },
        }
        if self.model == "sarvam-105b":
            payload["reasoning_effort"] = None
        self.reasoning_tokens = None
        try:
            response = await self.http.post("/v2/chat/completions", json=payload)
        except httpx.RequestError:
            raise ProviderError("transport_error") from None
        if not response.is_success:
            raise ProviderError(f"provider_http_{response.status_code}")
        try:
            body = response.json()
            choice = body["choices"][0]
            message = choice["message"]
            content = message["content"]
            if (
                choice["finish_reason"] != "stop"
                or message.get("refusal")
                or message.get("tool_calls")
                or not isinstance(content, str)
                or not 0 < len(content.strip()) <= 2048
            ):
                raise ProviderError("unusable_completion")
            usage = body.get("usage") or {}
            tokens = (usage.get("completion_tokens_details") or {}).get("reasoning_tokens")
            if type(tokens) is int and tokens >= 0:
                self.reasoning_tokens = tokens
        except (ValueError, KeyError, TypeError, IndexError, AttributeError):
            raise ProviderError("invalid_completion") from None
        return content


def client_for(key: str) -> httpx.AsyncClient:
    return httpx.AsyncClient(
        base_url="https://api.sarvam.ai",
        headers={"api-subscription-key": key},
        timeout=DEADLINE_SECONDS,
        follow_redirects=False,
    )
