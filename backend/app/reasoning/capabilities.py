"""Settings steps available to the M2/M3 engine."""

from app.schemas.assistance import Screen

SETTINGS_CONTEXTS = {"home", "display", "settings"}


def settings_step(goal: str, screen: Screen) -> str:
    if screen.fact == "unavailable" or screen.context not in SETTINGS_CONTEXTS:
        return "wait"
    if goal != "font":
        return "unsupported" if screen.context == "home" else "wait"
    if screen.context == "home":
        return "open_settings"
    if screen.context == "display":
        return "open_font"
    if screen.fact == "increased":
        return "increased"
    if "font_size" in screen.candidates:
        return screen.fact if screen.fact in {"decreased", "display_changed"} else "font"
    return "wait"
