"""Generate VPN domain suffixes from Re:filter data and reviewed Hydra overrides."""
import argparse
import ctypes
import os
from pathlib import Path
import tempfile
import urllib.request

from sign_catalog import canonical, validate

BASE = Path(__file__).resolve().parent
SOURCE = "https://raw.githubusercontent.com/1andrevich/Re-filter-lists/main/"
REQUIRED = {"youtube.com", "telegram.org", "chatgpt.com", "t.me", "openai.com"}


def read_list(name, directory):
    if directory:
        raw = (directory / name).read_bytes()
    else:
        with urllib.request.urlopen(SOURCE + name, timeout=40) as response:
            raw = response.read(8 * 1024 * 1024 + 1)
    if len(raw) > 8 * 1024 * 1024:
        raise ValueError("Upstream list exceeds the size limit")
    return raw.decode("utf-8").splitlines()


def normalized(raw):
    return raw.partition("#")[0].strip().lower().rstrip(".")


def parents(host):
    yield host
    while "." in host:
        host = host.split(".", 1)[1]
        yield host


def generate(directory, version):
    psl = ctypes.CDLL("libpsl.so.5")
    psl.psl_builtin.restype = ctypes.c_void_p
    psl.psl_is_public_suffix2.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int]
    ctx = psl.psl_builtin()
    if not ctx:
        raise RuntimeError("Missing public suffix data")

    def valid(host, reviewed=False):
        try:
            validate({"schema": 1, "version": 1, "vpn_domains": [host]}, "vpn_domains")
        except ValueError:
            return False
        # A reviewed service can own a private suffix such as oaiusercontent.com.
        return not psl.psl_is_public_suffix2(ctx, host.encode("ascii"), 1 if reviewed else 3)

    entries = set()
    retain = set()
    for raw in (BASE / "vpn-services.txt").read_text(encoding="utf-8").splitlines():
        value = normalized(raw)
        if not value:
            continue
        host = value.removeprefix("!")
        target = retain if value.startswith("!") else entries
        if host in target or not valid(host, reviewed=True):
            raise ValueError(f"Invalid or duplicate local suffix: {host}")
        target.add(host)
    excluded = {parent for host in retain for parent in parents(host)}
    if not REQUIRED <= entries or any(host in excluded or retain.intersection(parents(host)) for host in entries):
        raise ValueError("Missing required VPN domains or conflicting exceptions")

    for name, minimum in (("domains_all.lst", 10000), ("community.lst", 100)):
        source = read_list(name, directory)
        accepted = {host for raw in source if (host := normalized(raw)) and
                    host not in excluded and not retain.intersection(parents(host)) and valid(host)}
        if len(accepted) < minimum or len(accepted) < len(source) * .8:
            raise ValueError("Unexpected upstream data in " + name)
        entries.update(accepted)
    # A parent suffix already matches its subdomains.
    domains = sorted(h for h in entries if not any(p in entries for p in list(parents(h))[1:]))
    result = {"schema": 1, "version": version, "vpn_domains": domains}
    validate(result, "vpn_domains")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--sources", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version", type=int, required=True)
    args = parser.parse_args()
    result = generate(args.sources, args.version)
    with tempfile.NamedTemporaryFile(dir=args.output.parent, delete=False) as out:
        out.write(canonical(result))
    os.replace(out.name, args.output)
    print("Validated", len(result["vpn_domains"]), "VPN domain suffixes.")
