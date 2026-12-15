#!/usr/bin/env python3
"""CraftFriends Hub - LAN friend, registration and forum service for CraftFriends.

Endpoints:
  GET  /health
  POST /api/action   JSON body. op is one of:
       register, login, sync, add, accept, deny, cancel, remove,
       forum_get, forum_post
All operations except register/login require a valid per-user "token".
The state (accounts, friend graph, requests, forum messages) is stored in
friends-data.json next to this script.
"""
import argparse
import base64
import hashlib
import hmac
import json
import math
import os
import re
import secrets
import ssl
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE = os.path.dirname(os.path.abspath(__file__))
DATA_FILE = os.path.join(BASE, "friends-data.json")
LOG_FILE = os.path.join(BASE, "hub.log")
NAME_RE = re.compile(r"^[A-Za-z0-9_]{3,16}$")
MAX_FRIENDS = 100
MAX_OUTGOING = 20
PRESENCE_TIMEOUT = 30.0
PBKDF2_ROUNDS = 120000
MAX_FORUM_LENGTH = 400
MAX_ENCRYPTED_LENGTH = 20000
E2EE_PREFIX = "E2EE1:"
MAX_FORUM_RETURNED = 50
LOGIN_MAX_FAILURES = 5
LOGIN_FAIL_WINDOW = 60.0
LOGIN_LOCK_SECONDS = 30.0

LOCK = threading.RLock()
users = {}
requests = []
auths = {}
forum = []
next_message_id = 1
failed_auth = {}


def log(message):
    line = time.strftime("[%Y-%m-%d %H:%M:%S] ") + str(message)
    print(line, flush=True)
    try:
        with open(LOG_FILE, "a", encoding="utf-8") as fh:
            fh.write(line + "\n")
    except OSError:
        pass


def valid_name(name):
    return isinstance(name, str) and NAME_RE.fullmatch(name) is not None


def valid_pubkey(value):
    """X25519 public key in SubjectPublicKeyInfo form (44 bytes, base64)."""
    if not isinstance(value, str) or not value or len(value) > 200:
        return False
    try:
        raw = base64.b64decode(value, validate=True)
    except Exception:
        return False
    return len(raw) == 44


def save_state():
    global next_message_id
    tmp = DATA_FILE + ".tmp"
    payload = {
        "version": 2,
        "users": users,
        "requests": requests,
        "auth": auths,
        "forum": forum,
        "nextMessageId": next_message_id,
    }
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1, sort_keys=True)
    os.replace(tmp, DATA_FILE)


def load_state():
    global users, requests, auths, forum, next_message_id
    users, requests, auths, forum = {}, [], {}, []
    next_message_id = 1
    if not os.path.exists(DATA_FILE):
        log("Starting with an empty database")
        return
    try:
        with open(DATA_FILE, "r", encoding="utf-8") as fh:
            payload = json.load(fh)
        loaded_users = payload.get("users", {}) if isinstance(payload, dict) else {}
        loaded_requests = payload.get("requests", []) if isinstance(payload, dict) else []
        users = {}
        for key, record in loaded_users.items():
            if not isinstance(record, dict) or not valid_name(record.get("name")):
                continue
            canonical = record["name"]
            rec = {
                "name": canonical,
                "lastSeen": float(record.get("lastSeen", 0)),
                "state": record.get("state", "menu") if record.get("state") in ("ingame", "menu") else "menu",
                "friends": [x for x in record.get("friends", []) if isinstance(x, str) and x.lower() in loaded_users],
            }
            pk = record.get("pubkey")
            if valid_pubkey(pk):
                rec["pubkey"] = pk
            users[canonical.lower()] = rec
        requests = []
        seen = set()
        for item in loaded_requests:
            if not isinstance(item, dict):
                continue
            a = item.get("from", "")
            b = item.get("to", "")
            if not isinstance(a, str) or not isinstance(b, str):
                continue
            ua = users.get(a.lower())
            ub = users.get(b.lower())
            if ua is None or ub is None or ua["name"].lower() == ub["name"].lower():
                continue
            pair = (ua["name"], ub["name"])
            if pair in seen:
                continue
            seen.add(pair)
            requests.append({"from": pair[0], "to": pair[1], "at": float(item.get("at", 0))})
        for rec in users.values():
            rec["friends"] = list(dict.fromkeys(f for f in rec["friends"] if users.get(f.lower()) is not None))

        loaded_auth = payload.get("auth", {}) if isinstance(payload, dict) else {}
        auths = {}
        if isinstance(loaded_auth, dict):
            for key, rec in loaded_auth.items():
                if (isinstance(rec, dict) and isinstance(rec.get("salt"), str)
                        and isinstance(rec.get("hash"), str) and isinstance(rec.get("token"), str)):
                    auths[key.lower()] = rec
        loaded_forum = payload.get("forum", []) if isinstance(payload, dict) else []
        forum = []
        if isinstance(loaded_forum, list):
            for item in loaded_forum:
                if not isinstance(item, dict):
                    continue
                text = item.get("text", "")
                author = item.get("from", "")
                scope = item.get("scope", "public")
                target = item.get("to", "")
                if not isinstance(text, str) or not text.strip() or not isinstance(author, str):
                    continue
                if scope not in ("public", "dm"):
                    continue
                limit = MAX_ENCRYPTED_LENGTH if text.startswith(E2EE_PREFIX) else MAX_FORUM_LENGTH
                forum.append({
                    "id": int(item.get("id", 0)),
                    "scope": scope,
                    "from": author,
                    "to": target if isinstance(target, str) else "",
                    "text": text[:limit],
                    "at": float(item.get("at", 0)),
                })
        forum.sort(key=lambda m: m["id"])
        max_id = max((m["id"] for m in forum), default=0)
        next_message_id = max(int(payload.get("nextMessageId", 1)), max_id + 1)
        log("Loaded %d users, %d registered accounts, %d requests, %d forum messages" %
            (len(users), len(auths), len(requests), len(forum)))
    except Exception as exc:
        log("Could not load friends-data.json, starting empty: %r" % (exc,))
        users, requests, auths, forum = {}, [], {}, []
        next_message_id = 1


def get_user(name, create=False):
    if not isinstance(name, str):
        return None
    key = name.lower()
    record = users.get(key)
    if record is None and create:
        record = {"name": name, "lastSeen": 0.0, "state": "menu", "friends": []}
        users[key] = record
    return record


def are_friends(a, b):
    ua = get_user(a)
    return bool(ua and any(f.lower() == b.lower() for f in ua["friends"]))


def add_friendship(a, b):
    ua = get_user(a)
    ub = get_user(b)
    if ua is None or ub is None or ua["name"].lower() == ub["name"].lower():
        return
    if all(f.lower() != ub["name"].lower() for f in ua["friends"]):
        ua["friends"].append(ub["name"])
    if all(f.lower() != ua["name"].lower() for f in ub["friends"]):
        ub["friends"].append(ua["name"])


def remove_friendship(a, b):
    ua = get_user(a)
    ub = get_user(b)
    if ua:
        ua["friends"] = [f for f in ua["friends"] if f.lower() != b.lower()]
    if ub:
        ub["friends"] = [f for f in ub["friends"] if f.lower() != a.lower()]


def remove_requests_between(a, b):
    global requests
    al, bl = a.lower(), b.lower()
    requests = [r for r in requests if not ((r["from"].lower() == al and r["to"].lower() == bl) or
                                             (r["from"].lower() == bl and r["to"].lower() == al))]


def find_request(a, b):
    al, bl = a.lower(), b.lower()
    for idx, r in enumerate(requests):
        if r["from"].lower() == al and r["to"].lower() == bl:
            return idx, r
    return None, None


def remove_request_index(idx):
    global requests
    if idx is not None:
        requests.pop(idx)


def outgoing_count(name):
    return sum(1 for r in requests if r["from"].lower() == name.lower())


def snapshot(me):
    now = time.time()
    my_name = me["name"]
    friend_names = {f.lower() for f in me["friends"]}
    friend_entries = []
    for f in me["friends"]:
        u = get_user(f)
        if u is None:
            continue
        online = (now - float(u.get("lastSeen", 0))) <= PRESENCE_TIMEOUT
        state = (u.get("state") or "menu") if online else "offline"
        friend_entries.append({"name": u["name"], "online": online, "state": state})
    friend_entries.sort(key=lambda x: (not x["online"], x["name"].lower()))

    incoming_pairs = sorted(((r["at"], get_user(r["from"])["name"]) for r in requests if r["to"].lower() == my_name.lower()),
                            reverse=True)
    outgoing_pairs = sorted(((r["at"], get_user(r["to"])["name"]) for r in requests if r["from"].lower() == my_name.lower()),
                            reverse=True)
    incoming = [name for _, name in incoming_pairs if name]
    outgoing = [name for _, name in outgoing_pairs if name]

    pending = friend_names | {x.lower() for x in incoming} | {x.lower() for x in outgoing} | {my_name.lower()}
    suggestions = []
    for u in users.values():
        if u["name"].lower() in pending:
            continue
        if (now - float(u.get("lastSeen", 0))) <= PRESENCE_TIMEOUT:
            suggestions.append(u["name"])
    suggestions.sort(key=str.lower)
    pubkeys = {u["name"]: u["pubkey"] for u in users.values() if valid_pubkey(u.get("pubkey"))}
    return {"friends": friend_entries, "incoming": incoming, "outgoing": outgoing, "suggestions": suggestions,
            "pubkeys": pubkeys}


def respond(me, ok, key="", args=None):
    out = {"ok": bool(ok), "hasData": me is not None, "needAuth": False,
           "key": key or "", "args": list(args or [])}
    if me is not None:
        out.update(snapshot(me))
    return out


def need_auth_response(key="craftfriends.auth.required"):
    return {"ok": False, "hasData": False, "needAuth": True,
            "key": key, "args": []}


def token_valid(user_name, token):
    rec = auths.get(user_name.lower())
    if not rec or not isinstance(token, str) or not token:
        return False
    return hmac.compare_digest(rec.get("token", ""), token)


def password_hash(password, salt):
    return hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), bytes.fromhex(salt), PBKDF2_ROUNDS).hex()


def handle_auth(op, payload):
    raw_me = payload.get("me", "")
    if not valid_name(raw_me):
        return respond(None, False, "craftfriends.msg.invalid_me")
    password = payload.get("password", "")
    if not isinstance(password, str) or len(password) < 6 or len(password) > 64:
        return respond(None, False, "craftfriends.auth.password_invalid")
    client_uuid = payload.get("uuid", "")
    if not isinstance(client_uuid, str):
        client_uuid = ""
    state = str(payload.get("state", "menu"))
    now = time.time()
    if op == "register":
        user = get_user(raw_me, create=True)
        key = user["name"].lower()
        if key in auths:
            return respond(None, False, "craftfriends.auth.name_taken", [user["name"]])
        salt = secrets.token_hex(16)
        token = secrets.token_urlsafe(32)
        auths[key] = {"salt": salt, "hash": password_hash(password, salt), "token": token,
                      "registeredAt": now, "uuid": client_uuid}
        failed_auth.pop(key, None)
    else:
        user = get_user(raw_me, create=False)
        if user is None or user["name"].lower() not in auths:
            return respond(None, False, "craftfriends.auth.no_account", [raw_me])
        key = user["name"].lower()
        failure = failed_auth.get(key)
        if failure and failure.get("until", 0) > now:
            wait = max(1, int(math.ceil(failure["until"] - now)))
            return respond(None, False, "craftfriends.auth.too_many_attempts", [wait])
        if failure is None or now - failure.get("first", 0) > LOGIN_FAIL_WINDOW:
            failure = {"count": 0, "first": now, "until": 0}
        rec = auths[key]
        stored_uuid = rec.get("uuid", "")
        if stored_uuid and client_uuid and not hmac.compare_digest(stored_uuid, client_uuid):
            return respond(None, False, "craftfriends.auth.uuid_mismatch")
        if not hmac.compare_digest(rec.get("hash", ""), password_hash(password, rec.get("salt", ""))):
            failure["count"] = int(failure.get("count", 0)) + 1
            if failure["count"] >= LOGIN_MAX_FAILURES:
                failure["count"] = 0
                failure["first"] = now
                failure["until"] = now + LOGIN_LOCK_SECONDS
                failed_auth[key] = failure
                return respond(None, False, "craftfriends.auth.too_many_attempts", [int(LOGIN_LOCK_SECONDS)])
            failed_auth[key] = failure
            return respond(None, False, "craftfriends.auth.bad_credentials")
        token = secrets.token_urlsafe(32)
        if not stored_uuid and client_uuid:
            rec["uuid"] = client_uuid
        rec["token"] = token
        auths[key] = rec
        failed_auth.pop(key, None)
    user["lastSeen"] = now
    if state in ("ingame", "menu"):
        user["state"] = state
    pubkey = payload.get("pubkey")
    if valid_pubkey(pubkey):
        user["pubkey"] = pubkey
    save_state()
    out = respond(user, True)
    out["token"] = token
    return out


def message_view(item):
    return {"id": item["id"], "author": item["from"], "text": item["text"], "at": item["at"]}


def messages_for(me_name, other_name=None):
    if other_name is None:
        items = [m for m in forum if m["scope"] == "public"]
    else:
        a, b = me_name.lower(), other_name.lower()
        items = [m for m in forum if m["scope"] == "dm" and
                 ((m["from"].lower() == a and m["to"].lower() == b) or
                  (m["from"].lower() == b and m["to"].lower() == a))]
    items.sort(key=lambda m: m["id"])
    return [message_view(m) for m in items[-MAX_FORUM_RETURNED:]]


def dm_messages_after(me_name, after_id):
    low = me_name.lower()
    items = [m for m in forum if m.get("scope") == "dm" and int(m["id"]) > after_id
             and (m["from"].lower() == low or m["to"].lower() == low)]
    items.sort(key=lambda m: int(m["id"]))
    return [message_view(m) for m in items[-MAX_FORUM_RETURNED:]]


def dm_last_id():
    return max((int(m["id"]) for m in forum if m.get("scope") == "dm"), default=0)


def handle_forum(me, op, payload):
    global next_message_id
    channel = payload.get("channel", "")
    if not isinstance(channel, str):
        channel = ""
    other = None
    if channel not in ("", "public", "公共频道"):
        other = get_user(channel)
        if other is None or not are_friends(me["name"], other["name"]):
            return respond(me, False, "craftfriends.forum.not_friends")
    if op == "forum_post":
        text = payload.get("text", "")
        if not isinstance(text, str):
            text = ""
        text = text.strip()
        if not text:
            return respond(me, False, "craftfriends.forum.message_empty")
        limit = MAX_ENCRYPTED_LENGTH if text.startswith(E2EE_PREFIX) else MAX_FORUM_LENGTH
        if len(text) > limit:
            return respond(me, False, "craftfriends.forum.too_long", [limit])
        changed = False
        item = {
            "id": next_message_id,
            "scope": "dm" if other is not None else "public",
            "from": me["name"],
            "to": other["name"] if other is not None else "",
            "text": text,
            "at": round(time.time(), 3),
        }
        forum.append(item)
        next_message_id += 1
        save_state()
        changed = True
        messages = messages_for(me["name"], other["name"] if other is not None else None)
        out = respond(me, True)
        out["messages"] = messages
        return out
    # forum_get
    messages = messages_for(me["name"], other["name"] if other is not None else None)
    out = respond(me, True)
    out["messages"] = messages
    return out


def handle_action(payload):
    op = str(payload.get("op", "")).strip().lower()
    raw_me = payload.get("me", "")
    raw_friend = payload.get("friend", "")
    state = str(payload.get("state", "menu"))

    if op in ("register", "login"):
        return handle_auth(op, payload)

    if not valid_name(raw_me):
        return respond(None, False, "craftfriends.msg.invalid_me")
    token = payload.get("token", "")
    if not token_valid(raw_me, token):
        return need_auth_response()
    auth_record = auths.get(raw_me.lower(), {})
    request_uuid = payload.get("uuid", "")
    if (isinstance(request_uuid, str) and request_uuid and auth_record.get("uuid")
            and not hmac.compare_digest(auth_record["uuid"], request_uuid)):
        return need_auth_response("craftfriends.auth.uuid_mismatch")
    me = get_user(raw_me)
    if me is None:
        return need_auth_response()
    me["lastSeen"] = time.time()
    if state in ("ingame", "menu"):
        me["state"] = state
    pubkey = payload.get("pubkey")
    if valid_pubkey(pubkey) and me.get("pubkey") != pubkey:
        me["pubkey"] = pubkey
        save_state()

    if op == "sync":
        out = respond(me, True)
        dm_after = payload.get("dmAfter", None)
        try:
            after_id = int(dm_after) if dm_after is not None else -1
        except (TypeError, ValueError):
            after_id = -1
        out["messages"] = dm_messages_after(me["name"], after_id) if after_id >= 0 else []
        out["dmLastId"] = dm_last_id()
        return out
    if op in ("forum_get", "forum_post"):
        return handle_forum(me, op, payload)

    if not valid_name(raw_friend):
        return respond(me, False, "craftfriends.msg.invalid_name")
    friend = get_user(raw_friend, create=True)
    if friend is None:
        return respond(me, False, "craftfriends.msg.unknown_player", [raw_friend])
    friend_name = friend["name"]
    my_name = me["name"]
    if my_name.lower() == friend_name.lower():
        return respond(me, False, "craftfriends.msg.self")

    changed = False
    if op == "add":
        if are_friends(my_name, friend_name):
            return respond(me, False, "craftfriends.msg.already_friends", [friend_name])
        idx_in, _ = find_request(friend_name, my_name)
        if idx_in is not None:
            if len(me["friends"]) >= MAX_FRIENDS:
                return respond(me, False, "craftfriends.msg.limit_self", [MAX_FRIENDS])
            if len(friend["friends"]) >= MAX_FRIENDS:
                return respond(me, False, "craftfriends.msg.limit_other", [friend_name, MAX_FRIENDS])
            remove_requests_between(my_name, friend_name)
            add_friendship(my_name, friend_name)
            save_state()
            return respond(me, True, "craftfriends.msg.request_accepted", [friend_name])
        idx_out, _ = find_request(my_name, friend_name)
        if idx_out is not None:
            return respond(me, False, "craftfriends.msg.already_sent", [friend_name])
        if len(me["friends"]) >= MAX_FRIENDS:
            return respond(me, False, "craftfriends.msg.limit_self", [MAX_FRIENDS])
        if len(friend["friends"]) >= MAX_FRIENDS:
            return respond(me, False, "craftfriends.msg.limit_other", [friend_name, MAX_FRIENDS])
        if outgoing_count(my_name) >= MAX_OUTGOING:
            return respond(me, False, "craftfriends.msg.limit_requests", [MAX_OUTGOING])
        requests.append({"from": my_name, "to": friend_name, "at": time.time()})
        changed = True
        key, args = "craftfriends.msg.request_sent", [friend_name]
    elif op == "accept":
        idx, _ = find_request(friend_name, my_name)
        if idx is None:
            if are_friends(my_name, friend_name):
                return respond(me, False, "craftfriends.msg.already_friends", [friend_name])
            return respond(me, False, "craftfriends.msg.no_request", [friend_name])
        if len(me["friends"]) >= MAX_FRIENDS:
            return respond(me, False, "craftfriends.msg.limit_self", [MAX_FRIENDS])
        if len(friend["friends"]) >= MAX_FRIENDS:
            return respond(me, False, "craftfriends.msg.limit_other", [friend_name, MAX_FRIENDS])
        remove_requests_between(my_name, friend_name)
        add_friendship(my_name, friend_name)
        changed = True
        key, args = "craftfriends.msg.request_accepted", [friend_name]
    elif op == "deny":
        idx, _ = find_request(friend_name, my_name)
        if idx is None:
            return respond(me, False, "craftfriends.msg.no_request", [friend_name])
        remove_request_index(idx)
        changed = True
        key, args = "craftfriends.msg.request_declined", [friend_name]
    elif op == "cancel":
        idx, _ = find_request(my_name, friend_name)
        if idx is None:
            return respond(me, False, "craftfriends.msg.no_outgoing_request", [friend_name])
        remove_request_index(idx)
        changed = True
        key, args = "craftfriends.msg.request_cancelled", [friend_name]
    elif op == "remove":
        if not are_friends(my_name, friend_name):
            return respond(me, False, "craftfriends.msg.not_friends", [friend_name])
        remove_friendship(my_name, friend_name)
        remove_requests_between(my_name, friend_name)
        changed = True
        key, args = "craftfriends.msg.removed", [friend_name]
    else:
        return respond(me, False, "craftfriends.msg.invalid_action")

    if changed:
        save_state()
    return respond(me, True, key, args)


class Handler(BaseHTTPRequestHandler):
    server_version = "CraftFriendsHub/1.1"

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path in ("/health", "/"):
            with LOCK:
                now = time.time()
                online = sum(1 for u in users.values() if now - float(u.get("lastSeen", 0)) <= PRESENCE_TIMEOUT)
                self._send_json(200, {"ok": True, "service": "CraftFriendsHub", "users": len(users),
                                      "registered": len(auths), "online": online,
                                      "pendingRequests": len(requests), "forumMessages": len(forum)})
        else:
            self._send_json(404, {"ok": False, "error": "not found"})

    def do_POST(self):
        if self.path != "/api/action":
            self._send_json(404, {"ok": False, "error": "not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 65536:
                raise ValueError("bad body length")
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            if not isinstance(payload, dict):
                raise ValueError("body is not an object")
        except Exception as exc:
            self._send_json(400, {"ok": False, "hasData": False, "needAuth": False,
                                  "key": "craftfriends.msg.hub_bad_request", "args": [], "error": str(exc)})
            return
        try:
            with LOCK:
                out = handle_action(payload)
            # Never log passwords or tokens; only the operation, player and result.
            log("%s me=%s ok=%s key=%s" %
                (str(payload.get("op", "?")), payload.get("me", "?"), out.get("ok"), out.get("key", "")))
            self._send_json(200, out)
        except Exception as exc:
            log("Unhandled error: %r" % (exc,))
            self._send_json(500, {"ok": False, "hasData": False, "needAuth": False,
                                  "key": "craftfriends.msg.hub_internal_error", "args": []})

    def log_message(self, fmt, *args):
        pass


def main():
    global DATA_FILE
    parser = argparse.ArgumentParser(description="CraftFriends LAN friend, auth and forum service")
    parser.add_argument("--host", default="0.0.0.0", help="bind address (default: all interfaces)")
    parser.add_argument("--port", type=int, default=25888, help="TCP port (default: 25888)")
    parser.add_argument("--data", default=DATA_FILE, help="path to friends-data.json")
    parser.add_argument("--cert", default=None, help="TLS certificate PEM (default: hub.crt next to this script)")
    parser.add_argument("--key", default=None, help="TLS private key PEM (default: hub.key next to this script)")
    parser.add_argument("--no-tls", action="store_true", help="serve plain HTTP (for local tests only)")
    args = parser.parse_args()
    DATA_FILE = args.data
    load_state()
    if not os.path.exists(DATA_FILE):
        save_state()
    cert_file = args.cert if args.cert is not None else os.path.join(BASE, "hub.crt")
    key_file = args.key if args.key is not None else os.path.join(BASE, "hub.key")
    use_tls = (not args.no_tls) and os.path.exists(cert_file) and os.path.exists(key_file)
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    if use_tls:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert_file, key_file)
        server.socket = context.wrap_socket(server.socket, server_side=True)
    log("CraftFriends Hub v1.1 listening on %s://%s:%d (data: %s)" % ("https" if use_tls else "http", args.host, args.port, DATA_FILE))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log("Shutting down")
    finally:
        with LOCK:
            save_state()
        server.server_close()


if __name__ == "__main__":
    main()
