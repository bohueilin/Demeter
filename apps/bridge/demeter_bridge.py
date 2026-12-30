#!/usr/bin/python3
"""Demeter Bridge: reads AI usage limits on this Mac and hands a signed snapshot to the phone.

Implements docs/bridge-protocol.md (v1). Strictly read-only: it never reads auth.json, tokens,
cookies or the Keychain, and never sends a prompt. Python 3.9 standard library only; signing
uses /usr/bin/openssl (ECDSA P-256, SHA-256).
"""
import argparse
import base64
import contextlib
import errno
import fcntl
import glob
import hashlib
import json
import math
import os
import plistlib
import re
import select
import shutil
import signal
import subprocess
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone

PAIRING_FILE = "demeter-bridge-pairing.json"
SNAPSHOT_FILE = "demeter-bridge.json"
PAIRING_FORMAT = "demeter.bridge.pairing/1"
ENVELOPE_FORMAT = "demeter.bridge/1"
PHONE_DIR = "/sdcard/Documents/DemeterBridge"
LABEL = "com.demeter.bridge"
OPENSSL = "/usr/bin/openssl"
PYTHON = "/usr/bin/python3"

LOG_LIMIT_BYTES = 1024 * 1024
CODEX_TIMEOUT_S = 20
# Minutes, in case hiding the history (see run_claude) does not work on this Mac.
CLAUDE_TIMEOUT_S = 15 * 60
ANTIGRAVITY_TIMEOUT_S = 120
ASK_HOURS = (5, 11, 17, 23)  # when every tool is asked, by this Mac's clock
ASK_AGAIN_SOON_S = 55 * 60  # after a failure; under an hour, so that every fourth run asks
ADB_TIMEOUT_S = 60
ASK_TO_ALLOW = "macOS may be asking on the Mac's screen; choose Allow"
BLOCKED = "macOS blocks it; allow it in System Settings > Privacy & Security > Files & Folders"
FOLDER_TIMEOUT_S = 180  # long enough for someone at the Mac to answer a macOS permission question

USER_HOME = os.path.expanduser("~")
DEFAULT_STATE_DIR = os.path.join(USER_HOME, "Library", "Application Support", "DemeterBridge")
DEFAULT_LOG_DIR = os.path.join(USER_HOME, "Library", "Logs", "DemeterBridge")
LAUNCH_AGENTS_DIR = os.path.join(USER_HOME, "Library", "LaunchAgents")
ICLOUD_DRIVE = os.path.join(USER_HOME, "Library", "Mobile Documents", "com~apple~CloudDocs")
CLOUD_STORAGE = os.path.join(USER_HOME, "Library", "CloudStorage")
SDK_ADB = os.path.join(USER_HOME, "Library", "Android", "sdk", "platform-tools", "adb")
# launchd starts jobs with a bare PATH; these are where codex, claude and adb usually live.
TOOL_DIRS = [os.path.join(USER_HOME, ".local", "bin"), "/opt/homebrew/bin", "/usr/local/bin"]

CLAUDE_ARGS = ["-p", "/usage", "--output-format", "stream-json", "--verbose",
               "--settings", '{"disableAllHooks":true}', "--no-session-persistence",
               "--strict-mcp-config"]  # no MCP config given: starts none of the user's servers
SANDBOX = "/usr/bin/sandbox-exec"
HIDE_CLAUDE_HISTORY = ("(version 1)(allow default)(deny file-read* (subpath "
                       + json.dumps(os.path.join(USER_HOME, ".claude", "projects"), ensure_ascii=False) + "))")
# The report names a limit by `kind` and, in newer versions, its length by `group`.
CLAUDE_MINUTES = {"session": 300, "five_hour": 300, "weekly": 10080, "seven_day": 10080,
                  "weekly_all": 10080, "weekly_scoped": 10080}
ANTIGRAVITY_ARGS = ["usage", "--json"]
ANTIGRAVITY_USAGE_SINCE = (1, 5, 22)  # an older agy could take "usage" for a prompt
ANTIGRAVITY_OLD_ARGS = ["--print", "/usage", "--output-format", "json", "--print-timeout", "40s"]
ANTIGRAVITY_MINUTES = {"5h": 300, "weekly": 10080}
# An unused window's reset slides: it is always "one full window from now".
SLIDING_RESET_TOLERANCE_S = 300
ANTIGRAVITY_SIGNED_OUT = ("Antigravity is signed out. Run agy in Terminal to sign in, then run "
                          "the Mac helper's setup again.")
NO_CLAUDE_REPORT = "Claude Code returned no usage report for this login."
# Claude Code says "Showing last-known usage" when it could not refresh; nothing says how old it is.
LAST_KNOWN = re.compile(r"last[- ]known|cached (usage|quota|limits|reading)", re.IGNORECASE)


class BridgeError(Exception):
    """A problem the user can act on; reported in one line, never as a traceback."""


class CollectorError(Exception):
    pass


class Paths:
    def __init__(self, home=None):
        self.custom = home is not None
        self.state_dir = os.path.abspath(home) if home else DEFAULT_STATE_DIR
        self.log_dir = os.path.join(self.state_dir, "logs") if home else DEFAULT_LOG_DIR
        self.key = os.path.join(self.state_dir, "key.pem")
        self.config = os.path.join(self.state_dir, "config.json")
        self.state = os.path.join(self.state_dir, "state.json")
        self.outbox = os.path.join(self.state_dir, "outbox")
        self.lock = os.path.join(self.state_dir, "run.lock")
        self.installed_script = os.path.join(self.state_dir, "demeter_bridge.py")
        self.app = os.path.join(self.state_dir, "Demeter.app")
        self.log = os.path.join(self.log_dir, "bridge.log")
        self.plist = os.path.join(LAUNCH_AGENTS_DIR, LABEL + ".plist")


# ---------------------------------------------------------------- files and log

def read_json(path, default=None):
    try:
        with open(path) as f:
            return json.load(f)
    except FileNotFoundError:
        return default


def write_bytes_atomic(path, data):
    tmp = path + ".tmp"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, path)


def write_json(path, obj):
    write_bytes_atomic(path, (json.dumps(obj, indent=2) + "\n").encode("utf-8"))


def log(paths, message):
    os.makedirs(paths.log_dir, exist_ok=True)
    trim_log(paths.log)
    stamp = datetime.now().astimezone().strftime("%Y-%m-%d %H:%M:%S %z")
    with open(paths.log, "a") as f:
        f.write(f"{stamp} {message}\n")


def trim_log(path, limit=LOG_LIMIT_BYTES):
    """Keeps the newest half once the log reaches the limit. Trims in place because launchd
    holds the same file open for the job's stdout and stderr."""
    try:
        size = os.path.getsize(path)
    except OSError:
        return
    if size < limit:
        return
    with open(path, "r+b") as f:
        f.seek(size - limit // 2)
        tail = f.read()
        tail = tail[tail.find(b"\n") + 1:]
        f.seek(0)
        f.write(tail)
        f.truncate()


# ---------------------------------------------------------------- keys and signing

def openssl(args, data=None):
    result = subprocess.run([OPENSSL] + args, input=data, capture_output=True)
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip().splitlines()
        raise BridgeError(f"openssl {args[0]} failed: {detail[-1] if detail else result.returncode}")
    return result.stdout


def generate_key(path):
    pem = openssl(["ecparam", "-name", "prime256v1", "-genkey", "-noout"])
    tmp = path + ".tmp"
    if os.path.exists(tmp):
        os.remove(tmp)
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(pem)
    os.replace(tmp, path)


def public_key_der(key_path):
    return openssl(["ec", "-in", key_path, "-pubout", "-outform", "DER"])


def key_id_of(spki_der):
    return hashlib.sha256(spki_der).hexdigest()[:32]


def fingerprint(key_id):
    upper = key_id.upper()
    return " ".join(upper[i:i + 4] for i in range(0, len(upper), 4))


def sign(key_path, data):
    return openssl(["dgst", "-sha256", "-sign", key_path], data)


def b64(data):
    return base64.b64encode(data).decode("ascii")


# ---------------------------------------------------------------- protocol documents

def build_pairing(bridge_id, name, spki_der, created_at):
    return {
        "format": PAIRING_FORMAT,
        "bridge_id": bridge_id,
        "name": name,
        "public_key": b64(spki_der),
        "key_id": key_id_of(spki_der),
        "created_at": created_at,
    }


def build_payload(bridge_id, seq, issued_at, windows, collectors):
    return {
        "v": 1,
        "bridge_id": bridge_id,
        "seq": seq,
        "issued_at": issued_at,
        "windows": windows,
        "collectors": collectors,
    }


def encode_payload(payload):
    return json.dumps(payload, separators=(",", ":")).encode("utf-8")


def build_envelope(key_path, key_id, payload_bytes, pairing):
    """`pairing` is outside the signature: it only offers the key, so this one file can also pair a
    phone. Trust still comes from the person comparing the fingerprint."""
    return {
        "format": ENVELOPE_FORMAT,
        "key_id": key_id,
        "payload": b64(payload_bytes),
        "sig": b64(sign(key_path, payload_bytes)),
        "pairing": pairing,
    }


# ---------------------------------------------------------------- normalisation

def _is_number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def clamp_percent(value):
    if not _is_number(value):
        return None
    return float(min(100.0, max(0.0, value)))


# The phone drops a whole window whose time is <= 0 or whose length exceeds Int.MAX_VALUE, and
# status cannot print a date past the year 9999 (a day of margin for any local offset).
MAX_EPOCH_S = 253402214399
MAX_WINDOW_MINUTES = 2 ** 31 - 1


def _plausible_epoch(seconds):
    return seconds if 0 < seconds <= MAX_EPOCH_S else None


def parse_iso(text):
    """ISO 8601 with an explicit zone -> epoch seconds. A time with no zone is ambiguous: None."""
    m = re.match(r"^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})(\.\d+)?(Z|[+-]\d{2}:?\d{2})$",
                 text.strip())
    if not m:
        return None
    day, clock, _, zone = m.groups()
    try:
        moment = datetime.strptime(f"{day}T{clock}", "%Y-%m-%dT%H:%M:%S")
        if zone == "Z":
            tz = timezone.utc
        else:
            digits = zone[1:].replace(":", "")
            offset = timedelta(hours=int(digits[:2]), minutes=int(digits[2:]))
            tz = timezone(offset if zone[0] == "+" else -offset)
        return _plausible_epoch(int(moment.replace(tzinfo=tz).timestamp()))
    except (ValueError, OverflowError):  # e.g. an offset of 24 hours or more
        return None


def epoch_seconds(value):
    if isinstance(value, str):
        return parse_iso(value)
    if not _is_number(value) or value <= 0:
        return None
    if value > 1e11:  # milliseconds: 1e11 seconds is the year 5138
        value = value / 1000.0
    return _plausible_epoch(int(value))


def whole_minutes(value):
    if not _is_number(value) or not 1 <= value <= MAX_WINDOW_MINUTES:  # int(0.5) is 0: dropped
        return None
    return int(value)


def make_window(provider, collector, limit_id, minutes, used, resets, observed_at, plan, feed,
                basis):
    """One protocol window, or None when the vendor gave neither a percentage nor a reset."""
    window = {
        "provider": provider,
        "collector": collector,
        "limit_id": limit_id if isinstance(limit_id, str) and limit_id else "default",
        "window_minutes": whole_minutes(minutes),
        "used_percent": clamp_percent(used),
        "resets_at": epoch_seconds(resets),
        "observed_at": observed_at,
        "plan": plan if isinstance(plan, str) and plan else None,
        "feed": feed,
        "feed_basis": basis,
    }
    if window["used_percent"] is None and window["resets_at"] is None:
        return None
    return window


def window_key(window):
    family = "codex" if window["collector"] == "codex-rollout" else window["collector"]
    minutes = window["window_minutes"]
    return "/".join([window["provider"], family, window["limit_id"],
                     str(minutes) if minutes is not None else "none"])


def codex_windows_from_rate_limits(result, observed_at):
    """account/rateLimits/read result -> windows. Windows are classified by their length,
    never by slot: the vendor has moved windows between primary and secondary before."""
    if not isinstance(result, dict):
        return []
    buckets = result.get("rateLimitsByLimitId")
    if isinstance(buckets, dict) and buckets:
        pairs = list(buckets.items())
    elif isinstance(result.get("rateLimits"), dict):
        pairs = [(None, result["rateLimits"])]
    else:
        pairs = []
    windows = []
    for key, bucket in pairs:
        if not isinstance(bucket, dict):
            continue
        limit_id = bucket.get("limitId") or key
        for slot in ("primary", "secondary"):
            w = bucket.get(slot)
            if isinstance(w, dict):
                windows.append(make_window(
                    "OPENAI", "codex", limit_id, w.get("windowDurationMins"), w.get("usedPercent"),
                    w.get("resetsAt"), observed_at, bucket.get("planType"), "codex-app-server",
                    "documented"))
    return [w for w in windows if w]


def codex_windows_from_rollout(rate_limits, observed_at):
    windows = []
    for slot in ("primary", "secondary"):
        w = rate_limits.get(slot)
        if isinstance(w, dict):
            windows.append(make_window(
                "OPENAI", "codex-rollout", rate_limits.get("limit_id"), w.get("window_minutes"),
                w.get("used_percent"), w.get("resets_at"), observed_at,
                rate_limits.get("plan_type"), "codex-rollout", "observed"))
    return [w for w in windows if w]


def _find_key(obj, key):
    if isinstance(obj, dict):
        if key in obj:
            return obj[key]
        children = list(obj.values())
    elif isinstance(obj, list):
        children = obj
    else:
        return None
    for child in children:
        found = _find_key(child, key)
        if found is not None:
            return found
    return None


def claude_limit_id(kind, scope):
    """A stable name for one limit: the model or surface it is scoped to, else its kind."""
    if isinstance(scope, dict):
        for part in (scope.get("model"), scope.get("surface")):
            name = part.get("display_name") if isinstance(part, dict) else part
            if isinstance(name, str) and name.strip():
                # Part of the window key, whose fields are separated by "/".
                return name.strip().lower().replace("/", "-")
    if isinstance(scope, str) and scope:
        return scope
    return "all models" if kind == "weekly_all" else kind


def antigravity_windows(report, observed_at):
    """`agy -p /usage` -> the Gemini models' windows. This is Antigravity's own quota, not the
    Gemini app's. The Claude-and-GPT group is left out: it is not a Gemini limit."""
    data = _find_key(report, "data")
    groups = data.get("groups") if isinstance(data, dict) else None
    windows = []
    for group in groups if isinstance(groups, list) else []:
        buckets = group.get("buckets") if isinstance(group, dict) else None
        for bucket in buckets if isinstance(buckets, list) else []:
            if not isinstance(bucket, dict) or not str(bucket.get("id", "")).startswith("gemini"):
                continue
            left = bucket.get("remaining_fraction")
            used = round(100 * (1 - left), 2) if _is_number(left) else None
            minutes = ANTIGRAVITY_MINUTES.get(bucket.get("window"))
            resets = epoch_seconds(bucket.get("reset_time"))
            # Until first use there is no window to reset: "now + 7 days" moves with every read
            # and would be a countdown that never counts down.
            if used == 0 and resets and minutes and \
                    abs(resets - (observed_at + minutes * 60)) <= SLIDING_RESET_TOLERANCE_S:
                resets = None
            windows.append(make_window("GOOGLE", "antigravity", "gemini", minutes, used, resets,
                                       observed_at, None, "antigravity-usage", "documented"))
    return [w for w in windows if w]


def claude_windows_from_stream(text, observed_at):
    for line in text.splitlines():
        try:
            message = json.loads(line)
        except ValueError:
            continue
        report = _find_key(message, "usage_report")
        rate_limits = report.get("rate_limits") if isinstance(report, dict) else None
        limits = rate_limits.get("limits") if isinstance(rate_limits, dict) else None
        if not isinstance(limits, list):
            continue
        windows = []
        for limit in limits:
            if not isinstance(limit, dict) or not isinstance(limit.get("kind"), str):
                continue
            kind = limit["kind"]
            minutes = CLAUDE_MINUTES.get(kind)
            if minutes is None and isinstance(limit.get("group"), str):
                minutes = CLAUDE_MINUTES.get(limit["group"])
            windows.append(make_window(
                "ANTHROPIC", "claude", claude_limit_id(kind, limit.get("scope")), minutes,
                limit.get("percent"), limit.get("resets_at"), observed_at, None,
                "claude-usage-report", "documented"))
        return [w for w in windows if w]
    return []


# ---------------------------------------------------------------- collectors

def find_tool(name, configured=None, preferred=()):
    candidates = [configured] if configured else []
    candidates += list(preferred)
    on_path = shutil.which(name)
    if on_path:
        candidates.append(on_path)
    candidates += [os.path.join(d, name) for d in TOOL_DIRS]
    for path in candidates:
        if path and os.path.isfile(path) and os.access(path, os.X_OK):
            return path
    return None


def health(collector_id, status, detail=None):
    return {"id": collector_id, "status": status, "detail": detail}


def _read_line(fd, buf, deadline):
    while b"\n" not in buf:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise CollectorError(f"Codex app-server did not answer within {CODEX_TIMEOUT_S} seconds.")
        ready, _, _ = select.select([fd], [], [], remaining)
        if not ready:
            continue
        chunk = os.read(fd, 65536)
        if not chunk:
            raise CollectorError("Codex app-server exited before answering.")
        buf.extend(chunk)
    line, _, rest = bytes(buf).partition(b"\n")
    buf[:] = rest
    return line


def _await_response(fd, buf, msg_id, deadline):
    while True:
        try:
            message = json.loads(_read_line(fd, buf, deadline))
        except ValueError:
            continue
        if isinstance(message, dict) and message.get("id") == msg_id and "method" not in message:
            error = message.get("error")
            if error is not None:
                code = error.get("code") if isinstance(error, dict) else None
                raise CollectorError(f"Codex app-server refused the request (code {code}).")
            return message.get("result")


def codex_app_server_read(codex_path, timeout=CODEX_TIMEOUT_S):
    """initialize -> initialized -> account/rateLimits/read, over newline-delimited JSON-RPC."""
    proc = subprocess.Popen([codex_path, "-s", "read-only", "-a", "never", "app-server"],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, start_new_session=True)
    deadline = time.monotonic() + timeout
    buf = bytearray()
    fd = proc.stdout.fileno()

    def send(message):
        proc.stdin.write((json.dumps(message) + "\n").encode("utf-8"))
        proc.stdin.flush()

    try:
        send({"jsonrpc": "2.0", "id": 1, "method": "initialize",
              "params": {"clientInfo": {"name": "demeter-bridge", "version": "1"}}})
        _await_response(fd, buf, 1, deadline)
        send({"jsonrpc": "2.0", "method": "initialized"})
        # No "params" key: Codex CLI 0.142.5 rejects any params object with -32600.
        send({"jsonrpc": "2.0", "id": 2, "method": "account/rateLimits/read"})
        return _await_response(fd, buf, 2, deadline)
    except BrokenPipeError:
        raise CollectorError("Codex app-server exited before answering.")
    finally:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
        proc.wait()
        for stream in (proc.stdin, proc.stdout):
            try:
                stream.close()
            except OSError:
                pass


def _last_rate_limits(path):
    found = None
    with open(path, "rb") as f:
        for raw in f:
            if b'"token_count"' not in raw:
                continue
            try:
                line = json.loads(raw)
            except ValueError:
                continue
            payload = line.get("payload") if isinstance(line, dict) else None
            if not isinstance(payload, dict) or payload.get("type") != "token_count":
                continue
            rate_limits = payload.get("rate_limits")
            stamp = line.get("timestamp")
            observed = parse_iso(stamp) if isinstance(stamp, str) else None
            if isinstance(rate_limits, dict) and observed is not None:
                found = (rate_limits, observed)
    return found


def read_rollout(sessions_dir, max_files=10):
    """The last rate-limit reading Codex wrote into its newest session logs (only `token_count`
    lines are parsed). Compressed .jsonl.zst logs are ignored."""
    def mtime(path):
        try:
            return os.path.getmtime(path)
        except OSError:
            return 0

    paths = glob.glob(os.path.join(sessions_dir, "**", "rollout-*.jsonl"), recursive=True)
    for path in sorted(paths, key=mtime, reverse=True)[:max_files]:
        try:
            found = _last_rate_limits(path)
        except OSError:
            continue
        if found:
            windows = codex_windows_from_rollout(*found)
            if windows:
                return windows
    return []


def default_sessions_dir():
    return os.path.join(os.environ.get("CODEX_HOME") or os.path.join(USER_HOME, ".codex"),
                        "sessions")


def collect_codex(config, sessions_dir, timeout=CODEX_TIMEOUT_S):
    """The session-log fallback runs only when the app-server read fails: a successful read
    with no windows is fresher than any log and must not be overridden by one."""
    codex = find_tool("codex", config.get("codex_path"))
    if codex is None:
        failure = health("codex", "unavailable", "The Codex CLI is not installed on this Mac.")
    else:
        try:
            result = codex_app_server_read(codex, timeout)
        except CollectorError as e:
            failure = health("codex", "error", str(e))
        except OSError as e:  # str(e) would carry the codex path, and so the user's name
            failure = health("codex", "error",
                             f"Codex could not start: {e.strerror or 'unknown error'}.")
        else:
            windows = codex_windows_from_rate_limits(result, int(time.time()))
            if windows:
                return windows, [health("codex", "ok")]
            return [], [health("codex", "unavailable",
                               "Codex reported no usage limits for this login.")]
    windows = read_rollout(sessions_dir)
    if windows:
        fallback = health("codex-rollout", "ok",
                          "Read from Codex's newest session log because the app-server could "
                          "not be read.")
    else:
        fallback = health("codex-rollout", "unavailable",
                          "No Codex session log holds a rate-limit reading.")
    return windows, [failure, fallback]


def run_claude(config, cwd):
    claude = find_tool("claude", config.get("claude_path"))
    if claude is None:
        return [], health("claude", "unavailable", "Claude Code is not installed on this Mac.")
    command = [claude] + CLAUDE_ARGS
    if os.path.exists(SANDBOX):
        # /usage first reads a week of conversations, which took a heavy user minutes. The limits
        # do not need them, so they are hidden from this one command.
        command = [SANDBOX, "-p", HIDE_CLAUDE_HISTORY] + command
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL,
                                capture_output=True, timeout=CLAUDE_TIMEOUT_S, cwd=cwd)
    except subprocess.TimeoutExpired:
        return [], health("claude", "error",
                          f"Claude Code did not finish within {CLAUDE_TIMEOUT_S // 60} minutes.")
    except OSError as e:
        return [], health("claude", "error", f"Claude Code could not start: {e.strerror}.")
    text = result.stdout.decode("utf-8", "replace")
    if LAST_KNOWN.search(text):
        return [], health("claude", "error", "Claude Code had only an old usage report.")
    windows = claude_windows_from_stream(text, int(time.time()))
    if windows:
        return windows, health("claude", "ok")
    if result.returncode != 0:
        return [], health("claude", "error", f"Claude Code exited with status {result.returncode}.")
    return [], health("claude", "unavailable", NO_CLAUDE_REPORT)


def is_due(cache, now):
    """Once an hour in ASK_HOURS has come since the last ask, or an hour after an ask that failed."""
    asked = cache["at"]
    if asked > now:
        return True  # the Mac's clock was wrong then
    if cache["health"][0]["status"] != "ok" and now - asked >= ASK_AGAIN_SOON_S:
        return True
    this_hour = datetime.fromtimestamp(now).replace(minute=0, second=0, microsecond=0)
    hours = (this_hour - timedelta(hours=back) for back in range(24))
    return asked < next(hour for hour in hours if hour.hour in ASK_HOURS).timestamp()


def newest(windows):
    return max((w["observed_at"] for w in windows), default=0)


def on_schedule(name, state, now, ask):
    """In between, the last reading is sent again with its original observed_at."""
    cache = state.get(name)
    if cache and not is_due(cache, now):
        return cache["windows"], cache["health"]
    windows, status = ask()
    # A failed ask finds nothing, or only an older log; a phone may not have the last reading yet.
    if cache and newest(cache["windows"]) > newest(windows):
        windows = cache["windows"]
    state[name] = {"at": now, "windows": windows, "health": status}
    return windows, status


def collect_claude(config, state, cwd, now):
    def ask():
        windows, status = run_claude(config, cwd)
        return windows, [status]
    return on_schedule("claude_cache", state, now, ask)


def has_usage_command(agy):
    result = subprocess.run([agy, "--version"], stdin=subprocess.DEVNULL, capture_output=True,
                            timeout=ANTIGRAVITY_TIMEOUT_S)
    version = re.search(rb"(\d+)\.(\d+)\.(\d+)", result.stdout)
    return bool(version) and tuple(map(int, version.groups())) >= ANTIGRAVITY_USAGE_SINCE


def run_antigravity(config, cwd):
    """(windows, health, signed_out)"""
    def failed(status, detail, signed_out=False):
        return [], health("antigravity", status, detail), signed_out
    agy = find_tool("agy", config.get("antigravity_path"))
    if agy is None:
        return failed("unavailable", "The Antigravity CLI is not installed on this Mac.")
    try:
        args = ANTIGRAVITY_ARGS if has_usage_command(agy) else ANTIGRAVITY_OLD_ARGS
        # An empty PATH keeps a signed-out CLI from finding `open` and raising a browser tab.
        result = subprocess.run([agy] + args, stdin=subprocess.DEVNULL,
                                capture_output=True, timeout=ANTIGRAVITY_TIMEOUT_S, cwd=cwd,
                                env=dict(os.environ, PATH="/var/empty"))
    except subprocess.TimeoutExpired:
        return failed("error", f"Antigravity did not finish within {ANTIGRAVITY_TIMEOUT_S} seconds.")
    except OSError as e:
        return failed("error", f"Antigravity could not start: {e.strerror}.")
    text = result.stdout.decode("utf-8", "replace")
    everything = (text + result.stderr.decode("utf-8", "replace")).lower()
    if "authentication required" in everything or "authentication failed" in everything:
        return failed("unavailable", ANTIGRAVITY_SIGNED_OUT, True)
    if LAST_KNOWN.search(text):
        return failed("error", "Antigravity had only an old usage report.")
    try:
        report = json.loads(text)
    except ValueError:
        report = None
    windows = antigravity_windows(report, int(time.time()))
    if windows:
        return windows, health("antigravity", "ok"), False
    return failed("unavailable", "Antigravity returned no Gemini usage report.")


def collect_antigravity(config, state, cwd, now):
    """Once signed out it is not asked again until setup is re-run, so a background job never
    keeps starting Google sign-ins."""
    if state.get("antigravity_signed_out"):
        return [], [health("antigravity", "unavailable", ANTIGRAVITY_SIGNED_OUT)]

    def ask():
        windows, status, signed_out = run_antigravity(config, cwd)
        if signed_out:
            state["antigravity_signed_out"] = True
        return windows, [status]
    return on_schedule("antigravity_cache", state, now, ask)


def collect_all(config, state, paths, sessions_dir=None):
    readings = [on_schedule("codex_cache", state, int(time.time()), lambda: collect_codex(
        config, sessions_dir or default_sessions_dir()))]
    if config.get("enable_claude"):
        readings.append(collect_claude(config, state, paths.state_dir, int(time.time())))
    if config.get("enable_antigravity"):
        readings.append(collect_antigravity(config, state, paths.state_dir, int(time.time())))
    unique = {}
    for windows, _ in readings:
        for w in windows:
            unique.setdefault(window_key(w), w)
    return list(unique.values()), [status for _, statuses in readings for status in statuses]


# ---------------------------------------------------------------- carriers

def delivery(status, detail, target=None):
    return {"status": status, "detail": detail, "target": target}


def adb_devices(adb):
    result = subprocess.run([adb, "devices"], capture_output=True, text=True, timeout=15)
    devices = []
    for line in result.stdout.splitlines()[1:]:
        # Tab-separated: a Wi-Fi name can contain a space ("adb-X-y (2)._adb-tls-connect._tcp").
        serial, tab, state = line.partition("\t")
        if tab:
            devices.append((serial, state.strip()))
    return devices


def is_phone(listed, configured):
    """True when adb's listed name is this phone: its USB serial, or the name Android's wireless
    debugging announces, adb-<serial>-<random>._adb-tls-connect._tcp."""
    return listed == configured or (listed.startswith(f"adb-{configured}-")
                                    and "._adb-tls-connect." in listed)


def connect_wifi(adb, configured):
    """Connects to the configured phone if it announces wireless debugging on this network. adb
    usually does this by itself; it does not after its server has just started."""
    try:
        found = subprocess.run([adb, "mdns", "services"], capture_output=True, text=True, timeout=15)
        for line in found.stdout.splitlines():
            parts = line.split()
            if len(parts) >= 3 and "_adb-tls-connect." in parts[-2] and \
                    parts[0].startswith(f"adb-{configured}-"):
                subprocess.run([adb, "connect", parts[-1]], capture_output=True, text=True,
                               timeout=15)
                return parts[-1]
    except (OSError, subprocess.SubprocessError):
        pass
    return None


def reports_serial(adb, address, configured):
    try:
        result = subprocess.run([adb, "-s", address, "shell", "getprop", "ro.serialno"],
                                capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.SubprocessError):
        return False
    return result.stdout.strip() == configured


def pick_device(devices, configured):
    """(serial, None) or (None, why). Auto-pick skips emulators: one is often attached
    alongside the real phone and may belong to someone else's session. A phone chosen with
    --device is never swapped for another: usage data goes only where the user said."""
    ready = [serial for serial, state in devices if state == "device"]
    if configured:
        # USB first; the same phone over Wi-Fi is listed under a name built from its serial.
        for serial in sorted(ready, key=lambda s: s != configured):
            if is_phone(serial, configured):
                return serial, None
        states = {state for serial, state in devices if is_phone(serial, configured)}
        if "unauthorized" in states:
            return None, f"Phone {configured} has not allowed USB debugging from this Mac."
        if "offline" in states:
            return None, f"Phone {configured} is connected but adb reports it offline."
        return None, f"Phone {configured} is not connected over adb."
    phones = [serial for serial in ready if not serial.startswith("emulator-")]
    if len(phones) == 1:
        return phones[0], None
    if len(phones) > 1:
        return None, f"{len(phones)} phones are connected; choose one with: setup --device SERIAL."
    if any(state == "unauthorized" for _, state in devices):
        return None, "A phone is connected but has not allowed USB debugging from this Mac."
    if any(state == "offline" and not serial.startswith("emulator-") for serial, state in devices):
        return None, "A phone is connected but adb reports it offline."
    return None, "No phone is connected over adb."


def _adb(args):
    try:
        result = subprocess.run(args, capture_output=True, text=True, timeout=ADB_TIMEOUT_S)
    except subprocess.TimeoutExpired:
        raise BridgeError(f"adb {args[3]} timed out.")
    if result.returncode != 0:
        lines = (result.stderr or result.stdout).strip().splitlines()
        raise BridgeError(f"adb {args[3]} failed: {lines[-1] if lines else result.returncode}")


def deliver_adb(config, files):
    adb = find_tool("adb", config.get("adb_path"), preferred=[SDK_ADB])
    if adb is None:
        return delivery("skipped", "adb is not installed on this Mac.")
    try:
        devices = adb_devices(adb)
    except (OSError, subprocess.SubprocessError) as e:
        return delivery("skipped", f"adb could not list devices: {e}")
    wanted = config.get("device")
    serial, why = pick_device(devices, wanted)
    if serial is None and wanted:
        address = connect_wifi(adb, wanted)
        # A network name is only a claim; ask the device itself before sending it anything.
        if address and reports_serial(adb, address, wanted):
            serial = address
    elif wanted and serial != wanted and not reports_serial(adb, serial, wanted):
        return delivery("skipped", f"A device on this network is named like phone {wanted} but is not it.")
    if serial is None:
        return delivery("skipped", why)
    over = " over Wi-Fi" if wanted and serial != wanted else ""
    try:
        _adb([adb, "-s", serial, "shell", "mkdir", "-p", PHONE_DIR])
        for name, local in files:
            _adb([adb, "-s", serial, "push", local, f"{PHONE_DIR}/{name}.tmp"])
            _adb([adb, "-s", serial, "shell", "mv", "-f", f"{PHONE_DIR}/{name}.tmp",
                  f"{PHONE_DIR}/{name}"])
    except BridgeError as e:
        return delivery("failed", str(e), serial)
    return delivery("delivered", f"Delivered to phone {wanted or serial}{over}.", serial)


def notify_mac(text):
    with contextlib.suppress(OSError, subprocess.SubprocessError):
        subprocess.run(["/usr/bin/osascript", "-e", f'display notification {json.dumps(text)} with title "Demeter"'],
                       capture_output=True, timeout=10)


def deliver_folder(folder, files):
    def give_up(*_):
        raise TimeoutError(None, ASK_TO_ALLOW)

    # Touching a cloud folder waits for as long as macOS shows its permission question.
    signal.signal(signal.SIGALRM, give_up)
    signal.alarm(FOLDER_TIMEOUT_S)
    try:
        if not folder or not os.path.isdir(folder):
            return delivery("skipped", f"The folder {folder} is not available.")
        for name, local in files:
            with open(local, "rb") as f:
                data = f.read()
            # In place: to a cloud app a rename can be a new file, and the phone would keep reading
            # the old one. A half-written file fails its signature check, so it does no harm.
            fd = os.open(os.path.join(folder, name), os.O_WRONLY | os.O_CREAT, 0o644)
            with os.fdopen(fd, "wb") as f:
                f.write(data)
                f.truncate()
                os.fsync(f.fileno())
    except OSError as e:
        reason = BLOCKED if e.errno == errno.EPERM else e.strerror
        return delivery("failed", f"Could not write into {folder}: {reason}.", folder)
    finally:
        signal.alarm(0)
    return delivery("delivered", f"Delivered to {folder}.", folder)


def deliver(config, files):
    """To the phone over adb, to a folder, or both; "delivered" means everywhere."""
    results = []
    if config.get("carrier") != "folder":
        results.append(deliver_adb(config, files))
    if config.get("carrier") == "folder" or config.get("folder"):
        results.append(deliver_folder(config.get("folder"), files))
    if len(results) == 1:
        return results[0]
    statuses = {r["status"] for r in results}
    if len(statuses) == 1:
        status = results[0]["status"]
    else:
        status = "partly delivered" if "delivered" in statuses else "failed"
    return delivery(status, " ".join(r["detail"] for r in results))


def google_drive_root():
    roots = [r for r in glob.glob(os.path.join(CLOUD_STORAGE, "GoogleDrive-*", "*"))
             if os.path.basename(r) != "Shared drives" and os.path.isdir(r) and os.access(r, os.W_OK)]
    # "My Drive" has another name when Google Drive runs in another language.
    roots = [r for r in roots if os.path.basename(r) == "My Drive"] or roots
    if len(roots) != 1:
        raise BridgeError("Could not tell which Google Drive folder to use. Open Google Drive on "
                          "this Mac and sign in, or name a folder with: --folder PATH.")
    return roots[0]


def chosen_folder(args):
    if args.icloud:
        if not os.path.isdir(ICLOUD_DRIVE):
            raise BridgeError("iCloud Drive is off on this Mac. Turn it on in System Settings, "
                              "under your name > iCloud.")
        return os.path.join(ICLOUD_DRIVE, "Demeter")
    if args.google_drive:
        return os.path.join(google_drive_root(), "Demeter")
    return os.path.abspath(os.path.expanduser(args.folder)) if args.folder else None


# ---------------------------------------------------------------- LaunchAgent

# macOS refuses the cloud folder to a nameless background program without asking. It asks once for an
# app, and what the app starts may then use the folder too. So this app's only job is to start the helper.
APP_SOURCE = """
#include <spawn.h>
#include <sys/wait.h>
extern char **environ;
int main(int argc, char **argv) {
    pid_t child;
    int status;
    if (argc < 2 || posix_spawn(&child, argv[1], 0, 0, argv + 1, environ)) return 1;
    waitpid(child, &status, 0);
    return status != 0;
}
"""


def app_program(paths):
    return os.path.join(paths.app, "Contents", "MacOS", "Demeter")


def build_app(paths):
    if os.path.exists(app_program(paths)):
        return  # a rebuilt app would be a new one to macOS, and it would ask again
    os.makedirs(os.path.dirname(app_program(paths)), exist_ok=True)
    write_bytes_atomic(os.path.join(paths.app, "Contents", "Info.plist"), plistlib.dumps({
        "CFBundleIdentifier": "com.demeter.helper",
        "CFBundleName": "Demeter",
        "CFBundleExecutable": "Demeter",
        "CFBundlePackageType": "APPL",
        "LSMinimumSystemVersion": "13.0",
        "LSUIElement": True,
        "NSFileProviderDomainUsageDescription": "Demeter saves one small file there for your phone to read.",
    }))
    for command in (["cc", "-mmacosx-version-min=13.0", "-x", "c", "-", "-o", app_program(paths)],
                    ["codesign", "--force", "--sign", "-", paths.app]):
        done = subprocess.run(command, input=APP_SOURCE, capture_output=True, text=True)
        if done.returncode != 0:
            shutil.rmtree(paths.app)
            raise BridgeError(f"could not build Demeter.app: {done.stderr.strip()}")


def launchagent_plist(paths):
    args = [app_program(paths), PYTHON, paths.installed_script, "run"]
    if paths.custom:
        args += ["--home", paths.state_dir]
    return {
        "Label": LABEL,
        "ProgramArguments": args,
        "StartCalendarInterval": [{"Minute": minute} for minute in (0, 15, 30, 45)],
        "RunAtLoad": True,
        "StandardOutPath": paths.log,
        "StandardErrorPath": paths.log,
        "EnvironmentVariables": {"PATH": ":".join(TOOL_DIRS + ["/usr/bin", "/bin", "/usr/sbin",
                                                               "/sbin"])},
        # No "ProcessType": "Background": on a busy Mac that made the tools ten times slower, and
        # their answers came too late.
        # A cloud app may keep only the cloud's copy of a file it has synced. Without this, macOS
        # refuses to bring it back for a background job, and every later write fails.
        "MaterializeDatalessFiles": True,
    }


def _launchctl(*args):
    return subprocess.run(["launchctl"] + list(args), capture_output=True, text=True)


def install_launchagent(paths):
    # The job runs a copy kept in Application Support: macOS privacy protection blocks
    # background jobs from reading scripts under ~/Documents or ~/Desktop.
    source = os.path.abspath(__file__)
    if source != paths.installed_script:
        shutil.copyfile(source, paths.installed_script)
    os.chmod(paths.installed_script, 0o700)
    build_app(paths)
    os.makedirs(os.path.dirname(paths.plist), exist_ok=True)
    write_bytes_atomic(paths.plist, plistlib.dumps(launchagent_plist(paths)))
    domain = f"gui/{os.getuid()}"
    _launchctl("bootout", f"{domain}/{LABEL}")
    result = _launchctl("bootstrap", domain, paths.plist)
    if result.returncode != 0:
        time.sleep(1)  # bootout can still be finishing
        result = _launchctl("bootstrap", domain, paths.plist)
    if result.returncode != 0:
        raise BridgeError(f"launchctl could not load {paths.plist}: {result.stderr.strip()}")


def launchagent_state(paths):
    if not os.path.exists(paths.plist):
        return "not installed"
    loaded = _launchctl("print", f"gui/{os.getuid()}/{LABEL}").returncode == 0
    return "loaded, asks your tools at 5 AM, 11 AM, 5 PM and 11 PM" if loaded else "installed but not loaded"


def _plist_is_ours(paths):
    try:
        with open(paths.plist, "rb") as f:
            args = plistlib.load(f).get("ProgramArguments", [])
    except (OSError, plistlib.InvalidFileException):
        return False
    return paths.installed_script in args


# ---------------------------------------------------------------- commands

def load_state(paths):
    return read_json(paths.state, {}) or {}


@contextlib.contextmanager
def state_lock(paths):
    """Waits for any run in progress. Every read-modify-write of state.json happens under
    this lock, so a stale copy can never put back a seq lower than one already signed."""
    with open(paths.lock, "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def require_setup(paths):
    config = read_json(paths.config)
    state = load_state(paths)
    if config is None or not os.path.exists(paths.key) or not state.get("bridge_id"):
        raise BridgeError("Demeter Bridge is not set up on this Mac. Run: demeter_bridge.py setup")
    return config, state


def computer_name():
    try:
        result = subprocess.run(["scutil", "--get", "ComputerName"], capture_output=True,
                                text=True, timeout=5)
        name = result.stdout.strip()
        if result.returncode == 0 and name:
            return name
    except (OSError, subprocess.SubprocessError):
        pass
    return "Mac"


def deliver_pairing(paths, config):
    with state_lock(paths):
        state = load_state(paths)
        os.makedirs(paths.outbox, exist_ok=True)
        pairing = build_pairing(state["bridge_id"], config["name"], public_key_der(paths.key),
                                state["created_at"])
        local = os.path.join(paths.outbox, PAIRING_FILE)
        write_json(local, pairing)
        result = deliver(config, [(PAIRING_FILE, local)])
        state["pairing_delivered"] = result["status"] == "delivered"
        write_json(paths.state, state)
    log(paths, f"pairing file: {result['status']}: {result['detail']}")
    return pairing, result


def print_pairing(pairing, result, config):
    print()
    print(f"    Code  {fingerprint(pairing['key_id'])}")
    print()
    if result["status"] == "delivered":
        print(f"Pairing file: {result['detail']}")
    else:
        print(f"Pairing file not delivered yet ({result['detail']}) It is retried on every run.")
    print("Next, on the phone: Demeter > Settings > Automatic updates.")
    if config.get("folder"):
        print(f"On iPhone, choose the folder {os.path.basename(config['folder'])}. "
              f"On Android, choose the file {SNAPSHOT_FILE} in it.")
    if config.get("carrier") != "folder":
        print("With a USB cable, choose the DemeterBridge folder on the phone.")
    print("Then check that the phone shows exactly the code above.")


def cmd_setup(args, paths):
    previous = read_json(paths.config, {}) or {}
    folder = chosen_folder(args)
    if not (folder or args.carrier or args.device or args.enable_claude or args.enable_antigravity):
        # Plain `setup` is "try again": it must not undo the choices made before.
        folder, args.carrier, args.device = map(previous.get, ("folder", "carrier", "device"))
        args.enable_claude = previous.get("enable_claude", False)
        args.enable_antigravity = previous.get("enable_antigravity", False)
    carrier = args.carrier or ("folder" if folder else "adb")
    if carrier == "folder" and not folder:
        raise BridgeError("--carrier folder needs --icloud, --google-drive or --folder PATH.")
    os.makedirs(paths.state_dir, mode=0o700, exist_ok=True)
    os.makedirs(paths.log_dir, exist_ok=True)
    if folder:
        try:
            os.makedirs(folder, exist_ok=True)
        except OSError as e:
            raise BridgeError(f"Could not make the folder {folder}: {e.strerror}.")
    config = {
        "name": args.name or previous.get("name") or computer_name(),
        "carrier": carrier,
        "device": args.device,
        "folder": folder,
        "enable_claude": args.enable_claude,
        # Resolved now, from the interactive PATH, because launchd's PATH is bare.
        "codex_path": find_tool("codex"),
        "claude_path": find_tool("claude") if args.enable_claude else None,
        "enable_antigravity": args.enable_antigravity,
        "antigravity_path": find_tool("agy") if args.enable_antigravity else None,
        "adb_path": find_tool("adb", preferred=[SDK_ADB]) if carrier == "adb" else None,
    }
    with state_lock(paths):
        state = load_state(paths)
        if args.rekey or not os.path.exists(paths.key):
            generate_key(paths.key)
            state["created_at"] = int(time.time())
            state["pairing_delivered"] = False
            log(paths, "replaced the signing key; re-pair the phone" if args.rekey
                else "created a signing key")
        state.setdefault("bridge_id", str(uuid.uuid4()))
        state.setdefault("seq", 0)
        state.setdefault("created_at", int(time.time()))
        for stale in ("codex_cache", "claude_cache", "antigravity_cache", "antigravity_signed_out"):
            state.pop(stale, None)  # setup is how a new sign-in or parser takes effect
        write_json(paths.config, config)
        write_json(paths.state, state)
    log(paths, f"setup: carrier {carrier}, claude {'on' if config['enable_claude'] else 'off'}, "
               f"antigravity {'on' if config['enable_antigravity'] else 'off'}")
    pairing, result = deliver_pairing(paths, config)
    # Last: the agent runs at load, and that run must not race setup's own state writes.
    if not args.no_launchagent:
        install_launchagent(paths)
        log(paths, f"LaunchAgent {LABEL} loaded")
    print(f'Demeter Bridge is set up as "{config["name"]}".')
    print_pairing(pairing, result, config)
    if args.no_launchagent:
        print("No LaunchAgent installed: run 'demeter_bridge.py run' yourself to send a snapshot.")
    else:
        print("Your tools are asked now, then at 5 AM, 11 AM, 5 PM and 11 PM. Check with: demeter_bridge.py status")
    return 0


def cmd_run(args, paths, sessions_dir=None):
    config, state = require_setup(paths)
    with open(paths.lock, "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            log(paths, "run skipped: another run, setup or pair is in progress")
            return 0
        state = load_state(paths)
        windows, collectors = collect_all(config, state, paths, sessions_dir)
        state["seq"] = int(state.get("seq", 0)) + 1
        write_json(paths.state, state)  # persisted before signing so a seq is never reused
        payload = build_payload(state["bridge_id"], state["seq"], int(time.time()), windows,
                                collectors)
        spki = public_key_der(paths.key)
        pairing = build_pairing(state["bridge_id"], config["name"], spki, state["created_at"])
        envelope = build_envelope(paths.key, key_id_of(spki), encode_payload(payload), pairing)
        os.makedirs(paths.outbox, exist_ok=True)
        files = []
        if not state.get("pairing_delivered"):
            pairing_path = os.path.join(paths.outbox, PAIRING_FILE)
            write_json(pairing_path, pairing)
            files.append((PAIRING_FILE, pairing_path))
        snapshot_path = os.path.join(paths.outbox, SNAPSHOT_FILE)
        write_json(snapshot_path, envelope)
        files.append((SNAPSHOT_FILE, snapshot_path))
        result = deliver(config, files)
        if result["status"] == "delivered" and len(files) == 2:
            state["pairing_delivered"] = True
        state["last_run"] = {"at": payload["issued_at"], "seq": payload["seq"],
                             "windows": windows, "collectors": collectors}
        folder = config.get("folder")
        reached = not folder or f"Delivered to {folder}." in result["detail"]
        state["folder_misses"] = 0 if reached else state.get("folder_misses", 0) + 1
        # The second miss in a row: a cloud app that is only restarting stays quiet.
        if state["folder_misses"] == 2:
            notify_mac("Your phone isn't getting new numbers: Demeter can't write to your cloud folder. "
                       "Check that your cloud app is running, and that macOS allows it under "
                       "Privacy & Security > Files & Folders.")
        state["last_delivery"] = dict(result, at=int(time.time()))
        write_json(paths.state, state)
    health_text = ", ".join(f"{c['id']} {c['status']}" for c in collectors)
    summary = (f"run #{payload['seq']}: {len(windows)} window(s); {health_text}; "
               f"{result['status']}: {result['detail']}")
    log(paths, summary)
    if sys.stdout.isatty():
        print(summary)
    return 0


def cmd_pair(args, paths):
    config, _ = require_setup(paths)
    pairing, result = deliver_pairing(paths, config)
    print(f'Demeter Bridge "{config["name"]}"')
    print_pairing(pairing, result, config)
    return 0


def _when(epoch):
    if not epoch:
        return "never"
    moment = datetime.fromtimestamp(epoch)
    minutes = int((time.time() - epoch) // 60)
    ago = "just now" if minutes < 1 else (f"{minutes} min ago" if minutes < 120
                                          else f"{minutes // 60} h ago")
    return f"{moment.strftime('%a %d %b %H:%M')} ({ago})"


def _clock(epoch):
    return datetime.fromtimestamp(epoch).strftime('%a %d %b %H:%M')


def describe_window(w, now=None):
    """A session-log or cached Claude reading can be days old and its window already over, so
    each line says when it was read, and a past reset is never printed as an upcoming one."""
    now = time.time() if now is None else now
    minutes = w.get("window_minutes")
    length = {300: "5-hour", 10080: "weekly"}.get(minutes, f"{minutes}-minute" if minutes
                                                   else "length unknown")
    used = "usage unknown" if w.get("used_percent") is None else f"{w['used_percent']:g}% used"
    resets_at = w.get("resets_at")
    if not resets_at:
        resets = "no reset time given"
    elif resets_at <= now:
        resets = f"that window ended {_clock(resets_at)}"
    else:
        resets = f"resets {_clock(resets_at)}"
    read = f", read {_clock(w['observed_at'])}" if w.get("observed_at") else ""
    return f"{w['provider']} {w['limit_id']} {length}: {used}, {resets}{read} [{w['feed']}]"


def cmd_status(args, paths):
    config, state = require_setup(paths)
    key_id = key_id_of(public_key_der(paths.key))
    targets = [config["folder"]] if config.get("folder") else []
    if config.get("carrier") != "folder":
        targets.append(f"phone {config['device']}" if config.get("device")
                       else "the one connected phone")
    print(f"Demeter Bridge \"{config['name']}\"")
    print(f"  Code           {fingerprint(key_id)}")
    print(f"  Bridge id      {state['bridge_id']}")
    print(f"  Sends to       {' and '.join(targets)}")
    print(f"  LaunchAgent    {launchagent_state(paths)}")
    last_run = state.get("last_run") or {}
    print(f"  Last run       {_when(last_run.get('at'))}"
          + (f", snapshot #{last_run['seq']}" if last_run.get("seq") else ""))
    last = state.get("last_delivery")
    if last:
        print(f"  Last delivery  {last['status']} {_when(last.get('at'))}: {last['detail']}")
    print("  Pairing file   " + ("delivered" if state.get("pairing_delivered")
                                 else "not delivered yet; retried on every run"))
    if last_run:
        print("  Collectors")
        for c in last_run.get("collectors", []):
            print(f"    {c['id']:<14} {c['status']}" + (f": {c['detail']}" if c.get("detail") else ""))
        print("  Windows")
        for w in last_run.get("windows", []) or []:
            print(f"    {describe_window(w)}")
        if not last_run.get("windows"):
            print("    none in the last snapshot")
    print(f"  Log            {paths.log}")
    return 0


def cmd_uninstall(args, paths):
    if os.path.exists(paths.plist):
        if _plist_is_ours(paths):
            _launchctl("bootout", f"gui/{os.getuid()}/{LABEL}")
            os.remove(paths.plist)
            print(f"Removed the LaunchAgent {LABEL}.")
        else:
            print(f"Left {paths.plist} alone: it runs a bridge from a different folder.")
    else:
        print("No LaunchAgent was installed.")
    if os.path.exists(paths.installed_script):
        os.remove(paths.installed_script)
    shutil.rmtree(paths.app, ignore_errors=True)
    if args.purge:
        shutil.rmtree(paths.state_dir, ignore_errors=True)
        shutil.rmtree(paths.log_dir, ignore_errors=True)
        print("Deleted the signing key, state and log. The phone must pair again after a new setup.")
    elif os.path.exists(paths.key):
        log(paths, "uninstalled; key kept")
        print(f"Kept the signing key in {paths.state_dir} so the phone stays paired after a "
              "reinstall. Add --purge to delete it.")
    return 0


def build_parser():
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--home", help="keep key, state and log in this folder (for tests)")
    parser = argparse.ArgumentParser(
        prog="demeter_bridge.py",
        description="Reads AI usage limits on this Mac and hands Demeter a signed snapshot.")
    sub = parser.add_subparsers(dest="command", metavar="command")
    sub.required = True
    setup = sub.add_parser("setup", parents=[common], help="create the key, configure, schedule")
    setup.add_argument("--name", help="name shown on the phone (default: this Mac's name)")
    setup.add_argument("--device", help="adb serial of the phone (default: the one connected)")
    where = setup.add_mutually_exclusive_group()
    where.add_argument("--icloud", action="store_true", help="write to Demeter in iCloud Drive")
    where.add_argument("--google-drive", action="store_true", help="write to Demeter in Google Drive")
    where.add_argument("--folder", help="write to this folder")
    setup.add_argument("--carrier", choices=["adb", "folder"],
                       help="adb: send over USB, as well as to any folder given above "
                            "(default: folder if one is given, else adb)")
    setup.add_argument("--enable-claude", action="store_true",
                       help="also read Claude Code's usage report")
    setup.add_argument("--enable-antigravity", action="store_true",
                       help="also read Gemini limits from the Antigravity CLI")
    setup.add_argument("--no-launchagent", action="store_true",
                       help="do not schedule runs; run it yourself")
    setup.add_argument("--rekey", action="store_true",
                       help="replace the signing key (the phone must pair again)")
    setup.set_defaults(func=cmd_setup)
    sub.add_parser("run", parents=[common], help="collect, sign and deliver one snapshot") \
        .set_defaults(func=cmd_run)
    sub.add_parser("pair", parents=[common], help="re-deliver the pairing file") \
        .set_defaults(func=cmd_pair)
    sub.add_parser("status", parents=[common], help="show pairing, schedule and last run") \
        .set_defaults(func=cmd_status)
    uninstall = sub.add_parser("uninstall", parents=[common], help="remove the LaunchAgent")
    uninstall.add_argument("--purge", action="store_true",
                           help="also delete the signing key, state and log")
    uninstall.set_defaults(func=cmd_uninstall)
    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    paths = Paths(args.home)
    try:
        return args.func(args, paths)
    except BridgeError as e:
        if os.path.isdir(paths.state_dir):
            log(paths, f"{args.command} failed: {e}")
        print(f"demeter-bridge: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
