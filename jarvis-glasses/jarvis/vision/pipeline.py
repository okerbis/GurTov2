"""Image capture → analysis pipeline.

Colour answers are computed locally and deterministically (no AI, no cost,
works offline). An AI vision model is used only to name the object or answer
a free-form question, and its colour words are constrained to the same simple
vocabulary – with the local measurement passed in as a hint, exactly like the
user's Ma-hatzeva app did.
"""

from __future__ import annotations

import io
import json
import logging
import re
from dataclasses import dataclass, field
from typing import Any

import numpy as np
from PIL import Image, ImageOps

from ..ai.types import ChatMessage, ChatRequest
from ..errors import JarvisError
from .color import uk, hex_of, name_color
from .dominant import center_sample, dominant_colors, lighting_report
from .matching import Garment, advise_outfit

log = logging.getLogger(__name__)

MAX_SIDE = 1024
MAX_BYTES = 20 * 1024 * 1024

VISION_SYSTEM_HE = (
    "אתה עוזר אישי בעברית למשתמש עיוור צבעים שמרכיב משקפיים חכמים. ענה קצר וברור, במשפט או שניים. "
    "השתמש רק בשמות צבעים פשוטים: אדום, כתום, צהוב, ירוק, טורקיז, כחול, סגול, ורוד, חום, בז', אפור, שחור, לבן, "
    "ואפשר להוסיף 'כהה' או 'בהיר'. אסור להשתמש בשמות כמו בורדו, אפרסק, זית, חציל."
)
VISION_SYSTEM_EN = (
    "You are JARVIS, a personal assistant for a colour-blind user who wears smart glasses. Reply in British English, "
    "in one or two short sentences, addressing the user as sir. Use only simple colour names: red, orange, yellow, "
    "green, turquoise, blue, purple, pink, brown, beige, grey, black, white, optionally with 'dark' or 'light'. "
    "Never use names like burgundy, peach, olive or aubergine. If you are unsure, say so."
)


def decode_image(data: bytes) -> np.ndarray:
    if not data:
        raise _bad_image("empty image")
    if len(data) > MAX_BYTES:
        raise _bad_image("image larger than 20 MB")
    try:
        img = Image.open(io.BytesIO(data))
        img = ImageOps.exif_transpose(img).convert("RGB")
    except Exception as exc:  # Pillow raises many types
        raise _bad_image(type(exc).__name__) from exc
    img.thumbnail((MAX_SIDE, MAX_SIDE))
    return np.asarray(img, dtype=np.uint8)


def encode_jpeg(arr: np.ndarray, quality: int = 85) -> bytes:
    buf = io.BytesIO()
    Image.fromarray(arr).save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def _bad_image(reason: str) -> JarvisError:
    return JarvisError(
        code="IMG_INVALID",
        message=f"Could not decode image: {reason}",
        message_he="לא הצלחתי לקרוא את התמונה.",
        action="Capture the photo again.",
        retryable=True,
    )


@dataclass
class ColorAnalysis:
    center_rgb: tuple[int, int, int]
    center_name_he: str
    center_name_en: str
    dominant: list[dict]
    lighting: dict
    speech_he: str
    width: int = 0
    speech_en: str = ""
    height: int = 0
    extra: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict:
        return {
            "center": {"rgb": list(self.center_rgb), "hex": hex_of(self.center_rgb),
                       "name_he": self.center_name_he, "name_en": self.center_name_en},
            "dominant": self.dominant,
            "lighting": self.lighting,
            "speech_he": self.speech_he,
            "speech_en": self.speech_en,
            "size": [self.width, self.height],
            **self.extra,
        }


def analyze_colors(img: np.ndarray) -> ColorAnalysis:
    center = center_sample(img)
    cname = name_color(*center)
    clusters = dominant_colors(img)
    light = lighting_report(img)
    others = [c.name.he for c in clusters if c.name.he != cname.he][:2]
    speech = f"הצבע במרכז: {cname.he}."
    if others:
        speech += " צבעים נוספים: " + ", ".join(others) + "."
    for w in light.warnings_he[:1]:
        speech += " " + w
    others_en = [uk(c.name.en) for c in clusters if c.name.he != cname.he][:2]
    speech_en = f"The centre is {uk(cname.en)}."
    if others_en:
        speech_en += " I can also see " + " and ".join(others_en) + "."
    for w in light.warnings_en[:1]:
        speech_en += " " + w
    return ColorAnalysis(
        center_rgb=center,
        center_name_he=cname.he,
        center_name_en=cname.en,
        dominant=[c.to_dict() for c in clusters],
        lighting=light.to_dict(),
        speech_he=speech,
        speech_en=speech_en,
        width=img.shape[1],
        height=img.shape[0],
    )


def split_items(img: np.ndarray, mode: str) -> list[np.ndarray]:
    h, w = img.shape[:2]
    if mode == "left_right":
        return [img[:, : w // 2], img[:, w // 2 :]]
    if mode == "top_bottom":
        return [img[: h // 2], img[h // 2 :]]
    raise ValueError(f"unknown split mode {mode!r}")


def garment_from_image(img: np.ndarray, label_he: str) -> Garment:
    clusters = dominant_colors(img, k=3, focus=0.5)
    rgb = clusters[0].rgb if clusters else center_sample(img)
    return Garment(label_he, rgb)


class ImagePipeline:
    def __init__(self, router=None, cvd_type: str = "unknown"):
        self.router = router
        self.cvd_type = cvd_type

    def colors(self, data: bytes) -> ColorAnalysis:
        return analyze_colors(decode_image(data))

    def compare_in_one_photo(self, data: bytes, mode: str = "left_right",
                             labels: tuple[str, str] = ("הפריט השמאלי", "הפריט הימני")) -> dict:
        img = decode_image(data)
        if mode == "top_bottom" and labels == ("הפריט השמאלי", "הפריט הימני"):
            labels = ("הפריט העליון", "הפריט התחתון")
        parts = split_items(img, mode)
        garments = [garment_from_image(p, lab) for p, lab in zip(parts, labels)]
        return advise_outfit(garments, self.cvd_type)

    def match_garments(self, garments: list[Garment]) -> dict:
        return advise_outfit(garments, self.cvd_type)

    async def describe(self, data: bytes, question_he: str | None = None, english: bool = False) -> dict:
        """Local colour analysis + optional AI description. Never fails because AI is down."""
        img = decode_image(data)
        colors = analyze_colors(img)
        result: dict[str, Any] = {"colors": colors.to_dict(), "speech_he": colors.speech_he,
                                  "speech_en": colors.speech_en}
        if self.router is None:
            result["ai"] = {"available": False, "reason": "no router"}
            return result
        if english:
            prompt = question_he or "What is the item in the middle of the picture? Give a short name and its main colour."
            prompt += f"\nHint: the pixels in the centre measure roughly '{uk(colors.center_name_en)}'."
        else:
            prompt = question_he or "מה הפריט שבמרכז התמונה? ענה בשם קצר של הפריט ובצבע העיקרי שלו."
            prompt += f"\nרמז: מדידת הפיקסלים במרכז זיהתה בערך '{colors.center_name_he}'."
        request = ChatRequest(
            task="vision",
            system=VISION_SYSTEM_EN if english else VISION_SYSTEM_HE,
            messages=[ChatMessage("user", prompt)],
            images=[encode_jpeg(img)],
            personal_data=True,
            max_tokens=200,
        )
        try:
            response = await self.router.generate(request)
        except JarvisError as exc:
            log.info("AI description unavailable: %s", exc.code)
            result["ai"] = {"available": False, "error": exc.to_dict()}
            return result
        text = _strip_code_fences(response.text)
        result["ai"] = {"available": True, "text": text, "provider": response.provider, "model": response.model}
        result["speech_he"] = f"{text} ({colors.speech_he})" if question_he is None else text
        result["speech_en"] = f"{text} {colors.speech_en}" if question_he is None else text
        return result


def _strip_code_fences(text: str) -> str:
    text = re.sub(r"```(?:json)?", "", text).strip()
    try:  # Some models still answer in JSON; flatten it.
        obj = json.loads(text)
        if isinstance(obj, dict):
            return ", ".join(str(v) for v in obj.values())
    except ValueError:
        pass
    return text
