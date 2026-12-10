"""Minimal client for Roku's External Control Protocol (ECP).

ECP is a plain HTTP API on port 8060 of every Roku device on your LAN.
On the Roku, enable it under:
  Settings > System > Advanced system settings > Control by mobile apps
  > Network access: Permissive (or Default on older firmware)
"""

from __future__ import annotations

import logging
import socket
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

log = logging.getLogger(__name__)

YOUTUBE_APP_ID = "837"  # YouTube's channel id on Roku


class RokuClient:
    def __init__(self, host: str, timeout: float = 2.0):
        self.base = f"http://{host}:8060"
        self.timeout = timeout

    def _request(self, method: str, path: str) -> bytes:
        req = urllib.request.Request(self.base + path, method=method, data=b"" if method == "POST" else None)
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            return resp.read()

    def keypress(self, key: str) -> None:
        """Send one remote key, e.g. Select, Right, Down, Back, Play."""
        self._request("POST", f"/keypress/{key}")
        log.debug("keypress %s", key)

    def active_app(self) -> tuple[str | None, str | None]:
        """Return (app_id, app_name) of the app on screen."""
        root = ET.fromstring(self._request("GET", "/query/active-app"))
        app = root.find("app")
        if app is None:
            return None, None
        return app.get("id"), (app.text or "").strip()

    def youtube_in_front(self) -> bool:
        try:
            app_id, _ = self.active_app()
            return app_id == YOUTUBE_APP_ID
        except (urllib.error.URLError, OSError, ET.ParseError) as exc:
            log.warning("active-app query failed: %s", exc)
            return False

    def media_player(self) -> str:
        """Raw XML from /query/media-player (useful for probing ad state)."""
        return self._request("GET", "/query/media-player").decode("utf-8", "replace")


def discover(timeout: float = 3.0) -> list[str]:
    """Find Roku devices on the LAN via SSDP. Returns a list of IPs."""
    msg = (
        "M-SEARCH * HTTP/1.1\r\n"
        "Host: 239.255.255.250:1900\r\n"
        'Man: "ssdp:discover"\r\n'
        "ST: roku:ecp\r\n\r\n"
    ).encode()
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.settimeout(timeout)
    sock.sendto(msg, ("239.255.255.250", 1900))
    found: set[str] = set()
    try:
        while True:
            data, _ = sock.recvfrom(1024)
            for line in data.decode(errors="ignore").splitlines():
                if line.lower().startswith("location:"):
                    url = line.split(":", 1)[1].strip()  # http://192.168.1.50:8060/
                    found.add(url.split("//")[1].split(":")[0])
    except socket.timeout:
        pass
    finally:
        sock.close()
    return sorted(found)
