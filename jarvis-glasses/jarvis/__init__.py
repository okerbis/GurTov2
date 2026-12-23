"""JARVIS Glasses V1 — desktop agent and shared core.

The package is organised by capability:

* ``jarvis.ai``        – provider router with strict zero-additional-cost enforcement
* ``jarvis.vision``    – colour identification, clothing matching, image pipeline
* ``jarvis.memory``    – local persistent personal and visual memory (SQLite)
* ``jarvis.voice``     – Hebrew-aware speech interfaces and wake-word detection
* ``jarvis.glasses``   – hardware abstraction layer, mock and LensMoo adapters
* ``jarvis.security``  – pairing, TLS pinning, device tokens, confirmation gates
* ``jarvis.desktop``   – Windows desktop control behind a platform abstraction
* ``jarvis.server``    – secure WebSocket/HTTP server used by the Android client
"""

__version__ = "0.1.0"
