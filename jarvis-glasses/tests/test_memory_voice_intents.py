"""Memory retrieval, Hebrew text/speech pipeline pieces and intent parsing."""

from __future__ import annotations

import pytest

from jarvis.intents import parse
from jarvis.memory import MemoryStore
from jarvis.voice import FakeSTT, FakeTTS, TranscriptWakeWord, index_terms, normalize, similarity, transliterate


# --- Hebrew normalisation ------------------------------------------------------------------------

def test_normalize_removes_niqqud_and_unifies_quotes():
    assert normalize("שָׁלוֹם, ג׳רוויס!") == "שלום ג'רוויס"


def test_prefix_stems_are_indexed():
    terms = index_terms("החולצה הכחולה בארון")
    assert "חולצה" in terms and "ארונ" in terms  # final nun unified for search


def test_transliteration_of_jarvis():
    assert transliterate("ג'רוויס") == "jrvis"
    assert similarity("ג'רוויס", "jarvis") > 0.8


# --- wake word -------------------------------------------------------------------------------------

@pytest.mark.parametrize(
    "utterance,remainder",
    [
        ("ג'רוויס מה הצבע", "מה הצבע"),
        ("גרוויס, מה הצבע של החולצה", "מה הצבע של החולצה"),
        ("jarvis what color is this", "what color is this"),
        ("ג׳ארביס צלם", "צלם"),
        ("היי ג'רוויס תפתח כרום", "תפתח כרום"),
    ],
)
def test_wake_word_variants(utterance, remainder):
    res = TranscriptWakeWord(["ג'רוויס", "jarvis"]).detect(utterance)
    assert res.detected, res
    assert res.remainder == remainder


@pytest.mark.parametrize("utterance", ["מה הצבע", "תגיד לי משהו", "גרביים כחולות", "", "service"])
def test_wake_word_rejects_other_speech(utterance):
    assert not TranscriptWakeWord(["ג'רוויס", "jarvis"]).detect(utterance).detected


def test_custom_wake_word_is_configurable():
    ww = TranscriptWakeWord(["מחשב"])
    assert ww.detect("מחשב מה השעה").detected
    assert not ww.detect("ג'רוויס מה השעה").detected


def test_hebrew_speech_pipeline_with_fake_engines():
    """STT → wake word → intent → TTS, exercised with deterministic engines."""
    stt = FakeSTT(["ג'רוויס, מה הצבע?", "סתם דיבור"])
    tts = FakeTTS()
    ww = TranscriptWakeWord(["ג'רוויס"])
    handled = []
    for _ in range(2):
        t = stt.transcribe(b"\x00\x00" * 1600)
        res = ww.detect(t.text)
        if res.detected:
            intent = parse(res.remainder)
            handled.append(intent.name)
            tts.speak("הצבע במרכז: כחול.", "he")
    assert handled == ["color.identify"]
    assert tts.spoken == [("הצבע במרכז: כחול.", "he")]


# --- intents -----------------------------------------------------------------------------------------

@pytest.mark.parametrize(
    "text,intent",
    [
        ("מה הצבע של זה", "color.identify"),
        ("איזה צבע זה?", "color.identify"),
        ("what color is this", "color.identify"),
        ("זה מתאים?", "color.match"),
        ("האם הם מתאימים", "color.match"),
        ("תשווה בין שני הפריטים", "color.compare"),
        ("שמור את החולצה", "outfit.save"),
        ("מה אני רואה", "vision.describe"),
        ("תקרא לי את השלט", "vision.describe"),
        ("צלם", "glasses.capture"),
        ("תזכור שהמפתחות במגירה", "memory.remember"),
        ("מה אתה זוכר על המפתחות", "memory.recall"),
        ("איפה שמתי את המפתחות", "memory.recall"),
        ("תשכח את הפגישה", "memory.forget"),
        ("פתח כרום", "desktop.open_app"),
        ("open notepad", "desktop.open_app"),
        ("חפש קובץ חשבונית ארנונה", "desktop.find_file"),
        ("צילום מסך", "desktop.screenshot"),
        ("הצג את התמונה על מסך 2", "display.show"),
        ("תעביר את החלון למסך השני", "window.move"),
        ("עצור", "media.play_pause"),
        ("השיר הבא", "media.next"),
        ("הגבר", "media.volume_up"),
        ("כן", "confirm.yes"),
        ("בטל", "confirm.no"),
        ("ספר לי בדיחה", "chat"),
    ],
)
def test_intents(text, intent):
    assert parse(text).name == intent


def test_intent_slots():
    assert parse("תזכור שהמפתחות במגירה").slots["text"] == "המפתחות במגירה"
    assert parse("פתח את כרום").slots["app"] == "כרום"
    assert parse("הצג על מסך 2").slots["screen"] == 2
    assert parse("תעביר את החלון למסך השני").slots["screen"] == 2
    assert parse("הצג בטלוויזיה", aliases={"טלוויזיה": 3}).slots["screen"] == 3
    assert parse("חפש קובץ חשבונית").slots["query"] == "חשבונית"


# --- memory --------------------------------------------------------------------------------------------

@pytest.fixture
def store(tmp_path):
    s = MemoryStore(tmp_path / "m.sqlite3")
    yield s
    s.close()


def test_remember_and_recall_hebrew_with_prefixes(store):
    store.remember("המפתחות של הרכב נמצאים במגירה העליונה במטבח")
    store.remember("יום ההולדת של אמא ב-12 במרץ")
    store.remember("החולצה הכחולה בכביסה")
    hits = store.recall("איפה המפתחות?")
    assert hits and "מפתחות" in hits[0].text
    hits = store.recall("מתי יום הולדת של אמא")
    assert hits[0].text.startswith("יום ההולדת")
    assert store.recall("חולצה כחולה")[0].text == "החולצה הכחולה בכביסה"


def test_recall_ignores_stopwords_only_queries(store):
    store.remember("משהו")
    assert store.recall("מה זה") == []


def test_forget_is_soft_until_purged(store, tmp_path):
    jpeg = b"\xff\xd8fakejpeg\xff\xd9"
    img_id = store.add_image(jpeg, "חולצה אדומה", data={"colors_he": ["אדום"]})
    assert store.recall("אדום")[0].id == img_id
    assert store.add_image(jpeg, "duplicate") == img_id  # de-duplicated by hash
    assert store.forget(img_id)
    assert store.recall("אדום") == []
    assert store.restore(img_id)
    assert store.forget(img_id)
    path = store.export() and None
    assert store.purge() == 1
    assert not list((tmp_path / "media").rglob("*.jpg"))


def test_memory_persists_across_instances(tmp_path):
    s1 = MemoryStore(tmp_path / "m.sqlite3")
    s1.remember("הסיסמה לוויפי של השכנים היא לא עניין שלי", kind="note")
    s1.close()
    s2 = MemoryStore(tmp_path / "m.sqlite3")
    assert s2.recall("וויפי")[0].kind == "note"
    assert s2.stats() == {"note": 1}
    s2.close()


def test_visual_memory_search_by_color(store):
    store.add_image(b"\xff\xd8a\xff\xd9", "מכנסיים", data={"colors_he": ["בז'"], "tags": ["מכנסיים", "ארון"]})
    store.add_image(b"\xff\xd8b\xff\xd9", "חולצה", data={"colors_he": ["כחול כהה"]})
    hits = store.recall("כחול", kinds=["image"])
    assert [h.text for h in hits] == ["חולצה"]


def test_empty_memory_rejected(store):
    with pytest.raises(ValueError):
        store.remember("   ")
