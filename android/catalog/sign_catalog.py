#!/usr/bin/env python3
"""Validate, sign and atomically publish one domain or Android package catalog."""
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


def validate(value, field="domains"):
    if set(value) != {"schema", "version", field} or type(value["schema"]) is not int or value["schema"] != 1:
        raise ValueError("Invalid catalog schema")
    if type(value["version"]) is not int or not 0 < value["version"] < 2**63:
        raise ValueError("Invalid catalog version")
    hosts = value[field]
    limit = 160000 if field == "vpn_domains" else 20000
    if not isinstance(hosts, list) or not 0 < len(hosts) <= limit or len(set(hosts)) != len(hosts):
        raise ValueError("Invalid catalog entry count or duplicates")
    if field == "packages":
        for package in hosts:
            if (not isinstance(package, str) or len(package) > 255 or
                    not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+", package)
                    or package.startswith(("android.", "com.android.")) or package == "io.github.iceliteyopta.hydra.vpn"):
                raise ValueError(f"Invalid Android package {package!r}")
        return
    label = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    reserved = {"alt", "arpa", "corp", "example", "home", "internal", "invalid", "lan", "local", "localdomain", "localhost", "onion", "test"}
    for host in hosts:
        parts = host.split(".")
        if (not 4 <= len(host) <= 253 or len(parts) < 2 or not all(label.fullmatch(p) for p in parts)
                or not re.fullmatch(r"[a-z]{2,63}|xn--[a-z0-9-]+", parts[-1]) or parts[-1] in reserved):
            raise ValueError(f"Invalid exact hostname {host!r}")


def open_envelope(envelope, public_key, field="domains"):
    if len(envelope) > (6 if field == "vpn_domains" else 2) * 1024 * 1024:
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
    validate(value, field)
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--payload", type=Path)
    source.add_argument("--apps", type=Path)
    source.add_argument("--vpn", type=Path)
    parser.add_argument("--version", type=int)
    for option in ("public-key", "private-key", "output"):
        parser.add_argument("--" + option, type=Path, required=True)
    args = parser.parse_args()
    derived_key = subprocess.check_output(["openssl", "pkey", "-in", str(args.private_key),
                                           "-pubout", "-outform", "DER"])
    if derived_key != args.public_key.read_bytes():
        raise ValueError("Signing key differs from the verification key embedded in the APK")
    if args.apps:
        field = "packages"
        lines = (row.partition("#")[0].strip() for row in args.apps.read_text(encoding="utf-8").splitlines())
        value = {"schema": 1, "version": args.version, field: [row for row in lines if row]}
    elif args.vpn:
        field = "vpn_domains"
        value = json.loads(args.vpn.read_bytes())
    else:
        field = "domains"
        value = json.loads(args.payload.read_bytes())
    validate(value, field)
    value[field].sort()
    if args.output.exists():
        old = open_envelope(args.output.read_bytes(), args.public_key, field)
        if field == "vpn_domains" and not len(old[field]) * .75 <= len(value[field]) <= len(old[field]) * 1.5:
            raise ValueError("Unexpected change in VPN domain count. Review the upstream source.")
        if sorted(old[field]) == value[field]:
            print(f"Catalog {old['version']} is current ({len(old[field])} {field}).")
            return
        if value["version"] <= old["version"]:
            raise ValueError("Catalog version must increase")
    content = canonical(value)
    sig = subprocess.check_output(["openssl", "dgst", "-sha256", "-sign", str(args.private_key)], input=content)
    envelope = canonical({"payload": base64.b64encode(content).decode(), "signature": base64.b64encode(sig).decode()})
    if open_envelope(envelope, args.public_key, field) != value:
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
    print(f"Signed catalog {value['version']} ({len(value[field])} {field}).")


if __name__ == "__main__":
    main()
