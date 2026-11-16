#!/usr/bin/env python3
"""Exercise the production Phase 2 receiver with an isolated inbox and a pinned client."""

import argparse
from contextlib import closing
import hashlib
import http.client
import json
import queue
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import uuid
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
SOURCES = ROOT / "Sources" / "Flix"
FIXTURE = SOURCES / "Resources" / "Demo Screenshot.png"


def check(condition, message):
    if not condition:
        raise AssertionError(message)


class Harness:
    def __init__(self, executable, directory):
        self.process = subprocess.Popen(
            [executable, directory], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True
        )
        self.pending = queue.Queue()
        self.events = []

        def read_events():
            for line in self.process.stdout:
                self.pending.put(json.loads(line))
            self.pending.put(None)

        threading.Thread(target=read_events, daemon=True).start()

    def __enter__(self):
        return self

    def __exit__(self, exception_type, *_):
        self.process.stdin.close()
        try:
            self.process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.process.terminate()
            self.process.wait(timeout=5)
        self.process.stdout.close()
        if exception_type is None:
            check(self.process.returncode == 0, "Receiver did not stop cleanly")

    def command(self, command):
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()

    def wait(self, kind, predicate=lambda event: True, timeout=10):
        deadline = time.monotonic() + timeout
        while True:
            try:
                event = self.pending.get(timeout=max(0, deadline - time.monotonic()))
            except queue.Empty:
                raise AssertionError(f"Missing receiver event: {kind}") from None
            check(event is not None, f"Receiver exited waiting for event: {kind}")
            check(event["event"] != "unavailable", event.get("message", "Receiver unavailable"))
            self.events.append(event)
            if event["event"] == kind and predicate(event):
                return event

    def issue_code(self):
        self.command("pair")
        return self.wait("code")

    def preview_count(self, transfer_id):
        while True:
            try:
                event = self.pending.get_nowait()
            except queue.Empty:
                break
            check(event is not None, "Receiver exited while counting previews")
            self.events.append(event)
        return sum(
            event["event"] == "preview" and event["id"].lower() == transfer_id
            for event in self.events
        )


class Client:
    def __init__(self, code, lan):
        self.host = code["host"] if lan else "127.0.0.1"
        self.port = code["port"]
        self.fingerprint = code["certificateSHA256"]
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self.context.minimum_version = ssl.TLSVersion.TLSv1_2
        self.context.check_hostname = False
        self.context.verify_mode = ssl.CERT_NONE
        self.token = None

    def connect(self):
        connection = http.client.HTTPSConnection(self.host, self.port, context=self.context, timeout=8)
        connection.connect()
        digest = hashlib.sha256(connection.sock.getpeercert(binary_form=True)).hexdigest()
        if digest != self.fingerprint:
            connection.close()
            raise ssl.SSLError("Receiver certificate did not match the pairing pin")
        connection.auto_open = False
        return connection

    def request(self, method, path, body=None, *, trusted=True):
        headers = {}
        if isinstance(body, dict):
            body = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        if isinstance(body, bytes) and "Content-Type" not in headers:
            headers["Content-Type"] = "image/png" if path.endswith("/preview") else "application/octet-stream"
        if trusted and self.token is not None:
            headers["Authorization"] = "Bearer " + self.token
        with closing(self.connect()) as connection:
            connection.request(method, path, body, headers)
            response = connection.getresponse()
            data = response.read()
        return response.status, json.loads(data) if data else {}

    def start_original(self, path, original):
        connection = self.connect()
        connection.putrequest("PUT", path + "/original")
        connection.putheader("Authorization", "Bearer " + self.token)
        connection.putheader("Content-Type", "application/octet-stream")
        connection.putheader("Content-Length", str(len(original)))
        connection.endheaders()
        connection.send(original[: len(original) // 2])
        return connection


def answer(result, expected_status=200, *, state=None):
    status, body = result
    check(status == expected_status, f"Expected HTTP {expected_status}, got HTTP {status}")
    if state is not None:
        check(body.get("state") == state, f"Expected state {state}, got {body.get('state')}")
    return body


def wait_status(client, path, state):
    deadline = time.monotonic() + 6
    while time.monotonic() < deadline:
        body = answer(client.request("GET", path))
        if body["state"] == state:
            return body
        time.sleep(0.05)
    raise AssertionError(f"Transfer never reached state {state}")


def event_matches(transfer_id):
    return lambda event: event["id"].lower() == transfer_id


def transfer(original, digest=None):
    transfer_id = str(uuid.uuid4())
    path = "/v1/transfers/" + transfer_id
    metadata = {
        "name": "Original Screenshot.png",
        "byteCount": len(original),
        "sha256": digest if digest is not None else hashlib.sha256(original).hexdigest(),
    }
    return transfer_id, path, metadata


def pair(harness, client, code, approved):
    name = "Integration Sender"
    pairing = answer(client.request("POST", "/v1/pair", {"name": name, "secret": code["secret"]}),
                     202, state="pending")
    pairing_id = pairing["id"]
    path = "/v1/pair/" + pairing_id
    event = harness.wait("pairingRequest")
    check(event["id"] == pairing_id and event["name"] == name, "Mac approval request did not identify the sender")
    pending = answer(client.request("GET", path), state="pending")
    check("token" not in pending, "Pairing exposed a token before approval")
    harness.command(("approve " if approved else "deny ") + pairing_id)
    result = wait_status(client, path, "approved" if approved else "denied")
    answer(client.request("POST", "/v1/pair", {"name": name, "secret": code["secret"]}), 401)
    if approved:
        client.token = result["token"]
        event = harness.wait("devices", lambda event: bool(event["devices"]))
        return event["devices"][0]["id"]
    check("token" not in result, "An unapproved sender received a token")
    return None


def verify_pairing(harness, lan):
    port = harness.wait("listening")["port"]
    code = harness.issue_code()
    check(code["version"] == 1 and code["port"] == port, "Pairing payload does not identify the listener")
    check(code["expiresAt"] > time.time(), "Pairing payload is already expired")
    if lan:
        harness.command("discover " + code["certificateSHA256"])
        harness.wait("discovered")
        print("Bonjour advertised the receiver and its certificate fingerprint.")
    bad_pin = Client({**code, "certificateSHA256": "0" * 64}, lan)
    try:
        with closing(bad_pin.connect()):
            raise AssertionError("Client accepted a receiver that did not match the pairing pin")
    except ssl.SSLError as error:
        check("pairing pin" in str(error), "TLS failed before the pin was checked")

    client = Client(code, lan)
    pair(harness, client, code, approved=False)
    code = harness.issue_code()
    device_id = pair(harness, client, code, approved=True)
    print("Pinned HTTPS and explicit pairing approval and denial passed.")
    return client, device_id


def verify_transfer(harness, client, inbox, original, preview):
    untrusted_id, untrusted_path, untrusted_metadata = transfer(original)
    answer(client.request("POST", untrusted_path + "/offer", untrusted_metadata, trusted=False), 401)
    answer(client.request("PUT", untrusted_path + "/preview", preview, trusted=False), 401)

    transfer_id, path, metadata = transfer(original)
    matches = event_matches(transfer_id)
    answer(client.request("POST", path + "/offer", metadata), state="offered")
    check(harness.preview_count(transfer_id) == 0, "An offer opened a card before the preview")
    answer(client.request("PUT", path + "/preview", preview))
    harness.wait("preview", matches)
    check(not list(inbox.glob("*.png")), "The original was staged before upload")

    with closing(client.start_original(path, original)) as connection:
        progress = harness.wait("progress", lambda event: matches(event) and event["receivedBytes"] > 0)
        check(0 < progress["receivedBytes"] < progress["byteCount"], "Partial upload did not report progress")
        status = answer(client.request("GET", path), state="receiving")
        check(0 < status["receivedBytes"] < status["byteCount"], "Transfer status hid partial progress")
        check(len(list(inbox.glob("*.partial"))) == 1, "Receiver did not stream the upload into staging")
        check(not list(inbox.glob("*.png")), "A partial upload exposed an original")
        connection.sock.shutdown(socket.SHUT_WR)
    harness.wait("interrupted", matches)
    answer(client.request("GET", path), state="interrupted")
    check(not list(inbox.iterdir()), "Interrupted upload left a partial or exposed an original")

    answer(client.request("POST", path + "/offer", metadata))
    answer(client.request("PUT", path + "/preview", preview))
    answer(client.request("PUT", path + "/original", original), state="ready")
    event = harness.wait("ready", matches)
    result = Path(event["path"])
    check(result.read_bytes() == original, "Verified original differs from the sender fixture")
    check(list(inbox.glob("*.png")) == [result], "Retry or original created multiple temporary items")

    answer(client.request("POST", path + "/offer", metadata), state="ready")
    answer(client.request("PUT", path + "/preview", preview), state="ready")
    answer(client.request("PUT", path + "/original", original), state="ready")
    harness.command("dismiss " + transfer_id)
    harness.wait("removed", matches)
    check(harness.preview_count(untrusted_id) == 0, "Untrusted sender opened a card")
    check(harness.preview_count(transfer_id) == 1, "Retry or replay opened an extra card")
    check(not result.exists(), "Dismiss left its original in the inbox")
    print("Untrusted rejection, early preview, progress, interrupted retry, exact bytes and deduplication passed.")


def verify_cancel(harness, client, inbox, original, preview):
    transfer_id, path, metadata = transfer(original)
    matches = event_matches(transfer_id)
    answer(client.request("POST", path + "/offer", metadata))
    answer(client.request("PUT", path + "/preview", preview))
    harness.wait("preview", matches)
    with closing(client.start_original(path, original)):
        harness.wait("progress", lambda event: matches(event) and event["receivedBytes"] > 0)
        answer(client.request("DELETE", path), state="interrupted")
    harness.wait("interrupted", matches)
    check(not list(inbox.iterdir()), "Canceled upload left a partial or exposed an original")
    answer(client.request("PUT", path + "/original", original), state="ready")
    harness.wait("ready", matches)
    check(harness.preview_count(transfer_id) == 1, "Canceled import created a second card on retry")
    harness.command("dismiss " + transfer_id)
    harness.wait("removed", matches)
    print("Cancel removed the partial upload and preserved one retryable card.")


def verify_hash_and_revocation(harness, client, device_id, inbox, original, preview):
    transfer_id, path, metadata = transfer(original, digest="0" * 64)
    matches = event_matches(transfer_id)
    answer(client.request("POST", path + "/offer", metadata))
    answer(client.request("PUT", path + "/preview", preview))
    harness.wait("preview", matches)
    answer(client.request("PUT", path + "/original", original), 422)
    harness.wait("interrupted", matches)
    check(not list(inbox.iterdir()), "An unverified upload left a partial or exposed an original")

    harness.command("revoke " + device_id)
    harness.wait("devices", lambda event: not event["devices"])
    answer(client.request("GET", path), 401)
    fresh_id, fresh_path, fresh_metadata = transfer(original)
    answer(client.request("POST", fresh_path + "/offer", fresh_metadata), 401)
    answer(client.request("PUT", fresh_path + "/preview", preview), 401)
    check(harness.preview_count(fresh_id) == 0, "Revoked sender opened a new card")
    print("SHA-256 rejection and pairing revocation passed.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lan", action="store_true", help="use the Mac address in the pairing payload")
    args = parser.parse_args()
    source_files = [
        SOURCES / name for name in
        ("FlixReceiver.swift", "ReceiverHTTP.swift", "ReceiverIdentity.swift", "TemporaryInbox.swift")
    ]
    with tempfile.TemporaryDirectory(prefix="flix-receiver-test-") as temp:
        directory = Path(temp)
        executable = directory / "receiver"
        subprocess.run([
            "xcrun", "swiftc", "-swift-version", "6", "-O",
            *source_files, Path(__file__).with_name("receiver-harness.swift"), "-o", executable,
        ], check=True)
        inbox = directory / "inbox"
        original = FIXTURE.read_bytes()
        preview_path = directory / "preview.png"
        subprocess.run(
            ["sips", "-Z", "240", FIXTURE, "--out", preview_path],
            check=True, stdout=subprocess.DEVNULL,
        )
        preview = preview_path.read_bytes()
        with Harness(executable, directory) as harness:
            client, device_id = verify_pairing(harness, args.lan)
            verify_transfer(harness, client, inbox, original, preview)
            verify_cancel(harness, client, inbox, original, preview)
        with Harness(executable, directory) as harness:
            client.port = harness.wait("listening")["port"]
            code = harness.issue_code()
            check(code["certificateSHA256"] == client.fingerprint, "Receiver identity changed after restart")
            verify_hash_and_revocation(harness, client, device_id, inbox, original, preview)
        with Harness(executable, directory) as harness:
            client.port = harness.wait("listening")["port"]
            _, path, metadata = transfer(original)
            answer(client.request("POST", path + "/offer", metadata), 401)
        print("Receiver identity, pairing and revocation persisted across restart.")


if __name__ == "__main__":
    main()
