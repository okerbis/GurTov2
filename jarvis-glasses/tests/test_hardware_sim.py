"""Hardware simulation: HAL evidence model, name classification, mock glasses, LensMoo protocol port."""

from __future__ import annotations

import socket
import threading
import time

import pytest

from jarvis.errors import JarvisError
from jarvis.glasses import Evidence, Family, MockGlasses, classify_name, profile_for
from jarvis.glasses import lensmoo as lm
from jarvis.vision import ImagePipeline


# --- identification -----------------------------------------------------------------------

@pytest.mark.parametrize(
    "name,family",
    [
        ("XKOENPRO-12", Family.LENSMOO),
        ("LensMoo AI", Family.LENSMOO),
        ("XK ONE PRO", Family.TUNEBUDS),
        ("TuneBuds-Glass", Family.TUNEBUDS),
        ("XKONEPRO", Family.AMBIGUOUS_XK),
        ("XK-One", Family.AMBIGUOUS_XK),
        ("O_ABC123", Family.HEYCYAN),
        ("Galaxy Buds2", Family.UNKNOWN),
        ("", Family.UNKNOWN),
    ],
)
def test_classify_bluetooth_names(name, family):
    assert classify_name(name) is family


def test_no_capability_is_ever_marked_verified_before_validation():
    for fam in Family:
        for cap in profile_for(fam).values():
            assert cap.evidence is not Evidence.VERIFIED, (fam, cap.name)


def test_display_is_never_assumed():
    for fam in (Family.LENSMOO, Family.TUNEBUDS, Family.UNKNOWN):
        assert not profile_for(fam)["display"].usable


# --- mock glasses ----------------------------------------------------------------------------

async def test_mock_capture_and_color_pipeline_end_to_end():
    g = MockGlasses(scenes=["red_shirt"])
    info = await g.connect()
    assert info["model"] == "mock"
    photo = await g.capture_photo()
    res = ImagePipeline().colors(photo)
    assert res.center_name_he == "אדום"
    assert await g.battery() == 86


async def test_mock_requires_connection():
    g = MockGlasses()
    with pytest.raises(JarvisError) as ei:
        await g.capture_photo()
    assert ei.value.code == "HW_NOT_CONNECTED"


async def test_mock_fault_injection_and_events():
    g = MockGlasses()
    g.connect_failures = 1
    with pytest.raises(JarvisError):
        await g.connect()
    await g.connect()
    g.press_ai_button()
    g.drop_on_capture = True
    with pytest.raises(JarvisError):
        await g.capture_photo()
    assert not g.connected
    kinds = []
    async for ev in g.events():
        kinds.append(ev.kind)
        if ev.kind == "disconnected":
            break
    assert kinds == ["connected", "ai_button", "disconnected"]


async def test_mock_capture_failure_is_retryable():
    g = MockGlasses()
    await g.connect()
    g.fail_next_capture = True
    with pytest.raises(JarvisError) as ei:
        await g.capture_photo()
    assert ei.value.retryable
    assert await g.capture_photo()


# --- LensMoo protocol port: golden vectors from upstream PR #32 tests ------------------------------

def test_crc_golden():
    assert lm.crc16(b"123456789") == 0x29B1


def test_crypt_reference_vector():
    out = lm.crypt(0x1234, b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
    assert out.hex() == "297dd3b84ae60236e301e5adbf4fdbc8253a09ec9ea19e8204d446b8c7d697dcd061d4fd"


def test_crypt_is_self_inverse():
    data = bytes(range(64))
    assert lm.crypt(0xBEEF, lm.crypt(0xBEEF, data)) == data


def test_fragmented_and_coalesced_frames():
    frame = lm.node(3, 14, "1001", b"\x01\x02", 1, 0)
    for split in range(1, len(frame)):
        parser = lm.FrameParser()
        assert parser.feed(frame[:split]) == []
        frames = parser.feed(frame[split:] + frame)
        assert len(frames) == 2
        n = lm.nodes(frames[0])[0]
        assert (n.pkg, n.urn, n.data) == (14, "1001", b"\x01\x02")


def test_corrupt_and_unknown_frames_rejected():
    frame = bytearray(lm.envelope(0x30, 1, 1, b"\x01\x02"))
    frame[17] = 3
    with pytest.raises(lm.ProtocolError):
        lm.FrameParser().feed(bytes(frame))
    with pytest.raises(lm.ProtocolError):
        lm.FrameParser().feed(bytes(16))
    f = lm.node(1, 1, "1001", b"\x01", 1, 0)
    with pytest.raises(lm.ProtocolError):
        lm.nodes(f[:-1])


def test_handshake_verify_rejects_tampering():
    assert not lm.verify(bytes(63), bytes(64))
    req = bytes(range(64))
    resp = bytearray(lm.device_auth_response(req))
    assert lm.verify(req, bytes(resp))
    resp[20] ^= 1
    assert not lm.verify(req, bytes(resp))


def test_battery_validation():
    assert lm.battery_percent(0, bytes([0, 42])) == 42
    for fmt, data in ((2, bytes([0, 42])), (0, bytes([42])), (0, bytes([0, 255]))):
        with pytest.raises(lm.ProtocolError):
            lm.battery_percent(fmt, data)


def _pair():
    a, b = socket.socketpair()
    return a, b


def test_session_handshake_against_simulator():
    host, dev = _pair()
    device = lm.SimulatedLensMooDevice(dev, owner_id="owner-123", battery=64)
    events: list[str] = []
    session = lm.LensMooSession(host, on_event=lambda k, d: events.append(k), timeout_s=3)
    info = session.handshake("owner-123")
    assert info == {"model": "XKOENPRO-SIM", "firmware": "0.0.0", "battery": 64}
    assert device.seen_urns == ["0001", "0002", "7100", "102E", "7110", "1007", "1001", "1003", "5713"]
    device.press_ai_button()
    deadline = time.time() + 2
    while "ai_button" not in events and time.time() < deadline:
        time.sleep(0.01)
    assert "ai_button" in events
    assert session.battery() == 64
    session.close()
    dev.close()


def test_session_rejects_wrong_owner():
    host, dev = _pair()
    lm.SimulatedLensMooDevice(dev, owner_id="right")
    session = lm.LensMooSession(host, timeout_s=3)
    with pytest.raises(PermissionError):
        session.handshake("wrong")
    session.close()
    dev.close()


def test_session_reports_link_loss():
    host, dev = _pair()
    lm.SimulatedLensMooDevice(dev)
    lost = threading.Event()
    session = lm.LensMooSession(host, on_event=lambda k, d: lost.set() if k == "disconnected" else None,
                                timeout_s=1)
    session.handshake("owner-123")
    dev.shutdown(socket.SHUT_RDWR)
    dev.close()
    assert lost.wait(2)
    with pytest.raises(ConnectionError):
        session.battery()
