"""Minimal clients for ThingsBoard (standard library only): REST with JWT login, and an MQTT 3.1.1 publisher."""
from __future__ import annotations

import json
import os
import socket
import struct
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def load_config(path: str | None = None) -> dict:
    with open(path or os.path.join(HERE, "config.json"), encoding="utf-8") as f:
        return json.load(f)


def token_of(config: dict, device: str) -> str:
    """Returns the fixed access token of a device code: the configured prefix plus the lower-case code."""
    return config["tokenPrefix"] + device.lower()


class TbError(RuntimeError):
    def __init__(self, status: int, body: str):
        super().__init__(f"HTTP {status}: {body[:300]}")
        self.status = status
        self.body = body


class Rest:
    """ThingsBoard REST API as one user."""

    def __init__(self, url: str, email: str, password: str):
        self.url = url.rstrip("/")
        self.credentials = {"username": email, "password": password}
        self.login()

    def login(self) -> None:
        self.token = self._request("POST", "/api/auth/login", self.credentials, auth=False, retry=False)["token"]

    def _request(self, method: str, path: str, body=None, auth: bool = True, retry: bool = True):
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(self.url + path, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        if auth:
            req.add_header("X-Authorization", "Bearer " + self.token)
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                text = resp.read().decode("utf-8")
        except urllib.error.HTTPError as e:
            if e.code == 401 and auth and retry:
                self.login()
                return self._request(method, path, body, auth, retry=False)
            raise TbError(e.code, e.read().decode("utf-8", "replace")) from None
        if not text.strip():
            return None
        try:
            return json.loads(text)
        except json.JSONDecodeError:
            return text

    def get(self, path: str, **params):
        if params:
            path += ("&" if "?" in path else "?") + urllib.parse.urlencode(params, doseq=True)
        return self._request("GET", path)

    def post(self, path: str, body=None, **params):
        if params:
            path += ("&" if "?" in path else "?") + urllib.parse.urlencode(params)
        return self._request("POST", path, body if body is not None else {})

    def delete(self, path: str, **params):
        if params:
            path += ("&" if "?" in path else "?") + urllib.parse.urlencode(params)
        return self._request("DELETE", path)

    def page(self, path: str, page_size: int = 1000, **params) -> list:
        """All items of a paged endpoint."""
        items, page = [], 0
        while True:
            data = self.get(path, pageSize=page_size, page=page, **params)
            items += data["data"]
            if not data.get("hasNext"):
                return items
            page += 1


class Mqtt:
    """MQTT 3.1.1 publisher: CONNECT with the device token as user name, PUBLISH with QoS 1, wait for PUBACK."""

    def __init__(self, host: str, port: int, token: str, client_id: str, timeout: float = 10.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.packet_id = 0
        payload = _string(client_id) + _string(token)
        variable = _string("MQTT") + bytes([4, 0x80 | 0x02]) + struct.pack(">H", 60)  # protocol level 4; flags: user name, clean session; keep-alive 60 s
        self._send(0x10, variable + payload)
        kind, body = self._read()
        if kind != 0x20 or body[1] != 0:
            raise ConnectionError(f"MQTT connection refused (code {body[1] if len(body) > 1 else '?'}) — wrong token?")

    def publish(self, topic: str, payload: str) -> None:
        self.packet_id = self.packet_id % 65535 + 1
        self._send(0x32, _string(topic) + struct.pack(">H", self.packet_id) + payload.encode("utf-8"))
        while True:
            kind, body = self._read()
            if kind == 0x40 and struct.unpack(">H", body[:2])[0] == self.packet_id:
                return

    def close(self) -> None:
        try:
            self._send(0xE0, b"")
        finally:
            self.sock.close()

    def _send(self, header: int, body: bytes) -> None:
        length, n = b"", len(body)
        while True:
            byte, n = n % 128, n // 128
            length += bytes([byte | (0x80 if n else 0)])
            if not n:
                break
        self.sock.sendall(bytes([header]) + length + body)

    def _read(self) -> tuple[int, bytes]:
        header = self._exact(1)[0]
        multiplier, length = 1, 0
        while True:
            byte = self._exact(1)[0]
            length += (byte & 0x7F) * multiplier
            if not byte & 0x80:
                break
            multiplier *= 128
        return header & 0xF0, self._exact(length)

    def _exact(self, n: int) -> bytes:
        data = b""
        while len(data) < n:
            chunk = self.sock.recv(n - len(data))
            if not chunk:
                raise ConnectionError("MQTT connection closed")
            data += chunk
        return data


def _string(s: str) -> bytes:
    b = s.encode("utf-8")
    return struct.pack(">H", len(b)) + b
