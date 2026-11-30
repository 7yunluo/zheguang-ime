#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""云端同步服务的接口测试，只用标准库。"""

from __future__ import annotations

import base64
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import server  # noqa: E402


class SyncServerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.config = server.Config(
            data_dir=Path(self.temp.name),
            max_backup_bytes=1024 * 1024,
            max_manual_backups=2,
        )
        self.store = server.Store(self.config)
        self.httpd = server.make_server("127.0.0.1", 0, self.store)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.httpd.server_address[1]}"

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=5)
        self.temp.cleanup()

    def call(self, method: str, path: str, *, body=None, headers=None, raw=False):
        data = None
        request_headers = dict(headers or {})
        if body is not None:
            if isinstance(body, (dict, list)):
                data = json.dumps(body).encode()
                request_headers.setdefault("Content-Type", "application/json")
            else:
                data = body
        request = urllib.request.Request(
            self.base + path,
            data=data,
            method=method,
            headers=request_headers,
        )
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                payload = response.read()
                if raw:
                    return response.status, payload, response.headers
                return response.status, json.loads(payload or b"{}"), response.headers
        except urllib.error.HTTPError as error:
            try:
                payload = error.read()
                if raw:
                    return error.code, payload, error.headers
                return error.code, json.loads(payload or b"{}"), error.headers
            finally:
                error.close()

    def register(self, username="七七", password_key=b"k" * 32):
        salt = base64.b64encode(b"s" * 16).decode()
        auth_key = base64.b64encode(password_key).decode()
        status, body, _ = self.call(
            "POST",
            "/api/v1/register",
            body={"username": username, "kdf_salt": salt, "auth_key": auth_key},
        )
        self.assertEqual(201, status, body)
        return body["token"], auth_key

    def test_health_and_register_login(self):
        status, body, _ = self.call("GET", "/health")
        self.assertEqual(200, status)
        self.assertTrue(body["ok"])

        token, auth_key = self.register()
        self.assertTrue(token)

        status, body, _ = self.call("GET", "/api/v1/salt?username=%E4%B8%83%E4%B8%83")
        self.assertEqual(200, status, body)
        self.assertEqual(base64.b64encode(b"s" * 16).decode(), body["kdf_salt"])

        status, body, _ = self.call(
            "POST", "/api/v1/login", body={"username": "七七", "auth_key": auth_key}
        )
        self.assertEqual(200, status, body)
        self.assertTrue(body["token"])

        status, body, _ = self.call(
            "POST",
            "/api/v1/register",
            body={
                "username": "七七",
                "kdf_salt": base64.b64encode(b"s" * 16).decode(),
                "auth_key": auth_key,
            },
        )
        self.assertEqual(409, status, body)

        status, body, _ = self.call(
            "POST",
            "/api/v1/login",
            body={"username": "七七", "auth_key": base64.b64encode(b"x" * 32).decode()},
        )
        self.assertEqual(401, status, body)

    def test_backup_roundtrip_and_list(self):
        token, _ = self.register()
        headers = {
            "Authorization": f"Bearer {token}",
            "X-ZG-Slot": "auto",
            "X-ZG-Name": "opaque-encrypted-name",
        }
        data = b"encrypted-zip-bytes"
        status, body, _ = self.call("PUT", "/api/v1/backups/auto", body=data, headers=headers)
        self.assertEqual(200, status, body)
        self.assertEqual(len(data), body["size"])

        status, body, _ = self.call("GET", "/api/v1/backups", headers={"Authorization": f"Bearer {token}"})
        self.assertEqual(200, status)
        self.assertEqual(1, len(body["backups"]))
        self.assertEqual("auto", body["backups"][0]["id"])
        self.assertEqual("opaque-encrypted-name", body["backups"][0]["name"])

        status, raw, response_headers = self.call(
            "GET",
            "/api/v1/backups/auto",
            headers={"Authorization": f"Bearer {token}"},
            raw=True,
        )
        self.assertEqual(200, status)
        self.assertEqual(data, raw)
        self.assertEqual("auto", response_headers["X-ZG-Slot"])

        status, body, _ = self.call(
            "DELETE",
            "/api/v1/backups/auto",
            headers={"Authorization": f"Bearer {token}"},
        )
        self.assertEqual(200, status, body)

        status, body, _ = self.call("GET", "/api/v1/backups", headers={"Authorization": f"Bearer {token}"})
        self.assertEqual([], body["backups"])

    def test_manual_backup_limit(self):
        token, _ = self.register()
        headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "manual"}
        for index in range(2):
            status, body, _ = self.call(
                "PUT", f"/api/v1/backups/manual-{index}", body=b"x", headers=headers
            )
            self.assertEqual(200, status, body)
        status, body, _ = self.call("PUT", "/api/v1/backups/manual-3", body=b"x", headers=headers)
        self.assertEqual(409, status, body)

    def test_auth_required(self):
        status, body, _ = self.call("GET", "/api/v1/backups")
        self.assertEqual(401, status, body)
        status, body, _ = self.call("GET", "/api/v1/backups/auto")
        self.assertEqual(401, status, body)

    def test_auto_id_is_fixed(self):
        token, _ = self.register()
        headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "auto"}
        status, body, _ = self.call("PUT", "/api/v1/backups/other", body=b"x", headers=headers)
        self.assertEqual(400, status, body)
        status, body, _ = self.call("PUT", "/api/v1/backups/auto-learned", body=b"shard", headers=headers)
        self.assertEqual(200, status, body)
        self.assertEqual("auto", body["slot"])

    def test_oversized_backup_rejected(self):
        token, _ = self.register()
        headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "manual"}
        status, body, _ = self.call(
            "PUT",
            "/api/v1/backups/big",
            body=b"x" * (self.config.max_backup_bytes + 1),
            headers=headers,
        )
        self.assertEqual(413, status, body)

    def test_clipboard_slot_and_etag_304(self):
        token, _ = self.register()
        headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "clipboard"}
        status, body, _ = self.call("PUT", "/api/v1/backups/other", body=b"clip", headers=headers)
        self.assertEqual(400, status, body)

        status, body, _ = self.call("PUT", "/api/v1/backups/clipboard", body=b"clip-v1", headers=headers)
        self.assertEqual(200, status, body)
        self.assertEqual("clipboard", body["slot"])
        etag = body["sha256"]

        status, raw, resp_headers = self.call(
            "GET",
            "/api/v1/backups/clipboard",
            headers={"Authorization": f"Bearer {token}"},
            raw=True,
        )
        self.assertEqual(200, status)
        self.assertEqual(b"clip-v1", raw)
        self.assertEqual(f'"{etag}"', resp_headers["ETag"])

        status, raw, _ = self.call(
            "GET",
            "/api/v1/backups/clipboard",
            headers={"Authorization": f"Bearer {token}", "If-None-Match": f'"{etag}"'},
            raw=True,
        )
        self.assertEqual(304, status)
        self.assertEqual(b"", raw)

        # 不占手动备份上限
        manual_headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "manual"}
        for index in range(2):
            status, body, _ = self.call(
                "PUT", f"/api/v1/backups/manual-{index}", body=b"x", headers=manual_headers
            )
            self.assertEqual(200, status, body)

    def test_clipboard_long_poll_wait(self):
        token, _ = self.register()
        headers = {"Authorization": f"Bearer {token}", "X-ZG-Slot": "clipboard"}
        status, body, _ = self.call("PUT", "/api/v1/backups/clipboard", body=b"v1", headers=headers)
        self.assertEqual(200, status, body)
        etag1 = body["sha256"]

        # 未变化时超时返回 204（零正文流量）
        status, raw, _ = self.call(
            "GET",
            f"/api/v1/clipboard/wait?since={etag1}&timeout=1",
            headers={"Authorization": f"Bearer {token}"},
            raw=True,
        )
        self.assertEqual(204, status)
        self.assertEqual(b"", raw)

        # 长轮询期间另一端写入，应立刻唤醒返回 200 与最新字节
        def push_later():
            import time

            time.sleep(0.15)
            self.call("PUT", "/api/v1/backups/clipboard", body=b"v2-realtime", headers=headers)

        worker = threading.Thread(target=push_later, daemon=True)
        worker.start()
        status, raw, resp_headers = self.call(
            "GET",
            f"/api/v1/clipboard/wait?since={etag1}&timeout=5",
            headers={"Authorization": f"Bearer {token}"},
            raw=True,
        )
        worker.join(timeout=2)
        self.assertEqual(200, status)
        self.assertEqual(b"v2-realtime", raw)
        self.assertTrue(resp_headers["X-ZG-Sha256"])
        self.assertNotEqual(etag1, resp_headers["X-ZG-Sha256"])

    def test_total_quota_and_concurrent_read_write(self):
        small_dir = tempfile.TemporaryDirectory()
        self.addCleanup(small_dir.cleanup)
        small_store = server.Store(
            server.Config(
                data_dir=Path(small_dir.name),
                max_backup_bytes=64,
                max_total_bytes=80,
            )
        )
        uid = small_store.create_user("quota", base64.b64encode(b"s" * 16).decode(), b"k" * 32)
        small_store.save_backup(uid, "m1", "manual", "n1", b"a" * 50)
        with self.assertRaises(server.ApiError) as exc:
            small_store.save_backup(uid, "m2", "manual", "n2", b"b" * 40)
        self.assertEqual(413, exc.exception.status)
        small_store.delete_backup(uid, "m1")

        # 并发读写同一 backup_id 不得出现 meta 与字节不匹配的 500
        import hashlib

        errors = []
        stop = threading.Event()

        def writer():
            for i in range(60):
                payload = f"payload-{i:04d}-{i % 7}".encode() * 3
                try:
                    small_store.save_backup(uid, "clipboard", "clipboard", "clip", payload)
                except Exception as exc_err:  # noqa: BLE001
                    errors.append(exc_err)
            stop.set()

        def reader():
            while not stop.is_set():
                try:
                    data, meta = small_store.read_backup(uid, "clipboard")
                    self.assertEqual(meta["sha256"], hashlib.sha256(data).hexdigest())
                except server.ApiError as api_err:
                    if api_err.status != 404:
                        errors.append(api_err)
                except Exception as exc_err:  # noqa: BLE001
                    errors.append(exc_err)

        t_w = threading.Thread(target=writer)
        t_r = threading.Thread(target=reader)
        t_w.start()
        t_r.start()
        t_w.join(timeout=5)
        t_r.join(timeout=5)
        self.assertEqual([], errors)


if __name__ == "__main__":
    unittest.main()
