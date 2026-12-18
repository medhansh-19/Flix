# Flix receiver protocol, v1

The Mac publishes `_flix._tcp` through Bonjour on the local link. Use the
resolved host and port, or a reachable LAN address from manual setup. Match a
known receiver by the `certificateSHA256` TXT field, then verify the TLS pin.
TXT records and display names are discovery hints. Resolve the service again
after a restart or network change, since the port and address can change.

The receiver serves HTTPS with TLS 1.2 or later and HTTP/1.1. It uses one
request per connection. Send an explicit `Content-Length` for request bodies.
Responses contain JSON; errors have an `error` message. The certificate is
self-signed. Before sending a pairing secret or device credential, compare the
SHA-256 hash of the peer's DER leaf certificate to the expected lowercase hex
fingerprint on that same TLS connection.

## Optional private internet route

With Internet Transfer enabled, the Mac also accepts transfer requests on
`127.0.0.1:45839`, which can be forwarded privately with Tailscale Serve in TCP
mode. TCP forwarding preserves the Mac TLS connection, certificate pin and
paired device credential. Only `/v1/transfers/` routes are available on this
listener. Both listeners use the same journal and transfer IDs.

## Pair

1. Read the QR JSON: `version`, `host`, `port`, `certificateSHA256`,
   `secret`, and `expiresAt` (Unix seconds). Version 1 pairing codes expire
   after two minutes and can create one request.
2. Send `POST /v1/pair` with JSON `{"name":"Pixel","secret":"…"}`. HTTP 202
   returns an opaque `id` and `state: "pending"`.
3. Poll `GET /v1/pair/{id}` while the Mac user decides. Only the
   `"approved"` response includes a `token`. Treat the polling ID as a
   temporary secret. A denied or expired request needs a new pairing code.
4. Store the token with the receiver fingerprint. The user can revoke it on
   the Mac. Use `Authorization: Bearer <token>` on all transfer requests.

## Offer, preview, and upload

Create a UUID per item and keep it with the source and its metadata until the
transfer settles. Routes below are relative to `/v1/transfers/{uuid}`.

| Request | Body | Behavior |
| --- | --- | --- |
| `POST /offer` | JSON with `name`, `byteCount`, and lowercase hex `sha256` | Accepts the offer without opening a card. |
| `PUT /preview` | PNG or JPEG, up to 512 KiB | Lands the small image on the Mac, before the original is ready. |
| `PUT /original` | Unchanged bytes, up to 2 GiB per file | Streams the file to temporary storage. Size must match the offer. The Mac verifies SHA-256 and validates screenshot metadata before the card can export. |
| `GET` | Empty | Returns `state`, `receivedBytes`, and `byteCount`. |
| `DELETE` | Empty | Cancels a receiving upload. It can be retried with the same ID. |

The states are `offered`, `receiving`, `interrupted`, `ready`, and
`dismissed`. A disconnect or cancel deletes the partial original. Retry from
byte zero with the same transfer ID and metadata. If the receiver already
reports `ready`, the sender can stop. Dismissing a card ends that arrival.
Use a new UUID only for a deliberate new send. Transfer state, previews and verified-original references are journaled locally across launches. On restart, incomplete uploads become interrupted and partial files are discarded; a retained original is size/hash checked before Ready is restored. The TLS identity and device credentials also persist.

## Mac arrival extensions (Phase 4)

Offers may additionally contain `kind` (`screenshot`, `link`, `video`,
`document`, or `text`) and `landingX` (a finite number from 0, left, to 1, right).
Omitting `kind` keeps the screenshot contract above. Omitting `landingX`
lands at the right edge, as before. Retries must retain these fields too.
The Mac resolves collisions to keep cards side by side. If the display is
full, older cards remain available through **Arrivals** without being dismissed.

For screenshots, the preview remains a required PNG or JPEG. Other kinds
accept a zero-length `PUT /preview` to land an icon before the original,
or a small PNG/JPEG thumbnail with the same limits as screenshots.
This route never makes content ready for export.

All originals still require the offered size and SHA-256. Phase 4 test types:

- **Link:** UTF-8 bytes containing one absolute HTTP or HTTPS URL, at most
  4 KiB, without whitespace, control characters, username or password.
  The receiver rejects other schemes. The Mac app opens newly verified
  destinations in Safari while keeping the arrival card available. Android’s
  **Use clipboard** sends a standalone URL with `openInSafari: true`. The Mac
  brings Safari forward after verifying the URL and skips the arrival card.
  A retry or restart acknowledges the same transfer without reopening it.
- **Video:** MP4 (`.mp4`) with an ISO base media `ftyp` header. Preview uses
  native playback, always muted, after verification and an explicit Play Muted
  action. Invalid or unsupported codecs may fail to preview; Save As still
  exports the original.
- **Document:** PDF (`.pdf`, requiring its file signature) or text (`.txt`).
  Quick Look supplies a local thumbnail when available; otherwise a type icon
  is shown. Neither path changes the original bytes.
- **Text:** A `.txt` name and 1 byte to 256 KiB of valid UTF-8. The phone
  sends an empty preview. After verification the Mac displays the note and
  enables Copy Text, drag and Save As. Export preserves the UTF-8 original.

Video and document file signatures provide basic type screening, not a
guarantee that native preview will decode every file. Android allows up to 4 GiB
per share. The Mac allows up to four concurrent uploads and 8 GiB across ready
arrivals and reserved uploads, subject to local disk space. A progressing
original upload can continue beyond two minutes. An idle connection still
times out.

## Commit horizontal aim (Phase 5)

After an offer is accepted and a deliberate send is recognized, the sender may
send `POST /v1/transfers/{uuid}/commit` with `{"landingX":0.5}`. This authenticated
request accepts a finite 0–1 horizontal position only while the state is
`offered`. It journals the position without opening a card. Then send the
preview and original as usual. An older sender may omit commit and retain its
offered/default placement.

Commit does not change the original offer metadata. Re-offering the same
UUID therefore remains idempotent, including after restart. Repeating commit
before the preview can update the pending position; after the preview it
returns the existing state without moving the arrival. A retry sends only
the original under the same UUID and preserves the committed landing.
Multi-item shares repeat this sequence per item, never reusing an ID for
different bytes.

## Recovery lifetime (Phase 6)

Journal records and inbox originals are local and temporary. Ready arrivals
expire 24 hours from verification, rather than 24 hours from the latest
restart. Dismissed IDs retain their tombstone for the bounded recovery lifetime
to prevent an acknowledgement loss from recreating a card. A ready record with
a missing/corrupt original becomes Interrupted instead of exporting it.

The Mac does not resume a partial byte offset after disconnect, sleep, crash or
cancel. It removes the partial and accepts a complete retry after reconnect.
Android privately retains remaining originals, metadata, thumbnails and IDs for
up to 24 hours across process restarts. Completed items leave that queue after
Ready is acknowledged. No retry allocates a fresh UUID automatically.

## Compact pairing QR

The Mac QR encodes `flix://pair?v=1&h=HOST&p=PORT&f=FINGERPRINT&s=SECRET&e=EXPIRY`.
Values are URL query encoded. Each key appears once; the authority must be
`pair`, with no user info, path or fragment. This is a payload for Flix's scanner,
not a browser redirect. Android also accepts the original pairing JSON, and
Copy Pairing Details continues to supply JSON. Pin verification, expiry, and
explicit Mac approval are unchanged.

## Local Android updates

Paired devices can request:

| Request | Behavior |
| --- | --- |
| `GET /v1/android/update` | JSON `{"available":false}` or the latest published Android release metadata. |
| `GET /v1/android/update/{sha256}/apk` | Streams the immutable APK object from the local publication directory. |

Both routes require the existing bearer credential on pinned HTTPS. Metadata
contains `available`, `packageName`, `versionCode`, `versionName`, `minSdk`,
`byteCount`, `sha256` and `notes`. APKs are capped at 128 MiB and names are derived
from a lowercase SHA-256 hash. The client constructs the download path itself;
the manifest cannot redirect it to a third-party URL.

Publication is deliberate through `scripts/publish-android.py`. The receiver
validates metadata and the published object's size/hash before advertising it.
A newer publication does not remove an older in-flight download. The Android
client verifies size/hash, the expected package, a newer version and its installed
signing certificate before invoking the normal Android installer.
