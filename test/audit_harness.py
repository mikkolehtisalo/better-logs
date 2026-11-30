#!/usr/bin/env python3
"""
Integration tests for the Better Logs audit plugin.

Each test drives a real Graylog action through the REST API and then asserts
that the expected audit line appears in the Graylog container log. This is the
safety net for Graylog upgrades: if a new version changes an internal seam the
plugin relies on, the corresponding test goes red instead of auditing silently
breaking.

Assumes a running, initialized Graylog with the plugin deployed (see
run-tests.sh, which builds + boots the stack and waits for readiness first).

Env overrides: GRAYLOG_URL, GRAYLOG_USER, GRAYLOG_PASS, GRAYLOG_CONTAINER.
Exit code 0 = all passed, 1 = at least one failed.
"""
import base64
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

BASE = os.environ.get("GRAYLOG_URL", "http://127.0.0.1:9000").rstrip("/")
USER = os.environ.get("GRAYLOG_USER", "admin")
PASS = os.environ.get("GRAYLOG_PASS", "admin")
_AUTH = base64.b64encode(f"{USER}:{PASS}".encode()).decode()


def container() -> str:
    name = os.environ.get("GRAYLOG_CONTAINER")
    if name:
        return name
    out = subprocess.run(["podman", "ps", "--format", "{{.Names}}"],
                         capture_output=True, text=True).stdout.split()
    for n in out:
        if "graylog" in n and "datanode" not in n:
            return n
    return "better-logs_graylog_1"


CONTAINER = container()


def api(method: str, path: str, body=None):
    """Call the Graylog REST API. Returns (status_code, text)."""
    url = BASE + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, method=method, data=data)
    req.add_header("Authorization", "Basic " + _AUTH)
    req.add_header("X-Requested-By", "better-logs-harness")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req) as resp:
            return resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


AUDIT_LOGGER = "graylog-audit"


def recent_logs(seconds: int = 30) -> str:
    r = subprocess.run(["podman", "logs", "--since", f"{seconds}s", CONTAINER],
                       capture_output=True, text=True)
    return r.stdout + r.stderr


def recent_audit_records(seconds: int = 40):
    """Parse the JSON audit records emitted on the dedicated audit logger."""
    records = []
    for line in recent_logs(seconds).splitlines():
        if AUDIT_LOGGER not in line:
            continue
        brace = line.find("{")
        if brace < 0:
            continue
        try:
            records.append(json.loads(line[brace:]))
        except ValueError:
            pass
    return records


def wait_for_audit(predicate, timeout: float = 20.0):
    """Poll audit records until one satisfies `predicate`, or time out."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        for rec in recent_audit_records(int(timeout) + 10):
            if predicate(rec):
                return rec
        time.sleep(1.0)
    return None


# --- individual tests: each returns (ok: bool, detail: str) ------------------

def test_session_create():
    """Logging in -> {event: session_create, actor: <u>, session_id: ...}."""
    st, _ = api("POST", "/api/system/sessions",
                {"username": USER, "password": PASS})
    if st != 200:
        return False, f"login returned HTTP {st}"
    rec = wait_for_audit(lambda r: r.get("event") == "session_create"
                         and r.get("actor") == USER and r.get("session_id"))
    return (rec is not None), (json.dumps(rec) if rec else "no session_create record")


def test_user_roles_update():
    """Creating a user with a role -> {event: user_roles_update, target_user, roles}."""
    uname = "harness_role_" + uuid.uuid4().hex[:8]
    st, body = api("POST", "/api/users", {
        "username": uname, "password": "password123", "first_name": "H",
        "last_name": "Arness", "email": uname + "@example.com",
        "roles": ["Reader"], "permissions": [],
    })
    try:
        if st not in (200, 201):
            return False, f"create user returned HTTP {st}: {body[:120]}"
        rec = wait_for_audit(lambda r: r.get("event") == "user_roles_update"
                             and r.get("target_user") == uname
                             and isinstance(r.get("roles"), list))
        return (rec is not None), (json.dumps(rec) if rec else "no user_roles_update record")
    finally:
        api("DELETE", "/api/users/" + urllib.parse.quote(uname))


def test_search_query():
    """Executing a search -> {event: search_query, actor, query: <lucene>}."""
    marker = "harness_" + uuid.uuid4().hex[:10]
    lucene = "source:" + marker
    search = {"queries": [{
        "id": "q1",
        "query": {"type": "elasticsearch", "query_string": lucene},
        "timerange": {"type": "relative", "range": 300},
        "search_types": [],
    }]}
    st, body = api("POST", "/api/views/search", search)
    if st not in (200, 201):
        return False, f"create search returned HTTP {st}: {body[:120]}"
    sid = json.loads(body)["id"]
    st, body = api("POST", f"/api/views/search/{sid}/execute", {})
    if st not in (200, 201):
        return False, f"execute search returned HTTP {st}: {body[:120]}"
    rec = wait_for_audit(lambda r: r.get("event") == "search_query"
                         and r.get("query") == lucene)
    return (rec is not None), (json.dumps(rec) if rec else "no search_query record")


def test_stream_share():
    """Share then unshare -> entity_share_grant and entity_share_revoke records."""
    uname = "harness_share_" + uuid.uuid4().hex[:8]
    st, _ = api("POST", "/api/users", {
        "username": uname, "password": "password123", "first_name": "H",
        "last_name": "Share", "email": uname + "@example.com",
        "roles": ["Reader"], "permissions": [],
    })
    if st not in (200, 201):
        return False, f"create grantee user returned HTTP {st}"
    try:
        _, ubody = api("GET", "/api/users/" + urllib.parse.quote(uname))
        uid = json.loads(ubody)["id"]
        grantee = "grn::::user:" + uid

        # Pick the Default Stream as the entity to share.
        _, sbody = api("GET", "/api/streams")
        streams = json.loads(sbody)["streams"]
        stream = next((s for s in streams if s["id"] == "000000000000000000000001"), streams[0])
        entity = urllib.parse.quote("grn::::stream:" + stream["id"], safe="")

        st, _ = api("POST", f"/api/authz/shares/entities/{entity}",
                    {"selected_grantee_capabilities": {grantee: "view"}})
        if st != 200:
            return False, f"share returned HTTP {st}"
        granted = wait_for_audit(lambda r: r.get("event") == "entity_share_grant"
                                 and r.get("grantee_id") == uid
                                 and r.get("capability") == "VIEW")

        st, _ = api("POST", f"/api/authz/shares/entities/{entity}",
                    {"selected_grantee_capabilities": {}})
        if st != 200:
            return False, f"unshare returned HTTP {st}"
        revoked = wait_for_audit(lambda r: r.get("event") == "entity_share_revoke"
                                 and r.get("grantee_id") == uid)

        if granted and revoked:
            return True, json.dumps(granted)
        missing = []
        if not granted:
            missing.append("entity_share_grant")
        if not revoked:
            missing.append("entity_share_revoke")
        return False, "missing record(s): " + ", ".join(missing)
    finally:
        api("DELETE", "/api/users/" + urllib.parse.quote(uname))


TESTS = [
    ("session_create", test_session_create),
    ("user_roles_update", test_user_roles_update),
    ("search_query", test_search_query),
    ("stream_share", test_stream_share),
]


def main():
    print(f"Target: {BASE}  container: {CONTAINER}\n")
    results = []
    for name, fn in TESTS:
        try:
            ok, detail = fn()
        except Exception as e:  # a test harness bug must not look like a pass
            ok, detail = False, f"harness error: {e!r}"
        status = "PASS" if ok else "FAIL"
        print(f"[{status}] {name}")
        print(f"        {detail}")
        results.append(ok)

    passed = sum(results)
    print(f"\n{passed}/{len(results)} passed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
