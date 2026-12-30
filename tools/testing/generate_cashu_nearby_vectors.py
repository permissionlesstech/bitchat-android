#!/usr/bin/env python3
"""Writes cashu-nearby-v1.json, the synthetic codec fixture both test suites read.

Usage: generate_cashu_nearby_vectors.py <path to the Cashu wallet's NearbyEmojiCode.kt> <output.json>...

The emoji list is read from the Cashu wallet's source (cashubtc/wallet) so it cannot drift from theirs.
The encoders below repeat what that wallet's encoders write, byte for byte; see docs/cashu-nearby.md.
No real keys, tokens or funds: every value is made up.
"""
import base64
import hashlib
import json
import re
import sys


def tlv1(kind, value):
    assert len(value) <= 255
    return bytes([kind, len(value)]) + value


def tlv2(kind, value):
    assert len(value) <= 65535
    return bytes([kind, len(value) >> 8, len(value) & 0xFF]) + value


def u64(value):
    return value.to_bytes(8, "big")


def head(major, n):
    if n < 24:
        return bytes([major << 5 | n])
    if n < 0x100:
        return bytes([major << 5 | 24, n])
    if n < 0x10000:
        return bytes([major << 5 | 25]) + n.to_bytes(2, "big")
    if n < 0x100000000:
        return bytes([major << 5 | 26]) + n.to_bytes(4, "big")
    return bytes([major << 5 | 27]) + n.to_bytes(8, "big")


def cbor(value):
    if value is True:
        return b"\xf5"
    if value is False:
        return b"\xf4"
    if isinstance(value, int):
        return head(0, value)
    if isinstance(value, str):
        raw = value.encode()
        return head(3, len(raw)) + raw
    if isinstance(value, list):
        return head(4, len(value)) + b"".join(cbor(item) for item in value)
    if isinstance(value, dict):  # insertion order is the wire order
        return head(5, len(value)) + b"".join(cbor(k) + cbor(v) for k, v in value.items())
    raise TypeError(value)


def creq(fields, extra=None):
    """The request as the wallet builds it: i, a, u, s, m, d, t, in that order; bitchat's att comes last."""
    body = {"i": fields["id"]}
    if fields.get("amount"):
        body["a"] = fields["amount"]
    if fields.get("unit"):
        body["u"] = fields["unit"]
    if fields.get("singleUse") is not None:
        body["s"] = fields["singleUse"]
    if fields.get("mints"):
        body["m"] = fields["mints"]
    if fields.get("description"):
        body["d"] = fields["description"]
    body["t"] = [{"t": "bitchat", "a": fields["noiseKey"], "g": [["s", fields["signingKey"]]]}]
    if fields.get("att"):
        att = fields["att"]
        body["att"] = {"k": att["key"], "f": att["formats"], **({"mx": att["max"]} if att.get("max") else {})}
    body.update(extra or {})
    return "creqA" + base64.urlsafe_b64encode(cbor(body)).decode().rstrip("=")


def main():
    source = open(sys.argv[1], encoding="utf-8").read()
    emojis = [{"e": e, "l": l} for e, l in re.findall(r'Emoji\("([^"]+)", "([^"]+)"\)', source)]
    assert len(emojis) == 256 and len({x["e"] for x in emojis}) == 256 and len({x["l"] for x in emojis}) == 256

    def emoji_vector(handshake_hash, request_id, payer_nonce, receiver_nonce):
        commit = hashlib.sha256(b"cashu-nearby-sas-commit-v2" + handshake_hash + payer_nonce + request_id.encode()).digest()
        digest = hashlib.sha256(b"cashu-nearby-sas-v2" + handshake_hash + payer_nonce + receiver_nonce + request_id.encode()).digest()
        indexes = list(digest[:4])
        return {"handshakeHash": handshake_hash.hex(), "id": request_id, "payerNonce": payer_nonce.hex(), "receiverNonce": receiver_nonce.hex(),
                "commit": commit.hex(), "indexes": indexes, "labels": [emojis[i]["l"] for i in indexes]}

    vectors = [emoji_vector(bytes(range(32)), "req-1", b"\x11" * 32, b"\x22" * 32),
               emoji_vector(b"\xff" * 32, "0f1e2d3c4b5a6978", bytes(range(32, 64)), bytes(range(64, 96)))]
    # The vector in the wallet's docs/product/nearby-pairing.md.
    assert vectors[0]["commit"] == "72f238a55abec8dc7ad850e0b44e4bca3cd01466866c5d2bfebf7495242b405c", vectors[0]
    assert vectors[0]["labels"] == ["Trumpet", "Mailbox", "Chicken", "Volcano"], vectors[0]

    noise = hashlib.sha256(b"synthetic noise key").hexdigest()
    signing = hashlib.sha256(b"synthetic signing key").hexdigest()
    mint = "https://testnut.cashu.space"
    att_key = "02" + "ab" * 32
    requests = [
        {"name": "any amount, any mint, as the wallet sends it", "fields": {"id": "635f9461", "unit": "sat", "noiseKey": noise, "signingKey": signing}},
        {"name": "fixed amount, single use, one mint", "fields": {"id": "0f1e2d3c4b5a6978", "amount": 2100, "unit": "sat", "singleUse": True, "mints": [mint], "noiseKey": noise, "signingKey": signing}},
        {"name": "two mints and a description", "fields": {"id": "req-123", "amount": 70000, "unit": "sat", "mints": [mint, "https://mint.example.com"], "description": "Espresso", "noiseKey": noise, "signingKey": signing}},
        {"name": "a receiver without internet asks for evidence (bitchat extension)", "fields": {"id": "a1b2c3d4e5f60718", "amount": 300, "unit": "sat", "singleUse": True, "mints": [mint], "noiseKey": noise, "signingKey": signing, "att": {"key": att_key, "formats": ["android-rkp", "apple-appattest"], "max": 1023}}},
        {"name": "evidence asked for, no limit stated", "fields": {"id": "a1b2c3d4e5f60719", "unit": "sat", "singleUse": True, "mints": [mint], "noiseKey": noise, "signingKey": signing, "att": {"key": att_key, "formats": ["apple-appattest"]}}},
    ]
    for item in requests:
        item["creq"] = creq(item["fields"])
    # A wallet on a phone sent this prefix over the air on 2026-12-22 for id 635f9461.
    assert requests[0]["creq"].startswith("creqAo2FpaDYzNWY5NDYxYXVjc2F0YXSBo2")

    plain = requests[1]["fields"]
    tolerated = [
        {"name": "members this version does not know are ignored", "id": plain["id"], "amount": 2100,
         "creq": creq(plain, {"att": {"k": att_key, "f": ["android-rkp"], "mx": 1023}, "zz": [1, "x"]})},
        {"name": "members of att this version does not know are ignored", "id": plain["id"], "amount": 2100,
         "creq": creq(plain, {"att": {"k": att_key, "f": ["android-rkp"], "mx": 1023, "exp": 1900000000, "zz": [1]}})},
    ]
    rejects = [
        {"name": "not a request", "creq": "cashuBo2Ft"},
        {"name": "not CBOR", "creq": "creqA" + base64.urlsafe_b64encode(b"\xff\xff\xff").decode().rstrip("=")},
        {"name": "trailing bytes", "creq": "creqA" + base64.urlsafe_b64encode(cbor({"i": "x", "t": []}) + b"\x00").decode().rstrip("=")},
        {"name": "nested deeper than 16", "creq": "creqA" + base64.urlsafe_b64encode(b"\x81" * 40 + b"\x00").decode().rstrip("=")},
        {"name": "att without a usable key", "creq": creq(plain, {"att": {"k": att_key[:64], "f": ["android-rkp"]}})},
        {"name": "att without a format", "creq": creq(plain, {"att": {"k": att_key, "f": []}})},
        {"name": "array longer than its bytes", "creq": "creqA" + base64.urlsafe_b64encode(b"\x9b" + b"\x7f" * 8).decode().rstrip("=")},
    ]
    no_transport = [
        {"name": "no bitchat transport", "creq": "creqA" + base64.urlsafe_b64encode(cbor({"i": "x", "u": "sat", "t": [{"t": "nostr", "a": "nprofile1x"}]})).decode().rstrip("=")},
        {"name": "noise key is not 32 bytes of hex", "creq": creq({**plain, "noiseKey": noise[:62]})},
    ]

    rid = b"0f1e2d3c4b5a6978"
    request = requests[1]["creq"].encode()
    token = ("cashuB" + "o2Ft" * 300).encode()
    payer_key = "03" + "cd" * 32
    sealed = ("Ag" + "QUJD" * 900).encode()  # stands in for a NIP-44 payload; its content is the attestation fixture's business

    def message(name, kind, fields, raw):
        return {"name": name, "type": kind, "fields": fields, "hex": raw.hex()}

    rid_s = rid.decode()
    # The 32 bytes of the emoji check: a commitment in a select, a nonce in an offer and in a started verify.
    sas = bytes(range(0xA0, 0xC0))
    messages = [
        message("request broadcast", "request", {"id": rid_s, "creq": request.decode()}, tlv1(1, rid) + tlv2(2, request)),
        message("request broadcast with expiry", "request", {"id": rid_s, "creq": request.decode(), "expires": 1900000000},
                tlv1(1, rid) + tlv2(2, request) + tlv1(3, u64(1900000000))),
        message("cancel broadcast", "cancel", {"id": rid_s}, tlv1(1, rid)),
        message("select", "select", {"id": rid_s, "direct": False}, tlv1(1, rid)),
        message("select with the emoji commitment", "select", {"id": rid_s, "direct": False, "sas": sas.hex()}, tlv1(1, rid) + tlv1(2, sas)),
        message("select without a broadcast (bitchat extension)", "select", {"id": rid_s, "direct": True}, tlv1(1, rid) + tlv1(0xE0, b"\x01")),
        message("offer", "offer", {"id": rid_s, "creq": request.decode()}, tlv1(1, rid) + tlv2(2, request)),
        message("offer with the receiver's nonce", "offer", {"id": rid_s, "creq": request.decode(), "sas": sas.hex()},
                tlv1(1, rid) + tlv2(2, request) + tlv1(3, sas)),
        message("token", "token", {"id": rid_s, "token": token.decode()}, tlv1(1, rid) + tlv2(2, token)),
        message("token with evidence (bitchat extension)", "token", {"id": rid_s, "key": payer_key, "payload": sealed.decode()},
                tlv1(1, rid) + tlv1(0xE1, bytes.fromhex(payer_key)) + tlv2(0xE2, sealed)),
        message("receipt pending (bitchat extension)", "receipt", {"id": rid_s, "status": "pending", "amount": 300}, tlv1(1, rid) + tlv1(2, b"\xe1") + tlv1(3, u64(300))),
        message("receipt unconfirmed (bitchat extension)", "receipt", {"id": rid_s, "status": "unconfirmed", "amount": 300}, tlv1(1, rid) + tlv1(2, b"\xe2") + tlv1(3, u64(300))),
        message("receipt accepted", "receipt", {"id": rid_s, "status": "accepted", "amount": 2079}, tlv1(1, rid) + tlv1(2, b"\x01") + tlv1(3, u64(2079))),
        message("receipt rejected, not claimed", "receipt", {"id": rid_s, "status": "rejected", "reason": 5}, tlv1(1, rid) + tlv1(2, b"\x02") + tlv1(5, b"\x05")),
        message("receipt rejected, a reason from a newer peer reads as 0", "receipt", {"id": rid_s, "status": "rejected", "reason": 0},
                tlv1(1, rid) + tlv1(2, b"\x02") + tlv1(5, b"\x7f")),
        message("receipt rejected without a reason", "receipt", {"id": rid_s, "status": "rejected"}, tlv1(1, rid) + tlv1(2, b"\x02")),
        message("verify started", "verify", {"id": rid_s, "status": "started"}, tlv1(1, rid) + tlv1(2, b"\x01")),
        message("verify started with the payer's nonce", "verify", {"id": rid_s, "status": "started", "sas": sas.hex()},
                tlv1(1, rid) + tlv1(2, b"\x01") + tlv1(3, sas)),
        message("verify matched", "verify", {"id": rid_s, "status": "matched"}, tlv1(1, rid) + tlv1(2, b"\x02")),
        message("verify stopped", "verify", {"id": rid_s, "status": "stopped"}, tlv1(1, rid) + tlv1(2, b"\x03")),
    ]

    def reject(name, kind, raw):
        return {"name": name, "type": kind, "hex": raw.hex()}

    message_rejects = [
        reject("empty", "select", b""),
        reject("no request id", "offer", tlv2(2, request)),
        reject("empty request id", "select", tlv1(1, b"")),
        reject("unknown member", "select", tlv1(1, rid) + tlv1(9, b"\x01")),
        reject("unknown member", "offer", tlv1(1, rid) + tlv2(2, request) + tlv1(9, b"\x01")),
        reject("unknown member", "request", tlv1(1, rid) + tlv2(2, request) + tlv1(9, b"\x01")),
        reject("length runs past the end", "token", tlv1(1, rid) + bytes([2, 0xFF, 0xFF]) + token),
        reject("no token", "token", tlv1(1, rid)),
        reject("token and evidence together", "token", tlv1(1, rid) + tlv2(2, token) + tlv1(0xE1, bytes.fromhex(payer_key)) + tlv2(0xE2, sealed)),
        reject("evidence key without a payload", "token", tlv1(1, rid) + tlv1(0xE1, bytes.fromhex(payer_key))),
        reject("evidence payload without a key", "token", tlv1(1, rid) + tlv2(0xE2, sealed)),
        reject("evidence key is not 33 bytes", "token", tlv1(1, rid) + tlv1(0xE1, bytes.fromhex(payer_key)[:32]) + tlv2(0xE2, sealed)),
        reject("pending without an amount", "receipt", tlv1(1, rid) + tlv1(2, b"\xe1")),
        reject("expiry is not 8 bytes", "request", tlv1(1, rid) + tlv2(2, request) + tlv1(3, b"\x01")),
        reject("unknown status", "receipt", tlv1(1, rid) + tlv1(2, b"\x09")),
        reject("amount of zero", "receipt", tlv1(1, rid) + tlv1(2, b"\x01") + tlv1(3, u64(0))),
        reject("retired free-text member", "receipt", tlv1(1, rid) + tlv1(2, b"\x02") + tlv1(4, b"hi")),
        reject("unknown status", "verify", tlv1(1, rid) + tlv1(2, b"\x04")),
        reject("no status", "verify", tlv1(1, rid)),
        reject("commitment is not 32 bytes", "select", tlv1(1, rid) + tlv1(2, sas[:31])),
        reject("two commitments", "select", tlv1(1, rid) + tlv1(2, sas) + tlv1(2, sas)),
        reject("nonce is not 32 bytes", "offer", tlv1(1, rid) + tlv2(2, request) + tlv1(3, sas + b"\x00")),
        reject("nonce is not 32 bytes", "verify", tlv1(1, rid) + tlv1(2, b"\x01") + tlv1(3, sas[:16])),
        reject("nonce on matched", "verify", tlv1(1, rid) + tlv1(2, b"\x02") + tlv1(3, sas)),
        reject("nonce on stopped", "verify", tlv1(1, rid) + tlv1(2, b"\x03") + tlv1(3, sas)),
        reject("unknown member", "cancel", tlv1(1, rid) + tlv1(2, b"\x01")),
    ]

    fixture = {
        "comment": "Synthetic. Written by tools/testing/generate_cashu_nearby_vectors.py in bitchat-android; do not edit by hand.",
        "emoji": {"domain": "cashu-nearby-sas-v2", "commitDomain": "cashu-nearby-sas-commit-v2", "list": emojis, "vectors": vectors},
        "requests": requests,
        "requestsTolerated": tolerated,
        "requestRejects": rejects,
        "requestsWithoutTransport": no_transport,
        "messages": messages,
        "messageRejects": message_rejects,
    }
    text = json.dumps(fixture, ensure_ascii=False, indent=1) + "\n"
    for path in sys.argv[2:]:
        open(path, "w", encoding="utf-8").write(text)


if __name__ == "__main__":
    main()
