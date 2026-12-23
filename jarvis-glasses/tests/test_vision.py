"""Image processing: colour science, naming, CVD, dominant colours, matching, pipeline."""

from __future__ import annotations

import io

import numpy as np
import pytest
from PIL import Image

from jarvis.ai import AIRouter, QuotaTracker
from jarvis.ai.http import HttpResult, unreachable
from jarvis.config import AIConfig, ProviderConfig
from jarvis.errors import JarvisError
from jarvis.vision import (
    Garment, ImagePipeline, advise_outfit, advise_pair, analyze_colors, confusable, decode_image,
    delta_e2000, dominant_colors, lighting_report, name_color, simulate,
)


def solid(rgb, size=(120, 160)):
    return np.full((size[0], size[1], 3), rgb, dtype=np.uint8)


def jpeg(arr, quality=95) -> bytes:
    buf = io.BytesIO()
    Image.fromarray(arr).save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


# --- CIEDE2000 (Sharma, Wu & Dalal 2005 reference data) ------------------------------

@pytest.mark.parametrize(
    "lab1,lab2,expected",
    [
        ((50.0, 2.6772, -79.7751), (50.0, 0.0, -82.7485), 2.0425),
        ((50.0, 0.0, 0.0), (50.0, -1.0, 2.0), 2.3669),
        ((50.0, 2.5, 0.0), (73.0, 25.0, -18.0), 27.1492),
        ((60.2574, -34.0099, 36.2677), (60.4626, -34.1751, 39.4387), 1.2644),
        ((22.7233, 20.0904, -46.6940), (23.0331, 14.9730, -42.5619), 2.0373),
    ],
)
def test_ciede2000_reference_values(lab1, lab2, expected):
    assert delta_e2000(lab1, lab2) == pytest.approx(expected, abs=1e-4)


# --- naming (Ma-hatzeva vocabulary) --------------------------------------------------

@pytest.mark.parametrize(
    "rgb,expected",
    [
        ((255, 0, 0), "אדום"),
        ((0, 0, 128), "כחול כהה"),
        ((195, 176, 145), "בז'"),
        ((255, 165, 0), "כתום"),
        ((139, 69, 19), "חום"),
        ((128, 128, 128), "אפור"),
        ((10, 10, 10), "שחור"),
        ((250, 250, 250), "לבן"),
        ((64, 224, 208), "טורקיז"),
        ((255, 192, 203), "ורוד"),
        ((128, 0, 128), "סגול כהה"),
        ((150, 60, 170), "סגול"),
        ((0, 128, 0), "ירוק כהה"),
        ((255, 255, 0), "צהוב"),
        ((200, 200, 200), "אפור בהיר"),
    ],
)
def test_hebrew_color_names(rgb, expected):
    assert name_color(*rgb).he == expected


def test_only_simple_vocabulary_is_ever_produced():
    allowed = {"אדום", "כתום", "צהוב", "ירוק", "טורקיז", "כחול", "סגול", "ורוד", "חום", "בז'", "אפור", "שחור",
               "לבן", "כהה", "בהיר"}
    rng = np.random.default_rng(1)
    for rgb in rng.integers(0, 256, size=(3000, 3)):
        words = set(name_color(*rgb).he.split())
        assert words <= allowed, (rgb, words)


def test_navy_counts_as_neutral_for_clothing():
    assert name_color(20, 30, 70).is_neutral
    assert not name_color(200, 30, 30).is_neutral


# --- CVD simulation ---------------------------------------------------------------------

def test_simulation_preserves_grays():
    for kind in ("protan", "deutan", "tritan"):
        out = simulate((128, 128, 128), kind)
        assert np.all(np.abs(out - 128) <= 2)


def test_classic_confusions_are_detected():
    navy, purple = (30, 40, 110), (85, 35, 125)
    assert confusable(navy, purple, "protan")
    assert confusable(navy, purple, "deutan")
    assert not confusable(navy, purple, "tritan")
    assert confusable((220, 150, 170), (170, 170, 170), "deutan")  # pink vs gray


def test_black_and_navy_are_not_flagged():
    assert not confusable((20, 20, 25), (25, 30, 70), "deutan")


# --- dominant colours and lighting ---------------------------------------------------------

def test_dominant_colors_two_regions():
    img = solid((200, 30, 30))
    img[:, 80:] = (30, 40, 140)
    clusters = dominant_colors(img, focus=1.0)
    names = [c.name.he for c in clusters[:2]]
    assert set(names) == {"אדום", "כחול"}
    assert clusters[0].proportion == pytest.approx(0.5, abs=0.1)


def test_dominant_colors_is_deterministic():
    rng = np.random.default_rng(3)
    img = rng.integers(0, 255, size=(80, 80, 3), dtype=np.uint8)
    a = [c.hex for c in dominant_colors(img)]
    b = [c.hex for c in dominant_colors(img)]
    assert a == b


def test_lighting_warns_on_dark_image():
    rep = lighting_report(solid((8, 8, 10)))
    assert not rep.reliable and rep.warnings_he


def test_lighting_detects_warm_cast():
    img = solid((255, 235, 190))  # white paper under tungsten light
    img[:20] = (120, 90, 60)
    rep = lighting_report(img)
    assert rep.cast == "warm"


def test_analyze_colors_speech_mentions_center_color():
    img = solid((250, 250, 250))
    img[40:80, 60:100] = (30, 40, 140)
    res = analyze_colors(img)
    assert res.center_name_he == "כחול"
    assert res.speech_he.startswith("הצבע במרכז: כחול")


# --- matching -----------------------------------------------------------------------------

def test_neutral_pairs_are_great():
    adv = advise_pair(Garment("חולצה", (245, 245, 245)), Garment("מכנסיים", (30, 30, 35)))
    assert adv.verdict == "great"


def test_neutral_with_color_is_great():
    adv = advise_pair(Garment("חולצה", (200, 30, 30)), Garment("מכנסיים", (25, 30, 70)))
    assert adv.verdict == "great"


def test_red_green_clash():
    adv = advise_pair(Garment("חולצה", (200, 30, 30)), Garment("מכנסיים", (40, 150, 40)))
    assert adv.verdict == "clash"


def test_near_miss_black_vs_charcoal():
    adv = advise_pair(Garment("חליפה", (25, 25, 25)), Garment("מכנסיים", (45, 45, 48)))
    assert adv.verdict == "near_miss"


def test_cvd_warning_for_navy_and_purple():
    adv = advise_pair(Garment("חולצה", (85, 35, 125)), Garment("מכנסיים", (30, 40, 110)), cvd_type="deutan")
    assert adv.cvd_warning_he and "שונים" in adv.cvd_warning_he


def test_outfit_with_three_strong_colors_is_flagged():
    res = advise_outfit([Garment("חולצה", (200, 30, 30)), Garment("מכנסיים", (230, 200, 30)),
                         Garment("נעליים", (40, 150, 40))])
    assert res["score"] <= 55
    assert res["notes_he"]
    assert res["speech_he"].startswith("חולצה:")


# --- pipeline ------------------------------------------------------------------------------

def test_decode_rejects_garbage():
    with pytest.raises(JarvisError) as ei:
        decode_image(b"not an image")
    assert ei.value.code == "IMG_INVALID"


def test_decode_applies_exif_orientation():
    img = Image.fromarray(solid((10, 200, 10), size=(40, 80)))
    exif = img.getexif()
    exif[0x0112] = 6  # rotate 90°
    buf = io.BytesIO()
    img.save(buf, format="JPEG", exif=exif)
    arr = decode_image(buf.getvalue())
    assert arr.shape[:2] == (80, 40)


def test_compare_two_items_in_one_photo():
    img = solid((30, 40, 110))
    img[:, 80:] = (85, 35, 125)
    res = ImagePipeline(cvd_type="deutan").compare_in_one_photo(jpeg(img))
    assert res["pairs"][0]["cvd_warning_he"]


async def test_describe_works_offline_without_ai():
    res = await ImagePipeline(router=None).describe(jpeg(solid((200, 30, 30))))
    assert res["colors"]["center"]["name_he"] == "אדום"
    assert res["ai"]["available"] is False


async def test_describe_uses_local_vision_model_with_hint(fake_http):
    fake_http.script("11434", HttpResult(200, {"message": {"content": "חולצה, אדום"}}))
    router = AIRouter(
        AIConfig([ProviderConfig(name="ollama", kind="ollama", enabled=True, base_url="http://127.0.0.1:11434",
                                 models={"vision": "gemma3:4b"})], {"vision": ["ollama"]}),
        fake_http, quota=QuotaTracker())
    res = await ImagePipeline(router).describe(jpeg(solid((200, 30, 30))))
    assert res["ai"]["text"] == "חולצה, אדום"
    sent = fake_http.calls[0][1]["messages"]
    assert "אדום" in sent[-1]["content"] and sent[-1]["images"]


async def test_describe_survives_ai_failure(fake_http):
    fake_http.script("11434", unreachable("http://127.0.0.1:11434", "down"))
    router = AIRouter(
        AIConfig([ProviderConfig(name="ollama", kind="ollama", enabled=True, base_url="http://127.0.0.1:11434",
                                 models={"vision": "gemma3:4b"})], {"vision": ["ollama"]}),
        fake_http, quota=QuotaTracker())
    res = await ImagePipeline(router).describe(jpeg(solid((30, 40, 140))))
    assert res["ai"]["available"] is False
    assert res["ai"]["error"]["code"] == "AI_NO_PROVIDER"
    assert "כחול" in res["speech_he"]
