from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any


@dataclass
class ChatMessage:
    role: str  # "system" | "user" | "assistant"
    content: str


@dataclass
class ChatRequest:
    task: str  # "chat" | "vision" | ...
    messages: list[ChatMessage]
    images: list[bytes] = field(default_factory=list)  # JPEG/PNG bytes
    system: str = ""
    max_tokens: int = 512
    temperature: float = 0.4
    # True when the request carries personal data (photos, memory excerpts).
    # Cloud providers refuse such requests unless explicitly allowed.
    personal_data: bool = False

    @property
    def needs_vision(self) -> bool:
        return bool(self.images)


@dataclass
class ChatResponse:
    text: str
    provider: str
    model: str
    cost_usd: float = 0.0
    latency_s: float = 0.0
    attempts: list[dict[str, Any]] = field(default_factory=list)
