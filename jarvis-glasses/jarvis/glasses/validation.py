"""Hardware validation suite for the glasses (see HARDWARE_VALIDATION.md).

The Android app runs the checks on the real glasses and sends a report (command ``hardware.report``).
Only a passed check promotes a capability to ``VERIFIED``; an explicit "absent" result marks it
``UNSUPPORTED``. Everything else keeps its documented/untested evidence. Nothing here talks to the
hardware or modifies firmware.
"""

from __future__ import annotations

import json
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .hal import Capability, Evidence, Family, profile_for

STATUSES = ("pass", "fail", "skip", "absent")


@dataclass(frozen=True)
class Check:
    id: str
    capability: str | None  # capability promoted on pass (None = informational)
    kind: str  # "auto" | "user"
    title_he: str
    how: str


CHECKS: list[Check] = [
    Check("identify", None, "auto", "זיהוי שם הבלוטות' ומשפחת המשקפיים",
          "Bonded device name → family (LENSMOO / TUNEBUDS / ...)."),
    Check("companion_app", None, "user", "איזו אפליקציה רשמית עובדת עם המשקפיים",
          "LensMoo, TuneBuds/AB Mate, HeyCyan or other. Decides the protocol family."),
    Check("connect", "device_info", "auto", "חיבור ולחיצת יד",
          "Open SPP, run the handshake with the owner ID, read model and firmware (URN 1001)."),
    Check("battery", "battery", "auto", "קריאת סוללה", "URN 1003; value must be 0..100 and match the official app."),
    Check("photo_capture", "photo_capture", "auto", "צילום והורדת תמונה",
          "57B0 shoot, media download; JPEG must decode; resolution recorded."),
    Check("media_download", "media_download", "auto", "הורדת מדיה", "Passes together with photo_capture."),
    Check("ai_button", "physical_ai_button", "user", "כפתור ה-AI הפיזי",
          "Press the AI button within 20 s; a C001 event must arrive."),
    Check("hfp_microphone", "hfp_microphone", "user", "מיקרופון המשקפיים",
          "Route audio to the glasses (experimental toggle) and confirm the recogniser hears you."),
    Check("hfp_speaker", "hfp_speaker", "user", "רמקול המשקפיים", "Confirm a spoken test sentence is heard in the glasses."),
    Check("display", "display", "user", "תצוגה במשקפיים",
          "Is there any visible display? 'absent' records that there is none. Never assumed."),
    Check("reconnect", None, "user", "התחברות מחדש",
          "Turn the glasses off and on; the app must reconnect by itself within 60 s."),
]
CHECK_IDS = {c.id for c in CHECKS}


class ReportError(ValueError):
    pass


def validate_report(report: dict[str, Any]) -> dict[str, Any]:
    if not isinstance(report, dict) or report.get("schema") != 1:
        raise ReportError("unsupported report schema")
    family = str(report.get("family", "UNKNOWN"))
    if family not in Family.__members__:
        raise ReportError(f"unknown family {family!r}")
    results = report.get("results")
    if not isinstance(results, list) or not results:
        raise ReportError("report has no results")
    clean = []
    for r in results:
        if not isinstance(r, dict) or r.get("check") not in CHECK_IDS or r.get("status") not in STATUSES:
            raise ReportError(f"bad result entry {r!r}")
        clean.append({"check": r["check"], "status": r["status"], "detail": str(r.get("detail", ""))[:500],
                      "measured": r.get("measured") if isinstance(r.get("measured"), dict) else {}})
    out = {k: str(report.get(k, ""))[:120] for k in ("device_name", "model", "firmware", "phone_model",
                                                     "android_version", "companion_app")}
    return {"schema": 1, "family": family, **out, "results": clean,
            "created_at": float(report.get("created_at") or time.time())}


def apply_report(report: dict[str, Any]) -> dict[str, Capability]:
    """Capability table after a validated report: pass → VERIFIED, absent → UNSUPPORTED."""
    report = validate_report(report)
    caps = profile_for(Family[report["family"]])
    if report["family"] == Family.MOCK.name:
        return caps  # a simulated run proves the flow, not the hardware
    by_check = {c.id: c for c in CHECKS}
    for r in report["results"]:
        cap = by_check[r["check"]].capability
        if not cap or cap not in caps:
            continue
        old = caps[cap]
        if r["status"] == "pass":
            caps[cap] = Capability(cap, Evidence.VERIFIED, f"hardware report {report['device_name']} fw {report['firmware']}",
                                   r["detail"] or old.notes)
        elif r["status"] == "absent":
            caps[cap] = Capability(cap, Evidence.UNSUPPORTED, "hardware report", r["detail"] or "absent on this unit")
        elif r["status"] == "fail":
            caps[cap] = Capability(cap, old.evidence, old.source, f"FAILED on device: {r['detail']}".strip())
    return caps


def save_report(report: dict[str, Any], folder: Path) -> Path:
    report = validate_report(report)
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / time.strftime("hardware-%Y%m%d-%H%M%S.json", time.localtime(report["created_at"]))
    path.write_text(json.dumps(report, ensure_ascii=False, indent=1), encoding="utf-8")
    return path


def latest_report(folder: Path) -> dict[str, Any] | None:
    files = sorted(folder.glob("hardware-*.json")) if folder.exists() else []
    return json.loads(files[-1].read_text(encoding="utf-8")) if files else None


def summary_he(report: dict[str, Any]) -> str:
    report = validate_report(report)
    passed = sum(r["status"] == "pass" for r in report["results"])
    failed = [r["check"] for r in report["results"] if r["status"] == "fail"]
    text = f"בדיקת החומרה נשמרה: {passed} בדיקות עברו"
    if failed:
        titles = {c.id: c.title_he for c in CHECKS}
        text += ", נכשלו: " + ", ".join(titles[f] for f in failed)
    return text + "."


def summary_en(report: dict[str, Any]) -> str:
    report = validate_report(report)
    passed = sum(r["status"] == "pass" for r in report["results"])
    failed = [r["check"] for r in report["results"] if r["status"] == "fail"]
    text = f"Hardware check saved, sir: {passed} passed"
    if failed:
        text += "; failed: " + ", ".join(f.replace("_", " ") for f in failed)
    return text + "."


def render_markdown(report: dict[str, Any]) -> str:
    report = validate_report(report)
    caps = apply_report(report)
    lines = [f"Device: {report['device_name']} — family {report['family']}, model {report['model'] or '?'}, "
             f"firmware {report['firmware'] or '?'}; phone {report['phone_model']} (Android {report['android_version']})",
             "", "| Check | Result | Detail |", "|---|---|---|"]
    for r in report["results"]:
        lines.append(f"| {r['check']} | {r['status']} | {r['detail'].replace('|', '/')} |")
    lines += ["", "| Capability | Evidence |", "|---|---|"]
    lines += [f"| {c.name} | {c.evidence.value} |" for c in caps.values()]
    return "\n".join(lines)
