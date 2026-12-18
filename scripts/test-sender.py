#!/usr/bin/env python3
"""Pair a development sender and exercise Flix's local screenshot protocol."""

import argparse
from contextlib import closing
import getpass
import hashlib
import hmac
import http.client
import io
import json
import os
from pathlib import Path
import re
import shutil
import socket
import ssl
import subprocess
import sys
from tempfile import NamedTemporaryFile, TemporaryDirectory
import time
import uuid


DEFAULT_CREDENTIAL = Path.home() / ".config" / "flix-test-sender" / "device.json"
MAX_PREVIEW = 512 * 1024
MAX_ORIGINAL = 64 * 1024 * 1024
CHUNK = 64 * 1024


class SenderError(Exception):
    pass


class Receiver:
    def __init__(self, details, host=None, port=None):
        self.host = host or details["host"]
        self.port = port if port is not None else details["port"]
        self.pin = details["certificateSHA256"].lower()
        self.token = details.get("token")
        if (not isinstance(self.host, str) or not self.host.strip()
                or type(self.port) is not int or not 1 <= self.port <= 65535
                or not re.fullmatch(r"[0-9a-f]{64}", self.pin)):
            raise SenderError("Invalid receiver address or certificate fingerprint.")
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self.context.minimum_version = ssl.TLSVersion.TLSv1_2
        # Flix has a self-signed identity. Pin the exact leaf certificate on
        # the live socket before sending a request, pairing secret or token.
        self.context.check_hostname = False
        self.context.verify_mode = ssl.CERT_NONE

    def request(self, method, path, body=None, *, size=None, content_type=None, interrupt=None):
        if isinstance(body, dict):
            body = json.dumps(body, separators=(",", ":")).encode()
            content_type = "application/json"
        if isinstance(body, bytes):
            size = len(body)
        headers = {"Connection": "close", "Content-Length": str(size or 0)}
        if content_type:
            headers["Content-Type"] = content_type
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        with closing(http.client.HTTPSConnection(
            self.host, self.port, timeout=30, context=self.context,
        )) as connection:
            return self._request_on_connection(connection, method, path, headers, body, interrupt)

    def _request_on_connection(self, connection, method, path, headers, body, interrupt):
        connection.connect()
        observed = hashlib.sha256(connection.sock.getpeercert(binary_form=True)).hexdigest()
        if not hmac.compare_digest(observed, self.pin):
            raise SenderError("Receiver certificate does not match the pairing QR. No request was sent.")
        connection.auto_open = False
        if interrupt is not None:
            connection.putrequest(method, path)
            for name, value in headers.items():
                connection.putheader(name, value)
            connection.endheaders()
            remaining = interrupt
            while remaining:
                chunk = body.read(min(CHUNK, remaining))
                if not chunk:
                    raise SenderError("The original changed while sending.")
                connection.send(chunk)
                remaining -= len(chunk)
            return {"state": "interrupted locally"}
        connection.request(method, path, body=body, headers=headers)
        with connection.getresponse() as response:
            raw = response.read(65537)
            if len(raw) > 65536:
                raise SenderError("Receiver response exceeded 64 KiB.")
            if not 200 <= response.status < 300:
                raise SenderError(f"{method} {path} returned HTTP {response.status}: "
                                  f"{raw.decode(errors='replace')[:400]}")
            return json.loads(raw)


def save_credential(path, receiver, token):
    path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as tmp:
        filename = Path(tmp.name)
        try:
            json.dump({"host": receiver.host, "port": receiver.port,
                       "certificateSHA256": receiver.pin, "token": token}, tmp)
            tmp.close()
            filename.replace(path)
        finally:
            filename.unlink(missing_ok=True)


def pair(args):
    if args.pairing_file:
        raw = args.pairing_file.read_text() if str(args.pairing_file) != "-" else sys.stdin.read()
    else:
        raw = getpass.getpass("Paste copied Flix pairing details: ")
    details = json.loads(raw)
    if details["version"] != 1 or time.time() >= details["expiresAt"]:
        raise SenderError("Pairing details are expired or unsupported. Open a new QR code.")
    receiver = Receiver(details, args.host, args.port)
    result = receiver.request("POST", "/v1/pair", {"name": args.name, "secret": details["secret"]})
    pairing_id = result["id"]
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", pairing_id):
        raise SenderError("Receiver returned an invalid pairing ID.")
    print(f"Approve {args.name!r} in the Flix menu on the Mac.", flush=True)
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        result = receiver.request("GET", f"/v1/pair/{pairing_id}")
        if result["state"] == "approved":
            save_credential(args.credential, receiver, result["token"])
            print(f"Paired. Device credential saved to {args.credential}")
            return
        if result["state"] != "pending":
            raise SenderError(f"Pairing ended: {result['state']}.")
        time.sleep(1)
    raise SenderError("Pairing approval timed out. Open a new QR code and try again.")


def preview_bytes(args, size):
    if args.preview:
        with args.preview.open("rb") as preview:
            data = preview.read(MAX_PREVIEW + 1)
    elif shutil.which("sips"):
        with TemporaryDirectory(prefix="flix-preview-") as staging:
            output = Path(staging) / "preview.jpg"
            subprocess.run(
                ["sips", "-s", "format", "jpeg", "-s", "formatOptions", "75",
                 "-Z", "640", str(args.original.resolve()), "--out", str(output)],
                check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
            )
            with output.open("rb") as preview:
                data = preview.read(MAX_PREVIEW + 1)
    elif size <= MAX_PREVIEW:
        data = args.original.read_bytes()
    else:
        raise SenderError("Supply a small PNG or JPEG with --preview.")
    if not 0 < len(data) <= MAX_PREVIEW:
        raise SenderError("Preview must be between 1 byte and 512 KiB.")
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return data, "image/png"
    if data.startswith(b"\xff\xd8\xff"):
        return data, "image/jpeg"
    raise SenderError("Preview must be a PNG or JPEG.")


def send(args, receiver, path):
    with args.original.open("rb") as original:
        size = os.fstat(original.fileno()).st_size
        if not 0 < size <= MAX_ORIGINAL:
            raise SenderError("Original must be between 1 byte and 64 MiB.")
        if args.interrupt_after is not None and not 0 < args.interrupt_after < size:
            raise SenderError("--interrupt-after must be between 1 byte and the original size minus 1.")
        digest = hashlib.file_digest(original, "sha256").hexdigest()
        original.seek(0)
        preview, mime = preview_bytes(args, size) if args.preview or args.kind == "screenshot" else (b"", None)
        upload(args, receiver, path, original, args.original.name, size, digest, args.kind, preview, mime)


def upload(args, receiver, path, original, name, size, digest, kind, preview, mime):
    offer = {"name": name, "byteCount": size, "sha256": digest}
    if kind != "screenshot":
        offer["kind"] = kind
    if args.landing_x is not None:
        if not 0 <= args.landing_x <= 1:
            raise SenderError("--landing-x must be between 0 and 1.")
        offer["landingX"] = args.landing_x
    state = receiver.request("POST", f"{path}/offer", offer)["state"]
    if state in ("ready", "dismissed"):
        print(f"Transfer already {state}.")
        return
    state = receiver.request("PUT", f"{path}/preview", preview, content_type=mime)["state"]
    print(f"Preview accepted: {state}. Sending {size:,} original bytes…", flush=True)
    result = receiver.request("PUT", f"{path}/original", original, size=size,
                              content_type="application/octet-stream", interrupt=getattr(args, "interrupt_after", None))
    print(f"{result['state']}; source SHA-256: {digest}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--credential", type=Path, default=DEFAULT_CREDENTIAL)
    parser.add_argument("--host", help="Override the QR or saved hostname with a reachable LAN address.")
    parser.add_argument("--port", type=int, help="Override the QR or saved port.")
    commands = parser.add_subparsers(dest="command", required=True)
    pairing = commands.add_parser("pair", help="Pair using copied QR details and Mac approval.")
    pairing.add_argument("--name", default=f"Test sender ({socket.gethostname().split('.')[0]})")
    pairing.add_argument("--pairing-file", type=Path, help="Read pairing details from a file or '-' for stdin.")
    sending = commands.add_parser("send", help="Send a screenshot, MP4 video, PDF or TXT file.")
    sending.add_argument("original", type=Path)
    sending.add_argument("--kind", choices=("screenshot", "video", "document"), default="screenshot")
    sending.add_argument("--preview", type=Path, help="A small PNG or JPEG to display before the original is ready.")
    link = commands.add_parser("link", help="Send an HTTP or HTTPS link.")
    link.add_argument("url")
    for action in (sending, link):
        action.add_argument("--id", type=uuid.UUID, help="Reuse a transfer ID to retry or check idempotency.")
        action.add_argument("--landing-x", type=float, metavar="0–1", help="Aim horizontally, from left to right.")
    sending.add_argument("--interrupt-after", type=int, metavar="BYTES",
                         help="Disconnect after sending part of the original; then retry with the printed ID.")
    for command, help_text in (("status", "Inspect a transfer."), ("cancel", "Cancel a transfer.")):
        action = commands.add_parser(command, help=help_text)
        action.add_argument("id", type=uuid.UUID)
    args = parser.parse_args()
    try:
        if args.command == "pair":
            pair(args)
        else:
            receiver = Receiver(json.loads(args.credential.read_text()), args.host, args.port)
            transfer_id = args.id or uuid.uuid4()
            path = f"/v1/transfers/{transfer_id}"
            if args.command in ("send", "link"):
                print(f"Transfer ID: {transfer_id}", flush=True)
                if args.command == "send":
                    send(args, receiver, path)
                else:
                    original = args.url.encode()
                    if not 0 < len(original) <= 4096:
                        raise SenderError("Link must be between 1 byte and 4 KiB.")
                    upload(args, receiver, path, io.BytesIO(original), "Web Link", len(original),
                           hashlib.sha256(original).hexdigest(), "link", b"", None)
            else:
                print(json.dumps(receiver.request({"status": "GET", "cancel": "DELETE"}[args.command], path)))
    except (SenderError, OSError, ValueError, KeyError, TypeError, AttributeError,
            http.client.HTTPException, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Flix test sender: {error}\n")


if __name__ == "__main__":
    main()
