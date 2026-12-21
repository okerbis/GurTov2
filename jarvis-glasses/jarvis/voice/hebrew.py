"""Hebrew text normalisation for search, wake-word and intent matching."""

from __future__ import annotations

import re
import unicodedata

_NIQQUD = re.compile(r"[\u0591-\u05BD\u05BF-\u05C2\u05C4-\u05C7]")
_FINALS = str.maketrans({"ך": "כ", "ם": "מ", "ן": "נ", "ף": "פ", "ץ": "צ"})
_APOSTROPHES = str.maketrans({"׳": "'", "’": "'", "‘": "'", "`": "'", "´": "'", "״": '"', "“": '"', "”": '"'})
_PUNCT = re.compile(r"[^\w\s'\"]", re.UNICODE)
# Single-letter prefixes (and common combinations) attached to Hebrew words.
_PREFIXES = ("וכש", "וכשה", "כשה", "שה", "וה", "וב", "ול", "ומ", "וש", "מה", "לכש", "כש", "בה", "לה", "מש",
             "ו", "ה", "ב", "ל", "מ", "ש", "כ")
_HEB = re.compile(r"[\u05D0-\u05EA]")


def strip_niqqud(text: str) -> str:
    return _NIQQUD.sub("", text)


def normalize(text: str, finals: bool = False) -> str:
    """Lower-case Latin, drop niqqud and punctuation, unify quotes, collapse spaces."""
    text = unicodedata.normalize("NFC", text or "")
    text = strip_niqqud(text).translate(_APOSTROPHES)
    text = text.replace("\u05BE", " ")  # maqaf
    text = _PUNCT.sub(" ", text).lower()
    if finals:
        text = text.translate(_FINALS)
    return " ".join(text.split())


def is_hebrew(text: str) -> bool:
    return bool(_HEB.search(text or ""))


def stems(token: str) -> list[str]:
    """Return the token plus plausible prefix-stripped variants (length ≥ 2)."""
    out = [token]
    if not is_hebrew(token):
        return out
    for p in sorted(_PREFIXES, key=len, reverse=True):
        if token.startswith(p) and len(token) - len(p) >= 2:
            stem = token[len(p):]
            if stem not in out:
                out.append(stem)
    return out


def index_terms(text: str) -> list[str]:
    terms: list[str] = []
    for tok in normalize(text, finals=True).replace("'", "").replace('"', "").split():
        for s in stems(tok):
            if s not in terms:
                terms.append(s)
    return terms


_TRANSLIT = {
    "א": "a", "ב": "v", "ג": "g", "ד": "d", "ה": "h", "ו": "v", "ז": "z", "ח": "h", "ט": "t", "י": "i",
    "כ": "k", "ך": "k", "ל": "l", "מ": "m", "ם": "m", "נ": "n", "ן": "n", "ס": "s", "ע": "a", "פ": "p",
    "ף": "f", "צ": "ts", "ץ": "ts", "ק": "k", "ר": "r", "ש": "sh", "ת": "t",
}
_GERESH = {"ג'": "j", "ז'": "zh", "צ'": "ch", "ת'": "th", "ו'": "w"}


def transliterate(text: str) -> str:
    """Very rough Hebrew → Latin for fuzzy comparison (e.g. 'ג'רוויס' → 'jarvis')."""
    t = normalize(text)
    for k, v in _GERESH.items():
        t = t.replace(k, v)
    t = t.replace("וו", "v")
    out = "".join(_TRANSLIT.get(ch, ch) for ch in t)
    return out.replace("'", "")


def _vowel_free(s: str) -> str:
    return re.sub(r"[aeiouy]", "", s)


def levenshtein(a: str, b: str) -> int:
    if a == b:
        return 0
    if not a or not b:
        return len(a) or len(b)
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def similarity(a: str, b: str) -> float:
    """Similarity in 0..1 comparing normalised forms, transliterations and consonant skeletons."""
    na, nb = normalize(a, True).replace("'", ""), normalize(b, True).replace("'", "")
    if not na or not nb:
        return 0.0

    def ratio(x: str, y: str) -> float:
        return 1 - levenshtein(x, y) / max(len(x), len(y)) if x and y else 0.0

    ta, tb = transliterate(a), transliterate(b)
    return max(ratio(na, nb), ratio(ta, tb), ratio(_vowel_free(ta), _vowel_free(tb)) * 0.95)


_NUMBERS = {
    "אחד": 1, "אחת": 1, "ראשון": 1, "הראשון": 1, "1": 1,
    "שתיים": 2, "שניים": 2, "שני": 2, "השני": 2, "שתי": 2, "2": 2,
    "שלוש": 3, "שלושה": 3, "שלישי": 3, "השלישי": 3, "3": 3,
    "ארבע": 4, "ארבעה": 4, "רביעי": 4, "הרביעי": 4, "4": 4,
}


def parse_small_number(word: str) -> int | None:
    w = normalize(word)
    if w in _NUMBERS:
        return _NUMBERS[w]
    return int(w) if w.isdigit() else None
