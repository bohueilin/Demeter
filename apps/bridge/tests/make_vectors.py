#!/usr/bin/python3
"""Writes fixtures/bridge-vectors.json: TEST-ONLY pairing files and envelopes signed by the
bridge's own code with the test-only keys in fixtures/. Both test_bridge.py and the Android
BridgeProtocolTest read it, so the two ends of the protocol are checked against the same bytes.
Never used at runtime. ECDSA signatures are randomised, so re-run only when the protocol changes:

    /usr/bin/python3 apps/bridge/tests/make_vectors.py
"""
import base64
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import demeter_bridge as bridge  # noqa: E402

FIXTURES = os.path.join(HERE, "fixtures")
KEY = os.path.join(FIXTURES, "test-only-bridge-key.pem")
STRANGER_KEY = os.path.join(FIXTURES, "test-only-stranger-key.pem")
OUT = os.path.join(FIXTURES, "bridge-vectors.json")

BRIDGE_ID = "b5c0d7a2-3f1e-4c9a-9e7b-1d2c3b4a5f60"
NAME = "Test Mac (test-only key)"
CREATED_AT = 1795900000
ISSUED_AT = 1795901100
SEQ = 412

CODEX_WEEKLY = {
    "provider": "OPENAI", "collector": "codex", "limit_id": "codex", "window_minutes": 10080,
    "used_percent": 16.0, "resets_at": 1795925248, "observed_at": 1795901073, "plan": "prolite",
    "feed": "codex-app-server", "feed_basis": "documented",
}
COLLECTORS = [
    {"id": "codex", "status": "ok", "detail": None},
    {"id": "claude", "status": "unavailable", "detail": bridge.NO_CLAUDE_REPORT},
]


def with_(window, **changes):
    copy = dict(window)
    copy.update(changes)
    return copy


MIXED_WINDOWS = [
    CODEX_WEEKLY,
    with_(CODEX_WEEKLY, collector="codex-rollout", window_minutes=300, used_percent=100.0,
          resets_at=1795910000, feed="codex-rollout", feed_basis="observed"),
    with_(CODEX_WEEKLY, provider="ANTHROPIC", collector="claude", limit_id="fable",
          window_minutes=None, used_percent=0.0, resets_at=None, plan=None,
          feed="claude-usage-report"),
    with_(CODEX_WEEKLY, provider="MISTRAL"),                       # unknown provider
    with_(CODEX_WEEKLY, limit_id="lots", used_percent="lots"),     # not a number
    with_(CODEX_WEEKLY, limit_id="over", used_percent=140.0),      # outside 0-100
    with_(CODEX_WEEKLY, limit_id="frac", window_minutes=10.5),     # not whole minutes
    {k: v for k, v in CODEX_WEEKLY.items() if k != "observed_at"},  # missing observed_at
    with_(CODEX_WEEKLY, used_percent=99.0),                        # duplicate window key
]
MIXED_COLLECTORS = COLLECTORS + [{"id": "codex-rollout", "detail": None}]  # no status


def payload(**changes):
    p = bridge.build_payload(BRIDGE_ID, SEQ, ISSUED_AT, [CODEX_WEEKLY], COLLECTORS)
    p.update(changes)
    return bridge.encode_payload(p)


def envelope(key, payload_bytes, key_id=None):
    """As bridges before the "pairing" member wrote it: phones must keep accepting that."""
    key_id = key_id or bridge.key_id_of(bridge.public_key_der(key))
    env = bridge.build_envelope(key, key_id, payload_bytes, None)
    del env["pairing"]
    return json.dumps(env, indent=2) + "\n"


def tampered(envelope_text):
    env = json.loads(envelope_text)
    body = base64.b64decode(env["payload"]).replace(b'"seq":412', b'"seq":413')
    env["payload"] = bridge.b64(body)
    return json.dumps(env, indent=2) + "\n"


def main():
    spki = bridge.public_key_der(KEY)
    key_id = bridge.key_id_of(spki)
    stranger_spki = bridge.public_key_der(STRANGER_KEY)
    pairing = bridge.build_pairing(BRIDGE_ID, NAME, spki, CREATED_AT)
    valid = envelope(KEY, payload())
    vectors = {
        "note": "TEST-ONLY. Made by make_vectors.py with the test-only keys in this folder; "
                "never used at runtime.",
        "paired": {"bridge_id": BRIDGE_ID, "name": NAME, "public_key": pairing["public_key"],
                   "key_id": key_id, "fingerprint": bridge.fingerprint(key_id),
                   "created_at": CREATED_AT},
        "stranger": {"public_key": bridge.b64(stranger_spki),
                     "key_id": bridge.key_id_of(stranger_spki)},
        "issued_at": ISSUED_AT,
        "seq": SEQ,
        "pairing": json.dumps(pairing, indent=2) + "\n",
        "pairing_key_id_mismatch": json.dumps(
            dict(pairing, key_id=bridge.key_id_of(stranger_spki)), indent=2) + "\n",
        "envelopes": {
            "valid": valid,
            "with_pairing": json.dumps(dict(json.loads(valid), pairing=pairing), indent=2) + "\n",
            "tampered": tampered(valid),
            "wrong_key": envelope(STRANGER_KEY, payload(), key_id=key_id),
            "unknown_key": envelope(STRANGER_KEY, payload()),
            "bridge_mismatch": envelope(KEY, payload(
                bridge_id="00000000-0000-4000-8000-000000000000")),
            "future": envelope(KEY, payload(issued_at=ISSUED_AT + 25 * 3600)),
            "version_2": envelope(KEY, payload(v=2)),
            "mixed_windows": envelope(KEY, payload(windows=MIXED_WINDOWS,
                                                   collectors=MIXED_COLLECTORS)),
            "no_windows": envelope(KEY, payload(windows=[], collectors=[
                {"id": "codex", "status": "error",
                 "detail": "Codex app-server did not answer within 20 seconds."}])),
        },
    }
    bridge.write_json(OUT, vectors)
    print(f"wrote {OUT}")


if __name__ == "__main__":
    main()
