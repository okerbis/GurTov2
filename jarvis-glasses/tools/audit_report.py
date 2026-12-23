"""Summarise a Windows audit (tools/windows_audit.ps1) and recommend local models and next steps.

    python tools/audit_report.py tools/audit-20261221-120000.json [--json]

Recommendations are conservative starting points; confirm with ``jarvis status`` and real latency.
Model sizes are approximate Q4 download sizes from the Ollama library and change over time.
"""

from __future__ import annotations

import glob
import json
import re
import sys
from dataclasses import asdict, dataclass, field
from pathlib import Path


@dataclass
class Recommendation:
    tier: str
    chat_model: str
    vision_model: str
    stt: str
    notes: list[str] = field(default_factory=list)
    actions: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)


def _best_gpu(audit: dict) -> tuple[str, float]:
    best = ("", 0.0)
    for g in audit.get("gpus") or []:
        name, vram = str(g.get("name") or ""), float(g.get("vram_gb") or 0)
        if re.search(r"Microsoft Basic|Remote Display|Virtual|Parsec|Meta Virtual", name, re.I):
            continue
        if vram > best[1]:
            best = (name, vram)
    return best


def _is_dedicated(name: str) -> bool:
    return bool(re.search(r"NVIDIA|GeForce|RTX|GTX|Quadro|Radeon RX|Radeon Pro|Arc A|Arc B", name, re.I))


def _python_ok(audit: dict) -> bool:
    for key in ("python", "py_launcher"):
        tool = (audit.get("tools") or {}).get(key) or {}
        m = re.search(r"Python (\d+)\.(\d+)", str(tool.get("version", "")))
        if m and (int(m.group(1)), int(m.group(2))) >= (3, 11):
            return True
    return False


def recommend(audit: dict) -> Recommendation:
    ram = float(audit.get("ram_gb") or 0)
    gpu, vram = _best_gpu(audit)
    nvidia = "nvidia" in gpu.lower() or "geforce" in gpu.lower() or "rtx" in gpu.lower()
    dedicated = _is_dedicated(gpu)

    if dedicated and vram >= 20 and ram >= 32:
        rec = Recommendation("gpu-large", "gemma3:27b", "gemma3:27b",
                             "faster-whisper large-v3-turbo on GPU (benchmark the ivrit-ai Hebrew fine-tunes on Colab first)")
    elif dedicated and vram >= 11:
        rec = Recommendation("gpu-medium", "gemma3:12b", "gemma3:12b",
                             "faster-whisper large-v3-turbo on GPU (int8_float16)")
    elif dedicated and vram >= 6:
        rec = Recommendation("gpu-small", "gemma3:4b", "gemma3:4b", "faster-whisper small or turbo (int8) on GPU")
    elif ram >= 16:
        rec = Recommendation("cpu-16gb", "gemma3:4b", "gemma3:4b",
                             "phone recogniser (default); faster-whisper small int8 on CPU is optional")
        rec.notes.append("CPU-only inference: expect several seconds per answer; image description is slower.")
    elif ram >= 8:
        rec = Recommendation("cpu-8gb", "gemma3:1b", "none (local colour analysis only)",
                             "phone recogniser (default)")
        rec.notes.append("gemma3:4b may fit but will compete with the desktop for memory; try it and watch latency.")
    else:
        rec = Recommendation("minimal", "none", "none (local colour analysis only)", "phone recogniser")
        rec.notes.append("No model recommended by the conservative memory threshold: colour, memory and desktop control still work locally.")

    rec.notes.append(f"Detected: RAM {ram:g} GB; GPU {gpu or 'none'}" + (f" ({vram:g} GB VRAM)" if vram else ""))
    if dedicated and not nvidia:
        rec.notes.append("Non-NVIDIA GPU: Ollama acceleration depends on driver support; verify with `ollama ps`.")
    rec.notes.append("Colour identification and clothing matching never need a model: they run locally and deterministically.")

    tools = audit.get("tools") or {}
    if not _python_ok(audit):
        rec.actions.append("Install Python 3.11+ (python.org or `winget install Python.Python.3.12`), tick 'Add to PATH'.")
    if not tools.get("git"):
        rec.actions.append("Install Git (`winget install Git.Git`).")
    if rec.chat_model != "none" and not tools.get("ollama"):
        rec.actions.append("Install Ollama (free, local): `winget install Ollama.Ollama`.")
    models = {m.get("name", "") for m in audit.get("ollama_models") or []}
    for model in {rec.chat_model, rec.vision_model}:
        if ":" in model and model not in models and model.split(":")[0] + ":latest" not in models:
            rec.actions.append(f"Download the local model: `ollama pull {model}`.")
    if rec.chat_model != "none" and tools.get("ollama") and not audit.get("ollama_running"):
        rec.warnings.append("Ollama is installed but not running (start the Ollama app).")
    for m in models:
        if m.endswith("-cloud") or ":cloud" in m:
            rec.warnings.append(f"`{m}` is an Ollama *cloud* model; JARVIS blocks it (not local, may be metered).")
    if not tools.get("tailscale"):
        rec.actions.append("Optional for access outside home Wi-Fi: install Tailscale (free personal plan) and sign in on PC and phone.")

    voices = audit.get("sapi_voices") or []
    if not any(str(v.get("culture", "")).startswith("he") for v in voices):
        rec.warnings.append("No Hebrew SAPI voice on the PC: PC-side speech output will not be Hebrew. "
                            "The phone speaks by default, so this only matters for PC TTS.")
    bt = audit.get("bluetooth") or {}
    if not bt.get("radios"):
        rec.warnings.append("No Bluetooth radio detected on the PC (fine: the glasses connect to the phone).")
    if audit.get("port_8765_in_use"):
        rec.warnings.append("TCP port 8765 is already in use: set [server] port in jarvis.toml.")
    fw_public = [p for p in audit.get("network_profiles") or [] if str(p.get("category")).lower() == "public"]
    if fw_public:
        rec.warnings.append("Network profile is 'Public': Windows Firewall will block the phone. "
                            "Set your home network to 'Private' (Settings → Network → Wi-Fi → network properties).")
    free = [d for d in audit.get("disks") or [] if d.get("drive", "").upper().startswith("C")]
    if free and float(free[0].get("free_gb") or 0) < 15:
        rec.warnings.append("Less than 15 GB free on C: — local models need 1–17 GB each.")
    raw = " ".join(audit.get("wireless_display_raw") or [])
    if raw:
        rec.notes.append(f"Wireless display (Miracast) driver report: {raw}")
    folders = audit.get("jarvis_folders") or []
    if folders:
        count = 1 if isinstance(folders, str) else len(folders)
        rec.notes.append(f"JARVIS-named folders detected: {count}. Review paths in the private local report.")
    return rec


def render(audit: dict, rec: Recommendation) -> str:
    os_ = audit.get("os") or {}
    cpu = audit.get("cpu") or {}
    lines = [
        f"Windows: {os_.get('caption', '?')} {os_.get('display_version', '')} (build {os_.get('build', '?')})",
        f"CPU: {cpu.get('name', '?')} — {cpu.get('cores', '?')} cores / {cpu.get('threads', '?')} threads",
        f"Monitors: {len(audit.get('monitors') or [])}  " + ", ".join(
            f"{m.get('width')}x{m.get('height')}{' (primary)' if m.get('primary') else ''}" for m in audit.get("monitors") or []),
        "",
        f"Tier: {rec.tier}",
        f"  chat model:   {rec.chat_model}",
        f"  vision model: {rec.vision_model}",
        f"  speech-to-text: {rec.stt}",
        "",
    ]
    for title, items in (("Notes", rec.notes), ("Actions", rec.actions), ("Warnings", rec.warnings)):
        if items:
            lines.append(f"{title}:")
            lines += [f"  - {i}" for i in items]
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    paths = [a for a in argv if not a.startswith("--")]
    if not paths:
        print(__doc__)
        return 2
    try:
        candidates = [p for arg in paths for p in (
            [Path(arg)] if Path(arg).is_file() else map(Path, glob.glob(arg))
        ) if p.is_file()]
        if not candidates:
            print("No audit file found. Run tools/windows_audit.ps1 first.", file=sys.stderr)
            return 2
        latest = max(candidates, key=lambda p: (p.stat().st_mtime_ns, p.name))
        audit = json.loads(latest.read_text(encoding="utf-8-sig"))
        if not isinstance(audit, dict) or not audit.get("ram_gb") or not audit.get("os"):
            raise ValueError()
    except (OSError, ValueError):
        print("Invalid or incomplete audit. Run tools/windows_audit.ps1 again.", file=sys.stderr)
        return 2
    rec = recommend(audit)
    print(json.dumps(asdict(rec), ensure_ascii=False, indent=1) if "--json" in argv else render(audit, rec))
    return 0


if __name__ == "__main__":
    if sys.platform == "win32":
        sys.stdout.reconfigure(encoding="utf-8")  # type: ignore[attr-defined]
    raise SystemExit(main(sys.argv[1:]))
