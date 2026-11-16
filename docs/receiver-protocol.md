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
| `PUT /original` | Unchanged bytes, up to 64 MiB | Streams the file to temporary storage. Size must match the offer. The Mac verifies SHA-256 and validates screenshot metadata before the card can export. |
| `GET` | Empty | Returns `state`, `receivedBytes`, and `byteCount`. |
| `DELETE` | Empty | Cancels a receiving upload. It can be retried with the same ID. |

The states are `offered`, `receiving`, `interrupted`, `ready`, and
`dismissed`. A disconnect or cancel deletes the partial original. Retry from
byte zero with the same transfer ID and metadata. If the receiver already
reports `ready`, the sender can stop. Dismissing a card ends that arrival.
Use a new UUID only for a deliberate new send. Transfer state lives in the
running app; the TLS identity and device credentials persist across launches.
