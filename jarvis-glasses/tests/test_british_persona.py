"""British English by default: fixed replies, errors, confirmations and English commands."""

from __future__ import annotations

import asyncio
import random
import re
import string

import pytest

from jarvis.agent import Agent
from jarvis.desktop import DesktopController, FakePlatform
from jarvis.errors import JarvisError
from jarvis.intents import parse
from jarvis.memory import MemoryStore
from jarvis.persona import ERRORS_EN, PHRASES, Persona, is_serious, stock_phrases
from jarvis.security import ConfirmationGate
from jarvis.vision import ImagePipeline, encode_jpeg

HEBREW = re.compile(r"[\u0590-\u05FF]")


def slots_of(template: str) -> set[str]:
    return {f for _, f, _, _ in string.Formatter().parse(template) if f}


def test_every_phrase_has_english_and_hebrew_with_matching_slots():
    for key, entry in PHRASES.items():
        assert entry["en"] and entry["he"], key
        en_slots = set().union(*(slots_of(v) for v in entry["en"] + entry.get("wit", [])))
        he_slots = {s.removesuffix("_he") for s in slots_of(entry["he"])}
        assert he_slots <= en_slots | {"where"}, key
        for v in entry["en"] + entry.get("wit", []):
            assert not HEBREW.search(v), (key, v)


def test_wit_is_occasional_never_repeated_and_off_when_serious():
    p = Persona(rng=random.Random(7))
    said = [p.say("memory.saved") for _ in range(60)]
    wit = set(PHRASES["memory.saved"]["wit"])
    n_wit = sum(s in wit for s in said)
    assert 5 <= n_wit <= 35                                    # occasional, not every reply
    assert all(not (a in wit and b in wit) for a, b in zip(said, said[1:]))  # never twice in a row
    serious = Persona(serious=True, rng=random.Random(7))
    assert not any(serious.say("memory.saved") in wit for _ in range(60))


def test_hebrew_persona_keeps_the_original_text():
    assert Persona("he").say("memory.saved") == "אזכור."
    assert Persona("he").say("app.launching", app="Chrome") == "פותח את Chrome."


def test_errors_are_spoken_in_british_english():
    p = Persona()
    exc = JarvisError(code="DESKTOP_NO_SUCH_MONITOR", message="x", message_he="אין מסך",
                      details={"index": 3, "count": 2})
    assert p.error(exc) == "There's no screen 3, sir. 2 are connected."
    assert p.error(JarvisError(code="PROTO_UNKNOWN_TYPE", message="x")).startswith("The app and the PC disagree")
    assert p.error(JarvisError(code="SOMETHING_NEW", message="x")) == "I'm afraid something went wrong on the PC, sir."
    assert p.error(JarvisError(code="DESKTOP_APP_UNKNOWN", message="x")) == "I couldn't find an app called, sir." \
        or "{" not in p.error(JarvisError(code="DESKTOP_APP_UNKNOWN", message="x"))
    assert Persona("he").error(exc) == "אין מסך"
    assert all(not HEBREW.search(t) for t in ERRORS_EN.values())


@pytest.mark.parametrize("text,serious", [
    ("help me, there's a fire", True), ("אני צריך עזרה דחוף", True), ("open the fireworks video", False),
])
def test_serious_detection(text, serious):
    assert is_serious(text) is serious


@pytest.mark.parametrize("text,intent", [
    ("take a screenshot", "desktop.screenshot"), ("what's on my screen", "desktop.screenshot"),
    ("Jarvis, open Spotify", "desktop.open_app"), ("could you please launch notepad", "desktop.open_app"),
    ("move the window to screen two", "window.move"), ("yes please", "confirm.yes"), ("go ahead", "confirm.yes"),
    ("never mind", "confirm.no"), ("turn it up", "media.volume_up"), ("where are my keys", "memory.recall"),
    ("note that the car is on level 3", "memory.remember"), ("notepad", "chat"), ("what time is it", "system.time"),
    ("מה השעה", "system.time"), ("what day is it", "system.date"), ("find my file budget", "desktop.find_file"),
])
def test_english_commands(text, intent):
    assert parse(text).name == intent


def test_english_screen_numbers():
    assert parse("move the window to screen two").slots["screen"] == 2
    assert parse("put this window on the second screen").slots["screen"] == 2


# --- a whole journey in English: no Hebrew may reach the user --------------------------------------
@pytest.fixture
def agent(tmp_path):
    platform = FakePlatform()
    a = Agent(None, MemoryStore(tmp_path / "m.sqlite3"), ImagePipeline(None), DesktopController(platform),
              ConfirmationGate(ttl_s=2))
    yield a
    a.memory.close()


async def run(agent, s, msg, approve=True):
    task = asyncio.create_task(agent.handle(s, msg))
    for _ in range(100):
        await asyncio.sleep(0.005)
        if task.done():
            break
        for p in list(agent.gate.pending.values()):
            agent.gate.resolve(p.id, approve, s.device_id)
    return await task


async def test_english_journey_has_no_hebrew(agent):
    sent = []

    async def send(m):
        sent.append(m)
    s = agent.session("phone", send)
    from jarvis.glasses.mock import SCENES, synth_scene

    jpeg = synth_scene(SCENES["navy_shirt"])
    msgs = [
        {"type": "utterance", "text": "remember that the umbrella is by the door"},
        {"type": "utterance", "text": "where did I put the umbrella"},
        {"type": "utterance", "text": "open chrome"},
        {"type": "utterance", "text": "take a screenshot"},
        {"type": "utterance", "text": "move the window to screen 2"},
        {"type": "utterance", "text": "volume up"},
        {"type": "utterance", "text": "status"},
        {"type": "utterance", "text": "what time is it"},
        {"type": "utterance", "text": "yes"},
        {"type": "utterance", "text": "tell me something interesting"},   # no model: honest refusal
        {"type": "image", "purpose": "identify", "jpeg_b64": __import__("base64").b64encode(jpeg).decode()},
        {"type": "image", "purpose": "save", "label": "חולצה", "jpeg_b64": __import__("base64").b64encode(jpeg).decode()},
        {"type": "command", "name": "desktop.list_monitors", "args": {}},
        {"type": "command", "name": "wireless_display", "args": {}},
        {"type": "command", "name": "window.move", "args": {"screen": 7}},   # error path
        {"type": "command", "name": "nonsense", "args": {}},                  # protocol error path
    ]
    replies = [await run(agent, s, m) for m in msgs]
    spoken = [r.get("speech", "") for r in replies] + [m.get("summary_he", "") for m in sent]
    assert all(not HEBREW.search(t) for t in spoken), [t for t in spoken if HEBREW.search(t)]
    assert replies[1]["speech"] == "You told me: the umbrella is by the door"
    assert replies[2]["speech"] in [v.format(app="Chrome") for v in PHRASES["app.launching"]["en"] +
                                    PHRASES["app.launching"]["wit"]] or "chrome" in replies[2]["speech"].lower()
    assert replies[9]["speech"].startswith("I'm afraid I have no language model")
    assert replies[11]["speech"].startswith("Saved: shirt,")
    assert replies[14]["type"] == "error" and replies[14]["speech"].startswith("There's no screen 7")
    assert sent and sent[0]["type"] == "confirm_request" and sent[0]["summary_he"].endswith("?")


def test_stock_phrases_are_english():
    assert all(not HEBREW.search(p) for p in stock_phrases())
