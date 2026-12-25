"""Credential-free checks for the Sarvam smoke test."""

from __future__ import annotations

import importlib.util
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "sarvam_smoke_test.py"
SPEC = importlib.util.spec_from_file_location("sarvam_smoke_test", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def test_missing_key_fails_without_revealing_key(monkeypatch, capsys) -> None:
    """Missing credentials produce a concise failure and no secret output."""
    monkeypatch.setattr(MODULE, "load_dotenv", lambda *_args, **_kwargs: None)
    monkeypatch.delenv("SARVAM_API_KEY", raising=False)

    assert MODULE.main() == 1
    captured = capsys.readouterr()
    assert "missing" in captured.err
    assert captured.out == ""
