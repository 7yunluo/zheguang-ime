#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""晢珖输入法云端词库同步服务。

只存密文：客户端用同步密码派生出的数据钥匙加密整个同步包，服务端拿不到数据钥匙，
也拿不到明文密码。账号认证只保存 auth_key 的 scrypt 哈希。

运行：
    python3 server.py
环境变量见 README.md。
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import sqlite3
import stat
import sys
import threading
import time
from collections import defaultdict, deque
from contextlib import contextmanager
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlparse

LOG = logging.getLogger("zheguang-sync")

USERNAME_RE = re.compile(r"^[^\s/\\]{1,64}$")
BACKUP_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
MAX_JSON_BYTES = 256 * 1024
MAX_NAME_CHARS = 4096
TOKEN_TTL_SECONDS = 7 * 24 * 60 * 60


def _b64decode(value: str) -> bytes:
    return base64.b64decode(value.encode("ascii"), validate=True)


def _b64encode(value: bytes) -> str:
    return base64.b64encode(value).decode("ascii")


def _now() -> int:
    """统一用毫秒时间戳，客户端 UI 与排序都按 Date(ms) 处理。"""
    return int(time.time() * 1000)


@dataclass(frozen=True)
class Config:
    data_dir: Path
    max_backup_bytes: int = 64 * 1024 * 1024
    max_manual_backups: int = 100
    max_total_bytes: int = 2 * 1024 * 1024 * 1024
    token_ttl: int = TOKEN_TTL_SECONDS
    trust_proxy: bool = False
    base_path: str = ""

    @classmethod
    def from_env(cls) -> "Config":
        data = Path(os.environ.get("ZG_SYNC_DATA", "./data")).resolve()
        return cls(
            data_dir=data,
            max_backup_bytes=int(os.environ.get("ZG_SYNC_MAX_BACKUP_BYTES", 64 * 1024 * 1024)),
            max_manual_backups=int(os.environ.get("ZG_SYNC_MAX_MANUAL_BACKUPS", 100)),
            max_total_bytes=int(os.environ.get("ZG_SYNC_MAX_TOTAL_BYTES", 2 * 1024 * 1024 * 1024)),
            token_ttl=int(os.environ.get("ZG_SYNC_TOKEN_TTL", TOKEN_TTL_SECONDS)),
            trust_proxy=os.environ.get("ZG_SYNC_TRUST_PROXY", "0") == "1",
            base_path=os.environ.get("ZG_SYNC_BASE_PATH", "").strip("/"),
        )


class ApiError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


class Store:
    """SQLite 元数据与磁盘密文文件。"""

    def __init__(self, config: Config):
        self.config = config
        self.config.data_dir.mkdir(parents=True, exist_ok=True)
        os.chmod(self.config.data_dir, stat.S_IRWXU)
        self.db_path = self.config.data_dir / "zheguang-sync.db"
        self.users_dir = self.config.data_dir / "users"
        self.users_dir.mkdir(parents=True, exist_ok=True)
        self._io_locks = [threading.RLock() for _ in range(64)]
        self._init_db()

    def _io_lock(self, user_id: int, backup_id: str) -> threading.RLock:
        return self._io_locks[(user_id * 131 + sum(ord(c) for c in backup_id)) & 63]

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(self.db_path, timeout=15)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA synchronous=NORMAL")
        connection.execute("PRAGMA foreign_keys=ON")
        return connection

    @contextmanager
    def _db(self):
        connection = self._connect()
        try:
            yield connection
            connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    def _init_db(self) -> None:
        with self._db() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.executescript(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                    kdf_salt TEXT NOT NULL,
                    auth_salt TEXT NOT NULL,
                    auth_hash TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS tokens (
                    token_hash TEXT PRIMARY KEY,
                    user_id INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS backups (
                    user_id INTEGER NOT NULL,
                    id TEXT NOT NULL,
                    slot TEXT NOT NULL,
                    name TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    size INTEGER NOT NULL,
                    sha256 TEXT NOT NULL,
                    PRIMARY KEY (user_id, id)
                );
                CREATE INDEX IF NOT EXISTS idx_tokens_user ON tokens(user_id);
                """
            )

    def user_dir(self, user_id: int) -> Path:
        path = self.users_dir / str(user_id)
        path.mkdir(parents=True, exist_ok=True)
        os.chmod(path, stat.S_IRWXU)
        return path

    def create_user(self, username: str, kdf_salt: str, auth_key: bytes) -> int:
        if not USERNAME_RE.match(username):
            raise ApiError(400, "账号名不合法")
        if len(auth_key) != 32:
            raise ApiError(400, "认证钥匙长度不对")
        auth_salt = secrets.token_bytes(16)
        auth_hash = hashlib.scrypt(
            auth_key,
            salt=auth_salt,
            n=2**14,
            r=8,
            p=1,
            dklen=32,
            maxmem=64 * 1024 * 1024,
        )
        try:
            with self._db() as db:
                cursor = db.execute(
                    "INSERT INTO users(username, kdf_salt, auth_salt, auth_hash, created_at) VALUES (?, ?, ?, ?, ?)",
                    (
                        username,
                        kdf_salt,
                        _b64encode(auth_salt),
                        _b64encode(auth_hash),
                        _now(),
                    ),
                )
                return int(cursor.lastrowid)
        except sqlite3.IntegrityError as error:
            raise ApiError(409, "账号已存在") from error

    def kdf_salt(self, username: str) -> str | None:
        with self._db() as db:
            row = db.execute(
                "SELECT kdf_salt FROM users WHERE username = ? COLLATE NOCASE",
                (username,),
            ).fetchone()
        return str(row["kdf_salt"]) if row else None

    def verify_user(self, username: str, auth_key: bytes) -> int | None:
        with self._db() as db:
            row = db.execute(
                "SELECT id, auth_salt, auth_hash FROM users WHERE username = ? COLLATE NOCASE",
                (username,),
            ).fetchone()
        if row is None:
            return None
        expected = _b64decode(row["auth_hash"])
        actual = hashlib.scrypt(
            auth_key,
            salt=_b64decode(row["auth_salt"]),
            n=2**14,
            r=8,
            p=1,
            dklen=32,
            maxmem=64 * 1024 * 1024,
        )
        return int(row["id"]) if hmac.compare_digest(actual, expected) else None

    def issue_token(self, user_id: int) -> tuple[str, int]:
        token = secrets.token_urlsafe(32)
        expires_at = _now() + self.config.token_ttl * 1000
        with self._db() as db:
            db.execute(
                "INSERT INTO tokens(token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                (hashlib.sha256(token.encode()).hexdigest(), user_id, expires_at),
            )
            db.execute("DELETE FROM tokens WHERE expires_at <= ?", (_now(),))
            # 每台设备每次同步都会换 token，只留最近 20 个，避免表越滚越大
            db.execute(
                "DELETE FROM tokens WHERE user_id = ? AND token_hash NOT IN "
                "(SELECT token_hash FROM tokens WHERE user_id = ? ORDER BY expires_at DESC LIMIT 20)",
                (user_id, user_id),
            )
        return token, expires_at

    def user_for_token(self, token: str) -> int | None:
        token_hash = hashlib.sha256(token.encode()).hexdigest()
        with self._db() as db:
            row = db.execute(
                "SELECT user_id FROM tokens WHERE token_hash = ? AND expires_at > ?",
                (token_hash, _now()),
            ).fetchone()
        return int(row["user_id"]) if row else None

    def list_backups(self, user_id: int) -> list[dict[str, Any]]:
        with self._db() as db:
            rows = db.execute(
                "SELECT id, slot, name, created_at, updated_at, size, sha256 "
                "FROM backups WHERE user_id = ? ORDER BY updated_at DESC",
                (user_id,),
            ).fetchall()
        return [dict(row) for row in rows]

    def backup_path(self, user_id: int, backup_id: str) -> Path:
        return self.user_dir(user_id) / f"{backup_id}.bin"

    def save_backup(
        self,
        user_id: int,
        backup_id: str,
        slot: str,
        name: str,
        data: bytes,
    ) -> dict[str, Any]:
        if slot not in ("auto", "manual", "clipboard"):
            raise ApiError(400, "备份类型不对")
        if not BACKUP_ID_RE.match(backup_id):
            raise ApiError(400, "备份 id 不合法")
        if slot == "auto" and backup_id != "auto" and not backup_id.startswith("auto-"):
            raise ApiError(400, "自动同步备份的 id 必须是 auto 或 auto-*")
        if slot == "clipboard" and backup_id != "clipboard":
            raise ApiError(400, "剪贴板同步 id 必须是 clipboard")
        if len(data) > self.config.max_backup_bytes:
            raise ApiError(413, "备份太大了")
        if not data:
            raise ApiError(400, "备份内容为空")
        if len(name) > MAX_NAME_CHARS:
            raise ApiError(400, "备份名太长了")
        with self._io_lock(user_id, backup_id), self._db() as db:
            existing = db.execute(
                "SELECT created_at FROM backups WHERE user_id = ? AND id = ?",
                (user_id, backup_id),
            ).fetchone()
            used = db.execute(
                "SELECT COALESCE(SUM(size), 0) AS total FROM backups WHERE user_id = ? AND id != ?",
                (user_id, backup_id),
            ).fetchone()["total"]
            if int(used) + len(data) > self.config.max_total_bytes:
                raise ApiError(413, "云端同步空间已满")
            if existing is None and slot == "manual":
                count = db.execute(
                    "SELECT COUNT(*) AS n FROM backups WHERE user_id = ? AND slot = 'manual'",
                    (user_id,),
                ).fetchone()["n"]
                if count >= self.config.max_manual_backups:
                    raise ApiError(409, "备份数量已达到上限")
            if existing is None and slot == "auto":
                auto_count = db.execute(
                    "SELECT COUNT(*) AS n FROM backups WHERE user_id = ? AND slot = 'auto'",
                    (user_id,),
                ).fetchone()["n"]
                if auto_count >= 300:
                    raise ApiError(409, "自动同步分片数量已达到上限")
            created_at = int(existing["created_at"]) if existing else _now()
            updated_at = _now()
            digest = hashlib.sha256(data).hexdigest()
            target = self.backup_path(user_id, backup_id)
            temp = target.with_name(f".{backup_id}.{os.getpid()}.{threading.get_ident()}.tmp")
            try:
                with temp.open("wb") as stream:
                    stream.write(data)
                    stream.flush()
                    os.fsync(stream.fileno())
                os.replace(temp, target)
            finally:
                temp.unlink(missing_ok=True)
            db.execute(
                "INSERT INTO backups(user_id, id, slot, name, created_at, updated_at, size, sha256) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(user_id, id) DO UPDATE SET slot=excluded.slot, name=excluded.name, "
                "updated_at=excluded.updated_at, size=excluded.size, sha256=excluded.sha256",
                (user_id, backup_id, slot, name, created_at, updated_at, len(data), digest),
            )
        return {
            "id": backup_id,
            "slot": slot,
            "name": name,
            "created_at": created_at,
            "updated_at": updated_at,
            "size": len(data),
            "sha256": digest,
        }

    def read_backup_meta_or_none(self, user_id: int, backup_id: str) -> dict[str, Any] | None:
        with self._db() as db:
            row = db.execute(
                "SELECT id, slot, name, created_at, updated_at, size, sha256 "
                "FROM backups WHERE user_id = ? AND id = ?",
                (user_id, backup_id),
            ).fetchone()
        return dict(row) if row is not None else None

    def read_backup_meta(self, user_id: int, backup_id: str) -> dict[str, Any]:
        meta = self.read_backup_meta_or_none(user_id, backup_id)
        if meta is None:
            raise ApiError(404, "备份不存在")
        return meta

    def read_backup(self, user_id: int, backup_id: str) -> tuple[bytes, dict[str, Any]]:
        with self._io_lock(user_id, backup_id):
            meta = self.read_backup_meta(user_id, backup_id)
            path = self.backup_path(user_id, backup_id)
            try:
                data = path.read_bytes()
            except FileNotFoundError as error:
                raise ApiError(404, "备份文件不存在") from error
            if len(data) != int(meta["size"]) or hashlib.sha256(data).hexdigest() != str(meta["sha256"]):
                raise ApiError(500, "备份文件不完整")
            return data, meta

    def delete_backup(self, user_id: int, backup_id: str) -> None:
        with self._io_lock(user_id, backup_id):
            with self._db() as db:
                deleted = db.execute(
                    "DELETE FROM backups WHERE user_id = ? AND id = ?",
                    (user_id, backup_id),
                ).rowcount
            if not deleted:
                raise ApiError(404, "备份不存在")
            self.backup_path(user_id, backup_id).unlink(missing_ok=True)


class RateLimiter:
    """登录失败限流，按 IP + 账号记最近十分钟。"""

    def __init__(self, limit: int = 20, window: int = 600):
        self.limit = limit
        self.window = window
        self._lock = threading.Lock()
        self._events: dict[tuple[str, str], deque[float]] = defaultdict(deque)

    def check(self, ip: str, username: str) -> None:
        key = (ip, username.lower())
        now = time.monotonic()
        with self._lock:
            events = self._events[key]
            while events and now - events[0] > self.window:
                events.popleft()
            if len(events) >= self.limit:
                raise ApiError(429, "尝试次数太多，稍后再试")

    def fail(self, ip: str, username: str) -> None:
        key = (ip, username.lower())
        with self._lock:
            if len(self._events) > 10_000:
                self._events.clear()
            self._events[key].append(time.monotonic())

    def clear(self, ip: str, username: str) -> None:
        with self._lock:
            self._events.pop((ip, username.lower()), None)


class ClipboardNotifier:
    """按账号唤醒正在等待剪贴板更新的长轮询连接。"""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._channels: dict[int, list[Any]] = {}

    def notify(self, user_id: int) -> None:
        with self._lock:
            entry = self._channels.get(user_id)
            cond = entry[0] if entry is not None else None
        if cond is not None:
            with cond:
                cond.notify_all()

    def notify_all(self) -> None:
        with self._lock:
            conds = [entry[0] for entry in self._channels.values()]
        for cond in conds:
            with cond:
                cond.notify_all()

    def wait_until(self, user_id: int, timeout_sec: float, check_fn):
        hit = check_fn()
        if hit is not None:
            return hit
        with self._lock:
            entry = self._channels.get(user_id)
            if entry is None:
                entry = [threading.Condition(), 0]
                self._channels[user_id] = entry
            entry[1] += 1
            cond = entry[0]
        try:
            deadline = time.monotonic() + timeout_sec
            with cond:
                while True:
                    hit = check_fn()
                    if hit is not None:
                        return hit
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        return None
                    cond.wait(remaining)
        finally:
            with self._lock:
                cur = self._channels.get(user_id)
                if cur is not None:
                    cur[1] -= 1
                    if cur[1] <= 0:
                        self._channels.pop(user_id, None)


def make_handler(
    store: Store,
    limiter: RateLimiter,
    notifier: ClipboardNotifier | None = None,
) -> type[BaseHTTPRequestHandler]:
    clipboard_notifier = notifier or ClipboardNotifier()
    class Handler(BaseHTTPRequestHandler):
        server_version = "ZheGuangSync/1.0"
        protocol_version = "HTTP/1.1"
        timeout = 70

        def log_error(self, fmt: str, *args: Any) -> None:
            if args and isinstance(args[0], TimeoutError):
                return
            LOG.warning("%s - " + fmt, self.address_string(), *args)

        def log_message(self, fmt: str, *args: Any) -> None:
            LOG.info("%s - %s", self.address_string(), fmt % args)

        def do_OPTIONS(self) -> None:  # noqa: N802
            self.send_response(HTTPStatus.NO_CONTENT)
            self.send_header("Allow", "GET, POST, PUT, DELETE, OPTIONS")
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_GET(self) -> None:  # noqa: N802
            self._dispatch("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._dispatch("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._dispatch("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._dispatch("DELETE")

        # ---------- 路由 ----------

        def _dispatch(self, method: str) -> None:
            try:
                path = self._path()
                if method == "GET" and path == "/health":
                    self._json(200, {"ok": True})
                    return
                if method == "POST" and path == "/api/v1/register":
                    self._register()
                    return
                if method == "POST" and path == "/api/v1/login":
                    self._login()
                    return
                if method == "GET" and path == "/api/v1/salt":
                    self._salt()
                    return
                if method == "GET" and path == "/api/v1/clipboard/wait":
                    self._clipboard_wait()
                    return
                if path == "/api/v1/backups":
                    if method != "GET":
                        raise ApiError(405, "方法不支持")
                    self._list_backups()
                    return
                if path.startswith("/api/v1/backups/"):
                    backup_id = path.removeprefix("/api/v1/backups/")
                    if not backup_id or "/" in backup_id:
                        raise ApiError(404, "接口不存在")
                    self._backup(method, backup_id)
                    return
                raise ApiError(404, "接口不存在")
            except ApiError as error:
                self._json(error.status, {"error": error.message})
            except (BrokenPipeError, ConnectionResetError):
                pass
            except Exception:  # noqa: BLE001
                LOG.exception("请求处理失败")
                self._json(500, {"error": "服务器内部错误"})

        def _path(self) -> str:
            path = urlparse(self.path).path
            base = store.config.base_path
            if base:
                prefix = "/" + base
                if path == prefix:
                    return "/"
                if path.startswith(prefix + "/"):
                    path = path[len(prefix):]
            return path or "/"

        def _register(self) -> None:
            body = self._read_json()
            username = str(body.get("username", "")).strip()
            kdf_salt = str(body.get("kdf_salt", ""))
            auth_key = str(body.get("auth_key", ""))
            try:
                salt_bytes = _b64decode(kdf_salt)
                key_bytes = _b64decode(auth_key)
            except Exception as error:  # noqa: BLE001
                raise ApiError(400, "参数格式不对") from error
            if len(salt_bytes) != 16:
                raise ApiError(400, "派生盐长度不对")
            user_id = store.create_user(username, kdf_salt, key_bytes)
            token, expires_at = store.issue_token(user_id)
            self._json(201, {"token": token, "expires_at": expires_at})

        def _salt(self) -> None:
            query = parse_qs(urlparse(self.path).query)
            username = (query.get("username") or [""])[0].strip()
            if not username:
                raise ApiError(400, "缺少账号名")
            salt = store.kdf_salt(username)
            if salt is None:
                raise ApiError(404, "账号不存在")
            self._json(200, {"kdf_salt": salt})

        def _login(self) -> None:
            body = self._read_json()
            username = str(body.get("username", "")).strip()
            auth_key = str(body.get("auth_key", ""))
            ip = self._client_ip()
            limiter.check(ip, username)
            try:
                key_bytes = _b64decode(auth_key)
            except Exception as error:  # noqa: BLE001
                raise ApiError(400, "参数格式不对") from error
            user_id = store.verify_user(username, key_bytes)
            if user_id is None:
                limiter.fail(ip, username)
                raise ApiError(401, "账号或密码不正确")
            limiter.clear(ip, username)
            token, expires_at = store.issue_token(user_id)
            self._json(200, {"token": token, "expires_at": expires_at})

        def _list_backups(self) -> None:
            user_id = self._auth_user()
            self._json(200, {"backups": store.list_backups(user_id)})

        def _clipboard_wait(self) -> None:
            user_id = self._auth_user()
            query = parse_qs(urlparse(self.path).query)
            since = (query.get("since") or [""])[0].strip()
            raw_timeout = (query.get("timeout") or ["30"])[0]
            try:
                timeout = max(1, min(55, int(raw_timeout)))
            except ValueError:
                timeout = 30

            def check_updated():
                meta = store.read_backup_meta_or_none(user_id, "clipboard")
                if meta is not None and meta["sha256"] != since:
                    return meta
                return None

            hit = clipboard_notifier.wait_until(user_id, float(timeout), check_updated)
            if hit is None:
                self.send_response(HTTPStatus.NO_CONTENT)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            data, meta = store.read_backup(user_id, "clipboard")
            etag = meta["sha256"]
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("ETag", f'"{etag}"')
            self.send_header("X-ZG-Name", meta["name"])
            self.send_header("X-ZG-Slot", meta["slot"])
            self.send_header("X-ZG-Created", str(meta["created_at"]))
            self.send_header("X-ZG-Sha256", etag)
            self.end_headers()
            self.wfile.write(data)

        def _backup(self, method: str, backup_id: str) -> None:
            user_id = self._auth_user()
            if method == "GET":
                meta = store.read_backup_meta(user_id, backup_id)
                etag = meta["sha256"]
                if self._matches_etag(self.headers.get("If-None-Match", ""), etag):
                    self.send_response(HTTPStatus.NOT_MODIFIED)
                    self.send_header("ETag", f'"{etag}"')
                    self.send_header("X-ZG-Sha256", etag)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                data, meta = store.read_backup(user_id, backup_id)
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("ETag", f'"{etag}"')
                self.send_header("X-ZG-Name", meta["name"])
                self.send_header("X-ZG-Slot", meta["slot"])
                self.send_header("X-ZG-Created", str(meta["created_at"]))
                self.send_header("X-ZG-Sha256", etag)
                self.end_headers()
                self.wfile.write(data)
                return
            if method == "PUT":
                slot = self.headers.get("X-ZG-Slot", "manual")
                name = self.headers.get("X-ZG-Name", "")
                data = self._read_body(store.config.max_backup_bytes)
                result = store.save_backup(user_id, backup_id, slot, name, data)
                if backup_id == "clipboard":
                    clipboard_notifier.notify(user_id)
                self._json(200, result)
                return
            if method == "DELETE":
                store.delete_backup(user_id, backup_id)
                self._json(200, {"ok": True})
                return
            raise ApiError(405, "方法不支持")

        # ---------- 工具 ----------

        def _auth_user(self) -> int:
            header = self.headers.get("Authorization", "")
            if not header.startswith("Bearer "):
                raise ApiError(401, "需要登录")
            token = header.removeprefix("Bearer ").strip()
            user_id = store.user_for_token(token)
            if user_id is None:
                raise ApiError(401, "登录已过期")
            return user_id

        def _read_json(self) -> dict[str, Any]:
            data = self._read_body(MAX_JSON_BYTES)
            try:
                parsed = json.loads(data.decode("utf-8"))
            except Exception as error:  # noqa: BLE001
                raise ApiError(400, "JSON 格式不对") from error
            if not isinstance(parsed, dict):
                raise ApiError(400, "JSON 必须是对象")
            return parsed

        def _read_body(self, limit: int) -> bytes:
            length_header = self.headers.get("Content-Length")
            if length_header is None:
                raise ApiError(411, "缺少 Content-Length")
            try:
                length = int(length_header)
            except ValueError as error:
                raise ApiError(400, "Content-Length 不合法") from error
            if length < 0 or length > limit:
                raise ApiError(413, "请求体太大了")
            data = self.rfile.read(length)
            if len(data) != length:
                raise ApiError(400, "请求体不完整")
            return data

        @staticmethod
        def _matches_etag(header: str, expected: str) -> bool:
            if not header or not expected:
                return False
            for raw_tag in header.split(","):
                tag = raw_tag.strip()
                if tag.startswith("W/"):
                    tag = tag[2:].strip()
                if len(tag) >= 2 and tag.startswith('"') and tag.endswith('"'):
                    tag = tag[1:-1]
                if tag == expected:
                    return True
            return False

        def _client_ip(self) -> str:
            if store.config.trust_proxy:
                forwarded = self.headers.get("X-Forwarded-For", "")
                if forwarded:
                    return forwarded.split(",")[0].strip()
            return self.client_address[0]

        def _json(self, status: int, payload: dict[str, Any]) -> None:
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    return Handler


def make_server(host: str, port: int, store: Store) -> ThreadingHTTPServer:
    limiter = RateLimiter()
    notifier = ClipboardNotifier()
    handler = make_handler(store, limiter, notifier)
    server = ThreadingHTTPServer((host, port), handler)
    server.daemon_threads = True
    return server


def main() -> int:
    logging.basicConfig(
        level=os.environ.get("ZG_SYNC_LOG_LEVEL", "INFO"),
        format="%(asctime)s %(levelname)s %(message)s",
    )
    config = Config.from_env()
    store = Store(config)
    host = os.environ.get("ZG_SYNC_HOST", "0.0.0.0")
    port = int(os.environ.get("ZG_SYNC_PORT", "8787"))
    server = make_server(host, port, store)
    LOG.info("晢珖同步服务在 %s:%s，数据目录 %s", host, port, config.data_dir)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        LOG.info("收到中断，退出")
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
