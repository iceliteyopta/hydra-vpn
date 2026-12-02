#!/usr/bin/env python3
"""Sign an exact-host catalog and atomically update its distribution envelope."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile


def canonical(value):
    return (json.dumps(value, ensure_ascii=True, separators=(",", ":"), sort_keys=True) + "\n").encode()


def validate(value):
    if set(value) != {"schema", "version", "domains"} or type(value["schema"]) is not int or value["schema"] != 1:
        raise ValueError("Invalid catalog schema")
    if type(value["version"]) is not int or not 0 < value["version"] < 2**63:
        raise ValueError("Invalid catalog version")
    hosts = value["domains"]
    if not isinstance(hosts, list) or not 0 < len(hosts) <= 20000 or len(set(hosts)) != len(hosts):
        raise ValueError("Invalid catalog domain count or duplicates")
    label = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    reserved = {"alt", "arpa", "corp", "example", "home", "internal", "invalid", "lan", "local", "localdomain", "localhost", "onion", "test"}
    for host in hosts:
        parts = host.split(".")
        if (not 4 <= len(host) <= 253 or len(parts) < 2 or not all(label.fullmatch(p) for p in parts)
                or not re.fullmatch(r"[a-z]{2,63}|xn--[a-z0-9-]+", parts[-1]) or parts[-1] in reserved):
            raise ValueError(f"Invalid exact hostname {host!r}")


def open_envelope(envelope, public_key):
    if len(envelope) > 2 * 1024 * 1024:
        raise ValueError("Catalog exceeds the Android size limit")
    outer = json.loads(envelope)
    content = base64.b64decode(outer["payload"], validate=True)
    signature = base64.b64decode(outer["signature"], validate=True)
    with tempfile.NamedTemporaryFile() as temp:
        temp.write(signature)
        temp.flush()
        subprocess.run(["openssl", "dgst", "-sha256", "-keyform", "DER", "-verify", str(public_key),
                        "-signature", temp.name], input=content, stdout=subprocess.DEVNULL, check=True)
    value = json.loads(content)
    validate(value)
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("payload", "public-key", "private-key", "output"):
        parser.add_argument("--" + option, type=Path, required=True)
    args = parser.parse_args()
    derived_key = subprocess.check_output(["openssl", "pkey", "-in", str(args.private_key),
                                           "-pubout", "-outform", "DER"])
    if derived_key != args.public_key.read_bytes():
        raise ValueError("Signing key differs from the verification key embedded in the APK")
    value = json.loads(args.payload.read_bytes())
    validate(value)
    value["domains"].sort()
    if args.output.exists():
        old = open_envelope(args.output.read_bytes(), args.public_key)
        if sorted(old["domains"]) == value["domains"]:
            print(f"Catalog {old['version']} is current ({len(old['domains'])} hosts).")
            return
        if value["version"] <= old["version"]:
            raise ValueError("Catalog version must increase")
    content = canonical(value)
    sig = subprocess.check_output(["openssl", "dgst", "-sha256", "-sign", str(args.private_key)], input=content)
    envelope = canonical({"payload": base64.b64encode(content).decode(), "signature": base64.b64encode(sig).decode()})
    if open_envelope(envelope, args.public_key) != value:
        raise ValueError("Catalog verification failed")
    with tempfile.NamedTemporaryFile(dir=args.output.parent, delete=False) as out:
        try:
            out.write(envelope)
            out.flush()
            os.fsync(out.fileno())
            os.chmod(out.name, 0o644)
            os.replace(out.name, args.output)
        finally:
            Path(out.name).unlink(missing_ok=True)
    print(f"Signed catalog {value['version']} ({len(value['domains'])} hosts).")


if __name__ == "__main__":
    main()
