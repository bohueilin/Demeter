"""Tests for demeter_bridge.py. Run from the repo root:

    /usr/bin/python3 -m unittest discover -s apps/bridge/tests -v

The live smoke test reads this Mac's real Codex limits: DEMETER_BRIDGE_LIVE=1.
"""
import base64
import contextlib
import errno
import io
import json
import os
import plistlib
import shutil
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from datetime import datetime, timezone
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import demeter_bridge as bridge  # noqa: E402

FIXTURES = os.path.join(HERE, "fixtures")
FAKE_CODEX = os.path.join(HERE, "fakes", "codex")
FAKE_ADB = os.path.join(HERE, "fakes", "adb")
FAKE_CLAUDE = os.path.join(HERE, "fakes", "claude")
TEST_KEY = os.path.join(FIXTURES, "test-only-bridge-key.pem")
STRANGER_KEY = os.path.join(FIXTURES, "test-only-stranger-key.pem")
with open(os.path.join(FIXTURES, "bridge-vectors.json")) as _f:
    VECTORS = json.load(_f)

# The account/rateLimits/read result read live on the owner's Mac (Codex CLI 0.142.5).
LIVE_RESULT = {
    "rateLimits": {"limitId": "codex", "limitName": None,
                   "primary": {"usedPercent": 16, "windowDurationMins": 10080,
                               "resetsAt": 1795925248},
                   "secondary": None, "planType": "prolite"},
    "rateLimitsByLimitId": {"codex": {"limitId": "codex", "limitName": None,
                                      "primary": {"usedPercent": 16, "windowDurationMins": 10080,
                                                  "resetsAt": 1795925248},
                                      "secondary": None, "planType": "prolite"}},
}
WINDOW_FIELDS = {"provider", "collector", "limit_id", "window_minutes", "used_percent",
                 "resets_at", "observed_at", "plan", "feed", "feed_basis"}
PHONE_FOLDER = ("sdcard", "Documents", "DemeterBridge")


def utc(text):
    return int(datetime.strptime(text, "%Y-%m-%dT%H:%M:%S").replace(tzinfo=timezone.utc)
               .timestamp())


def at(hour, minute=0):
    """A time on this Mac's clock, counted from one midnight."""
    return int(datetime(2026, 12, 28).timestamp()) + hour * 3600 + minute * 60


def openssl_verifies(spki_der, payload, sig, workdir):
    pem = "-----BEGIN PUBLIC KEY-----\n" + "\n".join(
        textwrap.wrap(base64.b64encode(spki_der).decode(), 64)) + "\n-----END PUBLIC KEY-----\n"
    files = {"pub.pem": pem.encode(), "payload.bin": payload, "sig.der": sig}
    for name, data in files.items():
        with open(os.path.join(workdir, name), "wb") as f:
            f.write(data)
    result = subprocess.run(
        [bridge.OPENSSL, "dgst", "-sha256", "-verify", os.path.join(workdir, "pub.pem"),
         "-signature", os.path.join(workdir, "sig.der"), os.path.join(workdir, "payload.bin")],
        capture_output=True)
    return result.returncode == 0 and b"Verified OK" in result.stdout


def decode(envelope):
    return base64.b64decode(envelope["payload"]), base64.b64decode(envelope["sig"])


class TempCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="demeter-bridge-test-")
        self.addCleanup(shutil.rmtree, self.tmp, True)

    def path(self, *parts):
        return os.path.join(self.tmp, *parts)

    def env(self, **values):
        patcher = mock.patch.dict(os.environ, values)
        patcher.start()
        self.addCleanup(patcher.stop)

    def sessions(self):
        """A copy of the rollout fixtures with deterministic modification times."""
        root = self.path("codex-home", "sessions")
        shutil.copytree(os.path.join(FIXTURES, "codex-sessions"), root)
        now = time.time()
        ages = {"rollout-2026-11-28T20-00-00-older.jsonl": 300,
                "rollout-2026-11-29T08-00-00-newest.jsonl": 100,
                "rollout-2026-11-29T08-30-00-no-reading.jsonl": 50,
                "rollout-2026-11-29T09-00-00-compressed.jsonl.zst": 0}
        for dirpath, _, names in os.walk(root):
            for name in names:
                os.utime(os.path.join(dirpath, name), (now - ages[name], now - ages[name]))
        return root


class NormaliseTests(unittest.TestCase):
    def test_live_shape_gives_one_weekly_window_and_skips_null_secondary(self):
        windows = bridge.codex_windows_from_rate_limits(LIVE_RESULT, 1795901073)
        self.assertEqual(windows, [{
            "provider": "OPENAI", "collector": "codex", "limit_id": "codex",
            "window_minutes": 10080, "used_percent": 16.0, "resets_at": 1795925248,
            "observed_at": 1795901073, "plan": "prolite", "feed": "codex-app-server",
            "feed_basis": "documented"}])

    def test_multi_bucket_is_classified_by_minutes_not_slot(self):
        result = {"rateLimitsByLimitId": {
            "codex": {"limitId": "codex", "planType": "pro",
                      "primary": {"usedPercent": 40, "windowDurationMins": 10080, "resetsAt": 1},
                      "secondary": {"usedPercent": 5, "windowDurationMins": 300, "resetsAt": 2}},
            "codex_other": {"primary": {"usedPercent": 1, "windowDurationMins": 10080,
                                        "resetsAt": 3}, "secondary": None}}}
        windows = bridge.codex_windows_from_rate_limits(result, 100)
        keys = [bridge.window_key(w) for w in windows]
        self.assertEqual(keys, ["OPENAI/codex/codex/10080", "OPENAI/codex/codex/300",
                                "OPENAI/codex/codex_other/10080"])
        self.assertEqual([w["used_percent"] for w in windows], [40.0, 5.0, 1.0])
        self.assertIsNone(windows[2]["plan"])

    def test_used_percent_is_clamped_to_0_100(self):
        result = {"rateLimits": {"limitId": "codex",
                                 "primary": {"usedPercent": 104.5, "windowDurationMins": 300,
                                             "resetsAt": 5},
                                 "secondary": {"usedPercent": -3, "windowDurationMins": 10080,
                                               "resetsAt": 6}}}
        windows = bridge.codex_windows_from_rate_limits(result, 100)
        self.assertEqual([w["used_percent"] for w in windows], [100.0, 0.0])

    def test_missing_reset_is_null_not_invented(self):
        result = {"rateLimits": {"primary": {"usedPercent": 30, "windowDurationMins": 300}}}
        [window] = bridge.codex_windows_from_rate_limits(result, 100)
        self.assertIsNone(window["resets_at"])
        self.assertEqual(window["limit_id"], "default")

    def test_window_with_nothing_known_is_dropped(self):
        result = {"rateLimits": {"primary": {"usedPercent": None, "windowDurationMins": 300,
                                             "resetsAt": None}}}
        self.assertEqual(bridge.codex_windows_from_rate_limits(result, 100), [])

    def test_falls_back_to_rate_limits_when_by_id_map_absent(self):
        result = {"rateLimits": LIVE_RESULT["rateLimits"], "rateLimitsByLimitId": None}
        self.assertEqual(len(bridge.codex_windows_from_rate_limits(result, 1)), 1)

    def test_epoch_units(self):
        self.assertEqual(bridge.epoch_seconds(1795925248), 1795925248)
        self.assertEqual(bridge.epoch_seconds(1795925248123), 1795925248)
        self.assertEqual(bridge.epoch_seconds("2026-11-29T08:40:41.292Z"),
                         utc("2026-11-29T08:40:41"))
        self.assertEqual(bridge.epoch_seconds("2026-12-01T10:59:00-08:00"),
                         utc("2026-12-01T18:59:00"))
        self.assertIsNone(bridge.epoch_seconds("2026-12-01T10:59:00"))  # no zone: ambiguous
        self.assertIsNone(bridge.epoch_seconds(True))
        self.assertIsNone(bridge.epoch_seconds(float("nan")))

    def test_impossible_reset_or_length_is_null_and_keeps_the_percent(self):
        # The phone drops a whole window whose resets_at is <= 0 or above 9e15 (or whose
        # window_minutes is above Int.MAX_VALUE), and status cannot print such a date; a bad
        # offset used to crash the run outright.
        for resets in ("0001-01-01T00:00:00Z", "1970-01-01T00:00:00Z", 10 ** 30,
                       "2026-12-01T10:00:00+99:00"):
            result = {"rateLimits": {"primary": {"usedPercent": 16, "windowDurationMins": 300,
                                                 "resetsAt": resets}}}
            [window] = bridge.codex_windows_from_rate_limits(result, 100)
            self.assertIsNone(window["resets_at"], resets)
            self.assertEqual(window["used_percent"], 16.0)
        for minutes in (1e300, 0.5):  # 0.5 used to truncate to 0, which the phone also drops
            result = {"rateLimits": {"primary": {"usedPercent": 16, "windowDurationMins": minutes}}}
            [window] = bridge.codex_windows_from_rate_limits(result, 100)
            self.assertIsNone(window["window_minutes"], minutes)

    def test_rollout_collector_shares_the_codex_window_key(self):
        window = bridge.make_window("OPENAI", "codex-rollout", "codex", 10080, 1, 2, 3, None,
                                    "codex-rollout", "observed")
        self.assertEqual(bridge.window_key(window), "OPENAI/codex/codex/10080")


class RolloutTests(TempCase):
    def test_reads_last_reading_of_newest_log_that_has_one(self):
        windows = bridge.read_rollout(self.sessions())
        observed = utc("2026-11-29T08:40:41")
        self.assertEqual(windows, [
            {"provider": "OPENAI", "collector": "codex-rollout", "limit_id": "codex",
             "window_minutes": 300, "used_percent": 100.0, "resets_at": 1796451000,
             "observed_at": observed, "plan": "prolite", "feed": "codex-rollout",
             "feed_basis": "observed"},
            {"provider": "OPENAI", "collector": "codex-rollout", "limit_id": "codex",
             "window_minutes": 10080, "used_percent": 15.0, "resets_at": 1796530056,
             "observed_at": observed, "plan": "prolite", "feed": "codex-rollout",
             "feed_basis": "observed"}])

    def test_compressed_logs_are_ignored(self):
        root = self.sessions()
        for dirpath, _, names in os.walk(root):
            for name in names:
                if name.endswith(".jsonl"):
                    os.remove(os.path.join(dirpath, name))
        self.assertEqual(bridge.read_rollout(root), [])


class CodexRpcTests(TempCase):
    def setUp(self):
        super().setUp()
        self.rpc_log = self.path("rpc.jsonl")
        self.env(FAKE_CODEX_LOG=self.rpc_log, FAKE_CODEX_RESULT=json.dumps(LIVE_RESULT),
                 FAKE_CODEX_MODE="ok")

    def test_handshake_then_read_without_params(self):
        result = bridge.codex_app_server_read(FAKE_CODEX)
        self.assertEqual(result, LIVE_RESULT)
        with open(self.rpc_log) as f:
            sent = [json.loads(line) for line in f]
        self.assertEqual([m.get("method") for m in sent],
                         ["initialize", "initialized", "account/rateLimits/read"])
        self.assertEqual(sent[0]["params"]["clientInfo"]["name"], "demeter-bridge")
        self.assertNotIn("id", sent[1])
        self.assertNotIn("params", sent[2])
        with open(self.rpc_log) as f:
            self.assertNotIn("supportsLunaReserve", f.read())

    def test_rpc_error_is_reported(self):
        self.env(FAKE_CODEX_MODE="error")
        with self.assertRaisesRegex(bridge.CollectorError, "code -32603"):
            bridge.codex_app_server_read(FAKE_CODEX)

    def test_silent_server_times_out(self):
        self.env(FAKE_CODEX_MODE="hang")
        started = time.monotonic()
        with self.assertRaisesRegex(bridge.CollectorError, "did not answer"):
            bridge.codex_app_server_read(FAKE_CODEX, timeout=1)
        self.assertLess(time.monotonic() - started, 5)

    def test_server_that_exits_is_reported(self):
        self.env(FAKE_CODEX_MODE="exit")
        with self.assertRaisesRegex(bridge.CollectorError, "exited"):
            bridge.codex_app_server_read(FAKE_CODEX)

    def test_collect_ok(self):
        windows, collectors = bridge.collect_codex({"codex_path": FAKE_CODEX}, self.path("none"))
        self.assertEqual(len(windows), 1)
        self.assertEqual(collectors, [{"id": "codex", "status": "ok", "detail": None}])

    def test_collect_falls_back_to_rollout_when_rpc_fails(self):
        self.env(FAKE_CODEX_MODE="error")
        windows, collectors = bridge.collect_codex({"codex_path": FAKE_CODEX}, self.sessions())
        self.assertEqual({w["feed"] for w in windows}, {"codex-rollout"})
        self.assertEqual([(c["id"], c["status"]) for c in collectors],
                         [("codex", "error"), ("codex-rollout", "ok")])

    def test_codex_that_cannot_start_puts_no_path_in_the_payload(self):
        # e.g. a codex script whose node interpreter moved away
        codex = self.path("bin", "codex")
        os.makedirs(os.path.dirname(codex))
        with open(codex, "w") as f:
            f.write("#!/nonexistent/node\n")
        os.chmod(codex, 0o755)
        windows, collectors = bridge.collect_codex({"codex_path": codex}, self.path("none"))
        self.assertEqual(windows, [])
        self.assertEqual(collectors[0], {"id": "codex", "status": "error",
                                         "detail": "Codex could not start: No such file or "
                                                   "directory."})
        text = json.dumps(collectors)
        self.assertNotIn(bridge.USER_HOME, text)
        self.assertNotIn(self.tmp, text)

    def test_a_read_with_no_windows_is_not_overridden_by_an_old_session_log(self):
        self.env(FAKE_CODEX_RESULT=json.dumps({"rateLimits": {
            "limitId": "codex", "primary": None, "secondary": None, "planType": "prolite"}}))
        windows, collectors = bridge.collect_codex({"codex_path": FAKE_CODEX}, self.sessions())
        self.assertEqual(windows, [])
        self.assertEqual(collectors, [{"id": "codex", "status": "unavailable",
                                       "detail": "Codex reported no usage limits for this login."}])

    def test_collect_without_codex_or_logs(self):
        with mock.patch.object(bridge, "find_tool", return_value=None):
            windows, collectors = bridge.collect_codex({}, self.path("none"))
        self.assertEqual(windows, [])
        self.assertEqual([(c["id"], c["status"]) for c in collectors],
                         [("codex", "unavailable"), ("codex-rollout", "unavailable")])


class ClaudeTests(TempCase):
    def read(self, name):
        with open(os.path.join(FIXTURES, name)) as f:
            return f.read()

    def test_usage_report_is_normalised(self):
        windows = bridge.claude_windows_from_stream(self.read("claude-usage-report.jsonl"), 7)
        self.assertEqual(
            [(w["limit_id"], w["window_minutes"], w["used_percent"], w["resets_at"])
             for w in windows],
            [("session", 300, 84.0, utc("2026-11-30T23:58:00")),
             ("weekly", 10080, 24.0, utc("2026-12-01T18:59:00")),
             ("fable", 10080, 0.0, None),
             ("mystery", None, 100.0, utc("2026-12-31T00:00:00"))])
        self.assertEqual({(w["provider"], w["collector"], w["feed"], w["feed_basis"])
                          for w in windows},
                         {("ANTHROPIC", "claude", "claude-usage-report", "documented")})

    def test_current_report_names_scoped_limits_and_keeps_their_length(self):
        # Read live on the owner's Mac, 2026-12-23 (Claude Code 2.1.354).
        limits = [{"kind": "weekly_all", "group": "weekly", "percent": 66,
                   "resets_at": "2026-12-29T18:00:00+00:00", "scope": None},
                  {"kind": "weekly_scoped", "group": "weekly", "percent": 100,
                   "resets_at": "2026-12-29T18:00:00+00:00",
                   "scope": {"model": {"display_name": "Fable"}, "surface": None}},
                  {"kind": "brand_new", "group": "session", "percent": 5, "resets_at": None,
                   "scope": None}]
        line = json.dumps({"type": "assistant", "usage_report": {"rate_limits": {"limits": limits}}})
        self.assertEqual(
            [(w["limit_id"], w["window_minutes"], w["used_percent"], w["resets_at"])
             for w in bridge.claude_windows_from_stream(line, 7)],
            [("all models", 10080, 66.0, utc("2026-12-29T18:00:00")),
             ("fable", 10080, 100.0, utc("2026-12-29T18:00:00")),
             ("brand_new", 300, 5.0, None)])

    def test_malformed_rate_limits_are_skipped_not_fatal(self):
        for line in ('{"usage_report":{"rate_limits":null}}',
                     '{"usage_report":{"rate_limits":[1,2]}}',
                     '{"usage_report":{"rate_limits":{"limits":null}}}',
                     '{"usage_report":null}', '{"usage_report":"none"}'):
            self.assertEqual(bridge.claude_windows_from_stream(line, 1), [], line)

    def test_no_report_is_unavailable_and_flags_are_exact(self):
        claude_log = self.path("claude.jsonl")
        self.env(FAKE_CLAUDE_LOG=claude_log,
                 FAKE_CLAUDE_OUTPUT=os.path.join(FIXTURES, "claude-usage-none.jsonl"))
        windows, status = bridge.run_claude({"claude_path": FAKE_CLAUDE}, self.tmp)
        self.assertEqual(windows, [])
        self.assertEqual(status, {"id": "claude", "status": "unavailable",
                                  "detail": "Claude Code returned no usage report for this login."})
        with open(claude_log) as f:
            self.assertEqual(json.loads(f.readline()),
                             ["-p", "/usage", "--output-format", "stream-json", "--verbose",
                              "--settings", '{"disableAllHooks":true}',
                              "--no-session-persistence", "--strict-mcp-config"])

    def test_resends_the_original_reading_until_the_next_ask(self):
        claude_log = self.path("claude.jsonl")
        self.env(FAKE_CLAUDE_LOG=claude_log,
                 FAKE_CLAUDE_OUTPUT=os.path.join(FIXTURES, "claude-usage-report.jsonl"))
        state, config = {}, {"claude_path": FAKE_CLAUDE}
        first, _ = bridge.collect_claude(config, state, self.tmp, at(11))
        again, status = bridge.collect_claude(config, state, self.tmp, at(16, 59))
        self.assertEqual(again, first)
        self.assertEqual(status, [{"id": "claude", "status": "ok", "detail": None}])
        bridge.collect_claude(config, state, self.tmp, at(17))
        with open(claude_log) as f:
            self.assertEqual(len(f.readlines()), 2)

    def test_each_tool_keeps_only_its_own_reading_for_later(self):
        self.env(FAKE_CODEX_LOG=self.path("rpc.jsonl"), FAKE_CODEX_RESULT=json.dumps(LIVE_RESULT),
                 FAKE_CLAUDE_LOG=self.path("claude.jsonl"),
                 FAKE_CLAUDE_OUTPUT=os.path.join(FIXTURES, "claude-usage-report.jsonl"))
        state = {}
        config = {"codex_path": FAKE_CODEX, "claude_path": FAKE_CLAUDE, "enable_claude": True}
        paths = mock.Mock(state_dir=self.tmp)
        first = bridge.collect_all(config, state, paths, self.path("none"))
        self.assertEqual({w["collector"] for w in state["codex_cache"]["windows"]}, {"codex"})
        self.assertEqual([c["id"] for c in state["codex_cache"]["health"]], ["codex"])
        self.assertEqual(bridge.collect_all(config, state, paths, self.path("none")), first)

    def test_an_older_log_does_not_replace_a_newer_reading(self):
        newer, older = [{"observed_at": 2000}], [{"observed_at": 1000}]
        failed = [{"id": "codex", "status": "error", "detail": None}]
        state = {"codex_cache": {"at": at(11), "windows": newer, "health": [{"status": "ok"}]}}
        windows, status = bridge.on_schedule("codex_cache", state, at(17), lambda: (older, failed))
        self.assertEqual((windows, status), (newer, failed))
        self.assertEqual(state["codex_cache"]["windows"], newer)

    def test_asked_at_5_11_17_and_23_and_an_hour_after_a_failure(self):
        def due(asked, now, status="ok"):
            return bridge.is_due({"at": asked, "health": [{"status": status}]}, now)
        day = [now for now in range(at(0), at(24), 900) if due(now - 900, now)]
        self.assertEqual(day, [at(5), at(11), at(17), at(23)])
        self.assertFalse(due(at(23), at(28, 59)))  # not again before 5 the next morning
        self.assertTrue(due(at(23), at(29)))
        self.assertTrue(due(at(4), at(9)))         # the Mac slept through 5 o'clock
        self.assertFalse(due(at(12), at(12, 54), "error"))
        self.assertTrue(due(at(12), at(12, 55), "error"))
        self.assertTrue(due(at(12), at(11, 59)))   # asked while the Mac's clock was ahead

    def test_a_last_known_report_is_not_dated_as_new(self):
        output = self.path("last-known.jsonl")
        with open(output, "w") as f:
            f.write(self.read("claude-usage-report.jsonl")
                    + json.dumps({"type": "result", "result": "Showing last-known usage"}))
        self.env(FAKE_CLAUDE_LOG=self.path("claude.jsonl"), FAKE_CLAUDE_OUTPUT=output)
        earlier = [{"resets_at": None, "observed_at": 1000}]
        state = {"claude_cache": {"at": 1000, "windows": earlier, "health": [{"status": "ok"}]}}
        windows, [status] = bridge.collect_claude({"claude_path": FAKE_CLAUDE}, state, self.tmp,
                                                  1000 + 8 * 3600)
        self.assertEqual((windows, status["status"]), (earlier, "error"))


class AntigravityTests(TempCase):
    NOW = utc("2026-12-23T16:51:47")

    def report(self, weekly_left, weekly_reset):
        def bucket(id, window, left, reset):
            return {"id": id, "window": window, "remaining_fraction": left, "reset_time": reset}
        return {"status": "SUCCESS", "command": {"name": "usage", "data": {"groups": [
            {"name": "Gemini Models", "buckets": [
                bucket("gemini-weekly", "weekly", weekly_left, weekly_reset),
                bucket("gemini-5h", "5h", 1, "2026-12-23T21:51:47Z")]},
            {"name": "Claude and GPT models", "buckets": [
                {"id": "3p-weekly", "window": "weekly", "remaining_fraction": 1}]}]}}}

    def fake(self, body, version="1.6.5"):
        path = self.path("agy")
        with open(path, "w") as f:
            f.write(f"#!/bin/sh\n[ \"$1\" = --version ] && echo {version} && exit\n"
                    f"echo \"$*\" >> '{self.path('runs')}'\n{body}\n")
        os.chmod(path, 0o755)
        return {"antigravity_path": path}

    def runs(self):
        with open(self.path("runs")) as f:
            return f.read().splitlines()

    def test_an_unused_window_has_no_reset_because_it_slides(self):
        windows = bridge.antigravity_windows(self.report(1, "2026-12-30T16:51:47Z"), self.NOW)
        self.assertEqual([(w["limit_id"], w["window_minutes"], w["used_percent"], w["resets_at"])
                          for w in windows], [("gemini", 10080, 0.0, None), ("gemini", 300, 0.0, None)])
        self.assertEqual({w["provider"] for w in windows}, {"GOOGLE"})

    def test_a_started_window_keeps_its_reset(self):
        windows = bridge.antigravity_windows(self.report(0.9378, "2026-12-27T10:00:00Z"), self.NOW)
        self.assertEqual((windows[0]["used_percent"], windows[0]["resets_at"]),
                         (6.22, utc("2026-12-27T10:00:00")))

    def test_malformed_reports_give_no_windows(self):
        for report in (None, [], {"data": None}, {"data": {"groups": [None, {"buckets": 3}]}},
                       {"data": {"groups": [{"buckets": [None, {"id": 4}]}]}}):
            self.assertEqual(bridge.antigravity_windows(report, 1), [], report)

    def test_signed_out_is_asked_only_once(self):
        config, state = self.fake("echo 'Authentication required. Please visit the URL'"), {}
        for hour in range(3):
            windows, status = bridge.collect_antigravity(config, state, self.tmp, 1000 + hour * 9 * 3600)
            self.assertEqual(windows, [])
            self.assertIn("signed out", status[0]["detail"])
        self.assertEqual(len(self.runs()), 1)

    def test_only_a_version_with_the_usage_command_is_given_it(self):
        old = "--print /usage --output-format json --print-timeout 40s"
        for version, args in (("1.5.21", old), ("1.5.22", "usage --json"), ("unknown", old)):
            bridge.run_antigravity(self.fake("", version), self.tmp)
            self.assertEqual(self.runs()[-1], args, version)

    def test_a_failed_ask_keeps_the_last_reading(self):
        earlier = [{"resets_at": None, "observed_at": 1000}]
        state = {"antigravity_cache": {"at": 1000, "windows": earlier, "health": [{"status": "ok"}]}}
        windows, [status] = bridge.collect_antigravity(self.fake("exit 1"), state, self.tmp,
                                                       1000 + 8 * 3600)
        self.assertEqual((windows, status["status"]), (earlier, "unavailable"))


class CryptoTests(TempCase):
    def test_key_id_and_fingerprint(self):
        spki = bridge.public_key_der(TEST_KEY)
        self.assertEqual(len(spki), 91)
        self.assertEqual(bridge.key_id_of(spki), VECTORS["paired"]["key_id"])
        self.assertRegex(bridge.fingerprint(bridge.key_id_of(spki)),
                         r"^([0-9A-F]{4} ){7}[0-9A-F]{4}$")
        self.assertEqual(bridge.fingerprint("7f3a91c20b4d88e15a2c9d03e6f71b28"),
                         "7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28")

    def test_envelope_round_trip_verifies_with_openssl(self):
        spki = bridge.public_key_der(TEST_KEY)
        payload = bridge.encode_payload(bridge.build_payload("b", 1, 2, [], []))
        envelope = bridge.build_envelope(TEST_KEY, bridge.key_id_of(spki), payload, {"key_id": "x"})
        self.assertEqual(set(envelope), {"format", "key_id", "payload", "sig", "pairing"})
        self.assertEqual(envelope["format"], "demeter.bridge/1")
        body, sig = decode(envelope)
        self.assertEqual(body, payload)
        # ASN.1 DER SEQUENCE { INTEGER r, INTEGER s }, not raw r||s. Its length varies with the
        # random nonce: 72 at most, shorter whenever r or s starts with a zero byte.
        self.assertEqual(sig[0], 0x30)
        self.assertEqual(sig[1], len(sig) - 2)
        self.assertEqual(sig[2], 0x02)
        r_len = sig[3]
        self.assertEqual(sig[4 + r_len], 0x02)
        self.assertEqual(6 + r_len + sig[5 + r_len], len(sig))
        self.assertLessEqual(len(sig), 72)
        self.assertTrue(openssl_verifies(spki, body, sig, self.tmp))
        self.assertFalse(openssl_verifies(spki, body.replace(b'"seq":1', b'"seq":9'), sig,
                                          self.tmp))

    def test_committed_vectors_are_consistent(self):
        paired = base64.b64decode(VECTORS["paired"]["public_key"])
        stranger = base64.b64decode(VECTORS["stranger"]["public_key"])
        self.assertEqual(paired, bridge.public_key_der(TEST_KEY))
        expect = {"valid": True, "with_pairing": True, "bridge_mismatch": True, "future": True, "version_2": True,
                  "mixed_windows": True, "no_windows": True, "tampered": False,
                  "wrong_key": False}
        for name, verifies in expect.items():
            envelope = json.loads(VECTORS["envelopes"][name])
            self.assertEqual(envelope["key_id"], VECTORS["paired"]["key_id"], name)
            self.assertEqual(openssl_verifies(paired, *decode(envelope), self.tmp), verifies, name)
        unknown = json.loads(VECTORS["envelopes"]["unknown_key"])
        self.assertEqual(unknown["key_id"], bridge.key_id_of(stranger))
        self.assertTrue(openssl_verifies(stranger, *decode(unknown), self.tmp))

    def test_generated_key_is_private_to_the_user(self):
        key = self.path("key.pem")
        bridge.generate_key(key)
        self.assertEqual(os.stat(key).st_mode & 0o777, 0o600)
        self.assertEqual(len(bridge.public_key_der(key)), 91)


class CarrierTests(TempCase):
    def setUp(self):
        super().setUp()
        self.adb_log = self.path("adb.jsonl")
        self.phone = self.path("phone")
        self.env(FAKE_ADB_LOG=self.adb_log, FAKE_ADB_ROOT=self.phone, FAKE_ADB_DEVICES="")
        self.file = self.path("demeter-bridge.json")
        with open(self.file, "w") as f:
            f.write("{}")

    def adb_calls(self):
        with open(self.adb_log) as f:
            return [json.loads(line) for line in f]

    def test_skips_when_no_device_is_connected(self):
        listing = subprocess.CompletedProcess(["adb", "devices"], 0,
                                              stdout="List of devices attached\n\n", stderr="")
        with mock.patch.object(bridge.subprocess, "run", return_value=listing) as run:
            result = bridge.deliver_adb({"adb_path": FAKE_ADB}, [("x.json", self.file)])
        self.assertEqual(result["status"], "skipped")
        self.assertEqual(result["detail"], "No phone is connected over adb.")
        run.assert_called_once()

    def test_device_choice(self):
        pick = bridge.pick_device
        self.assertEqual(pick([("A", "device")], None), ("A", None))
        self.assertEqual(pick([("A", "device"), ("emulator-5554", "device")], None), ("A", None))
        self.assertEqual(pick([("A", "device"), ("B", "device")], "B"), ("B", None))
        self.assertEqual(pick([("A", "device"), ("B", "device")], None)[0], None)
        self.assertIn("2 phones", pick([("A", "device"), ("B", "device")], None)[1])
        self.assertIn("not allowed USB debugging", pick([("A", "unauthorized")], None)[1])
        self.assertEqual(pick([("emulator-5554", "device")], "emulator-5554"),
                         ("emulator-5554", None))

    def test_configured_phone_is_never_swapped_for_another(self):
        pick = bridge.pick_device
        self.assertEqual(pick([("OTHER", "device")], "MYPIXEL"),
                         (None, "Phone MYPIXEL is not connected over adb."))
        self.assertEqual(pick([("OTHER", "device"), ("emulator-5554", "device")], "MYPIXEL")[0],
                         None)
        self.assertIn("not allowed USB debugging",
                      pick([("MYPIXEL", "unauthorized"), ("OTHER", "device")], "MYPIXEL")[1])

    WIFI = "adb-MYPIXEL-Ab12Cd._adb-tls-connect._tcp"

    def test_the_configured_phone_is_recognised_over_wifi(self):
        pick = bridge.pick_device
        self.assertEqual(pick([(self.WIFI, "device")], "MYPIXEL"), (self.WIFI, None))
        self.assertEqual(pick([(self.WIFI, "device"), ("MYPIXEL", "device")], "MYPIXEL"),
                         ("MYPIXEL", None))
        self.assertIsNone(pick([("adb-MYPIXEL2-x._adb-tls-connect._tcp", "device")], "MYPIXEL")[0])

    def test_wifi_delivery_checks_the_device_is_really_that_phone(self):
        self.env(FAKE_ADB_DEVICES=self.WIFI + ":device", FAKE_ADB_SERIALNO="MYPIXEL")
        config, files = {"adb_path": FAKE_ADB, "device": "MYPIXEL"}, [("x.json", self.file)]
        result = bridge.deliver_adb(config, files)
        self.assertEqual((result["status"], result["detail"]),
                         ("delivered", "Delivered to phone MYPIXEL over Wi-Fi."))
        self.env(FAKE_ADB_SERIALNO="IMPOSTOR")
        self.assertEqual(bridge.deliver_adb(config, files)["status"], "skipped")

    def test_a_phone_only_announced_on_the_network_is_connected(self):
        self.env(FAKE_ADB_MDNS="adb-OTHER-x\t_adb-tls-connect._tcp\t10.0.0.8:4000\n"
                               "adb-MYPIXEL-Ab12Cd\t_adb-tls-connect._tcp\t10.0.0.9:41234",
                 FAKE_ADB_SERIALNO="MYPIXEL")
        result = bridge.deliver_adb({"adb_path": FAKE_ADB, "device": "MYPIXEL"},
                                    [("x.json", self.file)])
        self.assertEqual((result["status"], result["target"]), ("delivered", "10.0.0.9:41234"))
        self.assertIn(["connect", "10.0.0.9:41234"], self.adb_calls())

    def test_offline_phone_is_not_reported_as_absent(self):
        pick = bridge.pick_device
        self.assertEqual(pick([("MYPIXEL", "offline")], "MYPIXEL"),
                         (None, "Phone MYPIXEL is connected but adb reports it offline."))
        self.assertEqual(pick([("A", "offline"), ("emulator-5554", "offline")], None),
                         (None, "A phone is connected but adb reports it offline."))

    def test_configured_phone_absent_delivers_nothing(self):
        self.env(FAKE_ADB_DEVICES="OTHER:device")
        result = bridge.deliver_adb({"adb_path": FAKE_ADB, "device": "MYPIXEL"},
                                    [("demeter-bridge.json", self.file)])
        self.assertEqual(result["status"], "skipped")
        self.assertEqual(self.adb_calls(), [["devices"], ["mdns", "services"]])

    def test_push_to_tmp_then_rename(self):
        self.env(FAKE_ADB_DEVICES="4B11:device,emulator-5554:device")
        result = bridge.deliver_adb({"adb_path": FAKE_ADB},
                                    [("demeter-bridge.json", self.file)])
        self.assertEqual(result["status"], "delivered")
        final = "/sdcard/Documents/DemeterBridge/demeter-bridge.json"
        self.assertEqual(self.adb_calls(), [
            ["devices"],
            ["-s", "4B11", "shell", "mkdir", "-p", "/sdcard/Documents/DemeterBridge"],
            ["-s", "4B11", "push", self.file, final + ".tmp"],
            ["-s", "4B11", "shell", "mv", "-f", final + ".tmp", final]])
        self.assertTrue(os.path.isfile(os.path.join(self.phone, *PHONE_FOLDER,
                                                    "demeter-bridge.json")))

    def test_failed_push_is_reported_not_raised(self):
        self.env(FAKE_ADB_DEVICES="4B11:device", FAKE_ADB_FAIL_PUSH="1")
        result = bridge.deliver_adb({"adb_path": FAKE_ADB}, [("x.json", self.file)])
        self.assertEqual(result["status"], "failed")
        self.assertIn("couldn't create file", result["detail"])

    def test_folder_delivery_overwrites_the_same_file(self):
        folder = self.path("synced")
        os.mkdir(folder)
        target = os.path.join(folder, "demeter-bridge.json")
        with open(target, "w") as f:
            f.write("a longer file from the run before")
        inode = os.stat(target).st_ino
        result = bridge.deliver_folder(folder, [("demeter-bridge.json", self.file)])
        self.assertEqual(result["status"], "delivered")
        self.assertEqual(os.listdir(folder), ["demeter-bridge.json"])
        self.assertEqual(os.stat(target).st_ino, inode)
        with open(target) as f:
            self.assertEqual(f.read(), "{}")
        self.assertEqual(bridge.deliver_folder(self.path("missing"), [])["status"], "skipped")

    def test_a_folder_that_never_answers_does_not_stop_the_helper(self):
        folder = self.path("synced")
        os.mkdir(folder)
        os.mkfifo(os.path.join(folder, "demeter-bridge.json"))  # opening it waits for a reader
        with mock.patch.object(bridge, "FOLDER_TIMEOUT_S", 1):
            result = bridge.deliver_folder(folder, [("demeter-bridge.json", self.file)])
        self.assertEqual(result["status"], "failed")
        self.assertIn("choose Allow", result["detail"])

    def test_folder_and_phone_are_both_served_and_neither_stops_the_other(self):
        folder, files = self.path("synced"), [("demeter-bridge.json", self.file)]
        os.mkdir(folder)
        config = {"carrier": "adb", "adb_path": FAKE_ADB, "folder": folder}
        self.assertEqual(bridge.deliver(config, files)["status"], "partly delivered")  # no phone
        self.assertEqual(os.listdir(folder), ["demeter-bridge.json"])
        self.env(FAKE_ADB_DEVICES="4B11:device")
        self.assertEqual(bridge.deliver(config, files)["status"], "delivered")
        shutil.rmtree(self.phone)
        shutil.rmtree(folder)
        self.assertEqual(bridge.deliver(config, files)["status"], "partly delivered")
        self.assertTrue(os.path.exists(os.path.join(self.phone, *PHONE_FOLDER,
                                                    "demeter-bridge.json")))


class CommandTests(TempCase):
    """setup / run / status / pair / uninstall against fakes, never the real LaunchAgent."""

    def setUp(self):
        super().setUp()
        self.home = self.path("home")
        self.phone = self.path("phone")
        self.adb_log = self.path("adb.jsonl")
        self.env(FAKE_CODEX_RESULT=json.dumps(LIVE_RESULT), FAKE_CODEX_MODE="ok",
                 FAKE_CODEX_LOG=self.path("rpc.jsonl"), FAKE_ADB_LOG=self.adb_log,
                 FAKE_ADB_ROOT=self.phone, FAKE_ADB_DEVICES="",
                 CODEX_HOME=self.path("codex-home"))
        # `setup` looks for adb itself, and must never find the real one with a phone plugged in.
        sdk_adb = mock.patch.object(bridge, "SDK_ADB", FAKE_ADB)
        sdk_adb.start()
        self.addCleanup(sdk_adb.stop)
        agents = mock.patch.object(bridge, "LAUNCH_AGENTS_DIR", self.path("LaunchAgents"))
        agents.start()
        self.addCleanup(agents.stop)
        for name in ("ICLOUD_DRIVE", "CLOUD_STORAGE"):
            mock.patch.object(bridge, name, self.path(name)).start()
        self.launchctl = mock.patch.object(
            bridge, "_launchctl", return_value=subprocess.CompletedProcess([], 0, "", "")).start()
        self.addCleanup(mock.patch.stopall)

    def bridge(self, *args):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = bridge.main(list(args) + ["--home", self.home])
        return code, out.getvalue() + err.getvalue()

    def setup_bridge(self, *extra):
        code, out = self.bridge("setup", "--no-launchagent", "--name", "Test Mac", *extra)
        self.assertEqual(code, 0)
        paths = bridge.Paths(self.home)
        self.use_fakes(paths)
        return paths, out

    def use_fakes(self, paths, **more):
        config = bridge.read_json(paths.config)
        config.update(codex_path=FAKE_CODEX, adb_path=FAKE_ADB, **more)
        bridge.write_json(paths.config, config)

    def phone_file(self, name):
        with open(os.path.join(self.phone, *PHONE_FOLDER, name)) as f:
            return json.load(f)

    def delivered_payload(self, folder):
        with open(os.path.join(folder, "demeter-bridge.json")) as f:
            return json.loads(decode(json.load(f))[0])

    def test_setup_icloud_writes_one_file_that_can_also_pair(self):
        code, out = self.bridge("setup", "--no-launchagent", "--icloud")
        self.assertEqual(code, 1)
        self.assertIn("iCloud Drive is off", out)
        os.mkdir(bridge.ICLOUD_DRIVE)
        paths, out = self.setup_bridge("--icloud")
        self.assertIn("Automatic updates", out)
        self.assertNotIn("USB", out)
        self.assertEqual(self.bridge("run")[0], 0)
        folder = os.path.join(bridge.ICLOUD_DRIVE, "Demeter")
        with open(os.path.join(folder, "demeter-bridge.json")) as f:
            envelope = json.load(f)
        self.assertEqual(envelope["pairing"],
                         bridge.read_json(os.path.join(folder, "demeter-bridge-pairing.json")))
        self.assertEqual(envelope["pairing"]["key_id"], envelope["key_id"])
        self.assertFalse(os.path.exists(self.adb_log))  # adb was never started

    def test_plain_setup_keeps_the_earlier_choices(self):
        options = ("--folder", self.path("synced"), "--enable-claude", "--enable-antigravity")
        paths, _ = self.setup_bridge(*options)
        before = bridge.read_json(paths.config)
        self.assertEqual((before["carrier"], before["enable_claude"]), ("folder", True))
        self.setup_bridge()
        self.assertEqual(bridge.read_json(paths.config), before)

    def test_google_drive_folder_is_found_or_asked_for(self):
        def drive(account, *names):
            for name in names:
                os.makedirs(os.path.join(bridge.CLOUD_STORAGE, "GoogleDrive-" + account, name))

        def refuses():
            code, out = self.bridge("setup", "--no-launchagent", "--google-drive")
            self.assertEqual(code, 1)
            self.assertIn("--folder", out)

        refuses()  # Google Drive is not there
        drive("a@example.com", ".hidden", "Shared drives", "Meine Ablage")
        self.assertEqual(os.path.basename(bridge.google_drive_root()), "Meine Ablage")
        drive("a@example.com", "Another")
        refuses()  # two candidates
        drive("a@example.com", "My Drive")
        self.setup_bridge("--google-drive")
        self.assertTrue(os.path.isdir(os.path.join(
            bridge.CLOUD_STORAGE, "GoogleDrive-a@example.com", "My Drive", "Demeter")))
        drive("b@example.com", "My Drive")
        refuses()  # two accounts

    def test_the_phone_still_gets_its_pairing_file_when_only_the_folder_was_reached(self):
        folder = self.path("synced")
        paths, _ = self.setup_bridge("--folder", folder, "--carrier", "adb")
        self.assertEqual(self.bridge("run")[0], 0)
        self.assertEqual(self.delivered_payload(folder)["seq"], 1)
        self.assertFalse(bridge.read_json(paths.state)["pairing_delivered"])
        self.env(FAKE_ADB_DEVICES="4B11:device")
        self.assertEqual(self.bridge("run")[0], 0)
        self.assertEqual(self.phone_file("demeter-bridge-pairing.json")["name"], "Test Mac")
        self.assertTrue(bridge.read_json(paths.state)["pairing_delivered"])
        self.assertIn(f"{folder} and the one connected phone", self.bridge("status")[1])

    def assert_a_run_meanwhile_never_reuses_a_seq(self, target, *command):
        """A scheduled run fires while `command` is inside bridge.<target>."""
        folder = self.path("synced")
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", folder)
        self.assertEqual(self.bridge("run")[0], 0)
        real, fired = getattr(bridge, target), []

        def scheduled_run_fires(*args, **kwargs):
            if not fired:
                fired.append(True)
                self.bridge("run")
            return real(*args, **kwargs)

        with mock.patch.object(bridge, target, side_effect=scheduled_run_fires):
            self.assertEqual(self.bridge(*command)[0], 0)
        self.assertEqual(fired, [True])
        self.use_fakes(paths)
        delivered = self.delivered_payload(folder)["seq"]
        self.assertEqual(self.bridge("run")[0], 0)
        self.assertGreater(self.delivered_payload(folder)["seq"], delivered)

    def test_pair_during_a_run_never_rolls_seq_back(self):
        self.assert_a_run_meanwhile_never_reuses_a_seq("deliver", "pair")

    def test_setup_during_a_run_never_rolls_seq_back(self):
        self.assert_a_run_meanwhile_never_reuses_a_seq(
            "generate_key", "setup", "--no-launchagent", "--rekey", "--carrier", "folder",
            "--folder", self.path("synced"))

    def test_setup_loads_the_launchagent_only_after_its_last_state_write(self):
        # RunAtLoad starts a run the moment the agent loads.
        paths = bridge.Paths(self.home)
        seen = []
        with mock.patch.object(bridge, "install_launchagent", side_effect=lambda p: seen.append(
                bridge.read_json(p.state).get("pairing_delivered"))):
            code, _ = self.bridge("setup", "--name", "Test Mac", "--carrier", "folder",
                                  "--folder", self.path("synced"))
        self.assertEqual(code, 0)
        self.assertEqual(seen, [True])
        self.assertTrue(bridge.read_json(paths.state)["pairing_delivered"])

    def test_a_malformed_claude_report_does_not_lose_the_codex_window(self):
        output = self.path("claude-null.jsonl")
        with open(output, "w") as f:
            f.write('{"type":"result","usage_report":{"rate_limits":null}}\n')
        self.env(FAKE_CLAUDE_LOG=self.path("claude.jsonl"), FAKE_CLAUDE_OUTPUT=output)
        folder = self.path("synced")
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", folder, "--enable-claude")
        self.use_fakes(paths, claude_path=FAKE_CLAUDE)
        self.assertEqual(self.bridge("run")[0], 0)
        payload = self.delivered_payload(folder)
        self.assertEqual([bridge.window_key(w) for w in payload["windows"]],
                         ["OPENAI/codex/codex/10080"])
        self.assertIn({"id": "claude", "status": "unavailable", "detail": bridge.NO_CLAUDE_REPORT},
                      payload["collectors"])

    def test_setup_creates_key_state_and_pairing_and_prints_fingerprint(self):
        folder = self.path("synced")
        paths, out = self.setup_bridge("--carrier", "folder", "--folder", folder)
        self.assertEqual(os.stat(paths.key).st_mode & 0o777, 0o600)
        key_id = bridge.key_id_of(bridge.public_key_der(paths.key))
        self.assertIn(bridge.fingerprint(key_id), out)
        with open(os.path.join(folder, "demeter-bridge-pairing.json")) as f:
            pairing = json.load(f)
        self.assertEqual(set(pairing), {"format", "bridge_id", "name", "public_key", "key_id",
                                        "created_at"})
        self.assertEqual(pairing["format"], "demeter.bridge.pairing/1")
        self.assertEqual(pairing["name"], "Test Mac")
        self.assertEqual(pairing["key_id"], key_id)
        state = bridge.read_json(paths.state)
        self.assertEqual(pairing["bridge_id"], state["bridge_id"])
        self.assertTrue(state["pairing_delivered"])
        self.assertFalse(os.path.exists(paths.plist))
        self.launchctl.assert_not_called()

    def test_setup_keeps_the_key_unless_rekey(self):
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", self.path("f"))
        with open(paths.key, "rb") as f:
            first = f.read()
        bridge_id = bridge.read_json(paths.state)["bridge_id"]
        self.setup_bridge("--carrier", "folder", "--folder", self.path("f"))
        with open(paths.key, "rb") as f:
            self.assertEqual(f.read(), first)
        self.setup_bridge("--carrier", "folder", "--folder", self.path("f"), "--rekey")
        with open(paths.key, "rb") as f:
            self.assertNotEqual(f.read(), first)
        self.assertEqual(bridge.read_json(paths.state)["bridge_id"], bridge_id)

    def test_run_delivers_a_verifiable_snapshot_with_only_protocol_fields(self):
        folder = self.path("synced")
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", folder)
        self.assertEqual(self.bridge("run")[0], 0)
        with open(os.path.join(folder, "demeter-bridge.json")) as f:
            envelope = json.load(f)
        body, sig = decode(envelope)
        self.assertTrue(openssl_verifies(bridge.public_key_der(paths.key), body, sig, self.tmp))
        payload = json.loads(body)
        self.assertEqual(set(payload), {"v", "bridge_id", "seq", "issued_at", "windows",
                                        "collectors"})
        self.assertEqual(payload["v"], 1)
        for window in payload["windows"]:
            self.assertEqual(set(window), WINDOW_FIELDS)
        for collector in payload["collectors"]:
            self.assertEqual(set(collector), {"id", "status", "detail"})
        text = body.decode()
        for forbidden in (bridge.USER_HOME, self.tmp, "Test Mac", "@", "token"):
            self.assertNotIn(forbidden, text)
        self.assertEqual(payload["windows"][0]["used_percent"], 16.0)
        self.assertLessEqual(payload["windows"][0]["observed_at"], payload["issued_at"])

    def test_seq_is_persisted_and_strictly_increasing(self):
        folder = self.path("synced")
        self.setup_bridge("--carrier", "folder", "--folder", folder)
        seqs = []
        for _ in range(3):
            self.assertEqual(self.bridge("run")[0], 0)
            with open(os.path.join(folder, "demeter-bridge.json")) as f:
                seqs.append(json.loads(decode(json.load(f))[0])["seq"])
        self.assertEqual(seqs, [1, 2, 3])
        self.assertEqual(bridge.read_json(bridge.Paths(self.home).state)["seq"], 3)

    def test_a_cloud_folder_that_keeps_failing_is_reported_once_on_the_mac(self):
        folder = self.path("synced")
        self.setup_bridge("--carrier", "folder", "--folder", folder)
        real_open = os.open

        def refused(path, *args, **kwargs):
            if str(path).startswith(folder):
                raise PermissionError(errno.EPERM, "Operation not permitted")
            return real_open(path, *args, **kwargs)

        def misses(times):
            with mock.patch.object(bridge.os, "open", refused):
                for _ in range(times):
                    self.bridge("run")

        with mock.patch.object(bridge, "notify_mac") as notice:
            misses(1)
            self.assertEqual(notice.call_count, 0)
            misses(3)
            self.assertEqual(notice.call_count, 1)
            self.assertIn("Files & Folders",
                          bridge.read_json(bridge.Paths(self.home).state)["last_delivery"]["detail"])
            self.bridge("run")  # it works again, so the next bad spell is reported too
            misses(2)
            self.assertEqual(notice.call_count, 2)

    def test_unreachable_phone_exits_0_and_pairing_follows_on_next_reachable_run(self):
        paths, out = self.setup_bridge()
        self.assertIn("not delivered yet", out)
        self.assertEqual(self.bridge("run")[0], 0)
        state = bridge.read_json(paths.state)
        self.assertEqual(state["last_delivery"]["status"], "skipped")
        self.assertFalse(state["pairing_delivered"])
        with open(paths.log) as f:
            self.assertIn("skipped: No phone is connected over adb.", f.read())

        self.env(FAKE_ADB_DEVICES="4B11:device")
        self.assertEqual(self.bridge("run")[0], 0)
        self.assertEqual(self.phone_file("demeter-bridge-pairing.json")["bridge_id"],
                         state["bridge_id"])
        self.assertEqual(json.loads(decode(self.phone_file("demeter-bridge.json"))[0])["seq"], 2)
        self.assertTrue(bridge.read_json(paths.state)["pairing_delivered"])

        open(self.adb_log, "w").close()
        self.assertEqual(self.bridge("run")[0], 0)
        with open(self.adb_log) as f:
            self.assertNotIn("pairing", f.read())

    def test_run_before_setup_fails_clearly(self):
        code, out = self.bridge("run")
        self.assertEqual(code, 1)
        self.assertIn("not set up", out)

    def test_status_and_pair(self):
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", self.path("synced"))
        self.bridge("run")
        code, out = self.bridge("status")
        self.assertEqual(code, 0)
        key_id = bridge.key_id_of(bridge.public_key_der(paths.key))
        self.assertIn(bridge.fingerprint(key_id), out)
        self.assertIn("snapshot #1", out)
        self.assertIn("OPENAI codex weekly: 16% used", out)
        code, out = self.bridge("pair")
        self.assertEqual(code, 0)
        self.assertIn(bridge.fingerprint(key_id), out)

    def test_status_dates_each_reading_and_never_shows_a_finished_window_as_resetting(self):
        now = utc("2026-12-01T12:00:00")
        clock = lambda epoch: datetime.fromtimestamp(epoch).strftime("%a %d %b %H:%M")  # noqa: E731
        stale = bridge.make_window("OPENAI", "codex-rollout", "codex", 300, 80, now - 3600,
                                   now - 3 * 86400, None, "codex-rollout", "observed")
        text = bridge.describe_window(stale, now)
        self.assertNotIn("resets", text)
        self.assertIn(f"that window ended {clock(now - 3600)}", text)
        self.assertIn(f"read {clock(now - 3 * 86400)}", text)
        live = bridge.make_window("OPENAI", "codex", "codex", 300, 10, now + 3600, now, None,
                                  "codex-app-server", "documented")
        self.assertIn(f"resets {clock(now + 3600)}", bridge.describe_window(live, now))

    def test_launchagent_install_and_uninstall(self):
        paths, _ = self.setup_bridge("--carrier", "folder", "--folder", self.path("synced"))
        bridge.install_launchagent(paths)
        with open(paths.plist, "rb") as f:
            plist = plistlib.load(f)
        self.assertEqual(plist["Label"], "com.demeter.bridge")
        self.assertEqual(plist["ProgramArguments"],
                         [bridge.app_program(paths), "/usr/bin/python3", paths.installed_script, "run",
                          "--home", self.home])
        # The app really starts what it is given, and passes on whether that worked.
        for script, code in (("", 0), ("raise SystemExit(3)", 1)):
            done = subprocess.run([bridge.app_program(paths), sys.executable, "-c", script])
            self.assertEqual(done.returncode, code)
        self.assertTrue(plist["MaterializeDatalessFiles"])
        self.assertEqual(plist["StartCalendarInterval"],
                         [{"Minute": 0}, {"Minute": 15}, {"Minute": 30}, {"Minute": 45}])
        self.assertEqual(plist["StandardOutPath"], paths.log)
        self.assertEqual(plist["StandardErrorPath"], paths.log)
        with open(paths.installed_script) as copy, open(bridge.__file__) as source:
            self.assertEqual(copy.read(), source.read())
        self.launchctl.assert_any_call("bootstrap", f"gui/{os.getuid()}", paths.plist)

        code, out = self.bridge("uninstall")
        self.assertEqual(code, 0)
        self.assertFalse(os.path.exists(paths.plist))
        self.assertFalse(os.path.exists(paths.app))
        self.assertTrue(os.path.exists(paths.key))
        self.assertIn("Kept the signing key", out)
        self.bridge("uninstall", "--purge")
        self.assertFalse(os.path.exists(paths.state_dir))

    def test_uninstall_leaves_another_bridges_launchagent_alone(self):
        paths = bridge.Paths(self.home)
        os.makedirs(os.path.dirname(paths.plist))
        with open(paths.plist, "wb") as f:
            plistlib.dump({"Label": "com.demeter.bridge",
                           "ProgramArguments": ["/usr/bin/python3", "/elsewhere.py", "run"]}, f)
        self.bridge("uninstall")
        self.assertTrue(os.path.exists(paths.plist))

    def test_default_plist_runs_the_installed_copy(self):
        paths = bridge.Paths()
        plist = bridge.launchagent_plist(paths)
        self.assertEqual(plist["ProgramArguments"],
                         [bridge.app_program(paths), "/usr/bin/python3",
                          os.path.join(bridge.DEFAULT_STATE_DIR, "demeter_bridge.py"), "run"])
        self.assertTrue(plist["StandardOutPath"].endswith("Library/Logs/DemeterBridge/bridge.log"))


class LogTests(TempCase):
    def test_log_stays_under_one_megabyte(self):
        paths = bridge.Paths(self.path("home"))
        os.makedirs(paths.log_dir)
        with open(paths.log, "w") as f:
            f.write(("x" * 99 + "\n") * 11000)
        bridge.log(paths, "newest line")
        self.assertLess(os.path.getsize(paths.log), bridge.LOG_LIMIT_BYTES)
        with open(paths.log) as f:
            self.assertTrue(f.read().endswith("newest line\n"))


@unittest.skipUnless(os.environ.get("DEMETER_BRIDGE_LIVE") == "1",
                     "live smoke test; set DEMETER_BRIDGE_LIVE=1 to read this Mac's Codex limits")
class LiveSmokeTest(TempCase):
    def test_real_codex_app_server(self):
        codex = bridge.find_tool("codex")
        self.assertIsNotNone(codex, "codex CLI not found")
        windows = bridge.codex_windows_from_rate_limits(bridge.codex_app_server_read(codex),
                                                        int(time.time()))
        self.assertTrue(windows, "the app-server returned no windows")
        for window in windows:
            self.assertEqual(set(window), WINDOW_FIELDS)
            self.assertTrue(0.0 <= window["used_percent"] <= 100.0)
            print(f"\nlive: {bridge.window_key(window)} {window}")


if __name__ == "__main__":
    unittest.main()
