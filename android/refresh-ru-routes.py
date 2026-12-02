#!/usr/bin/env python3
"""Refresh the bundled routing data from a v2fly/domain-list-community checkout and RIPEstat."""
import argparse
from datetime import date
import ipaddress
import json
from pathlib import Path
import re
import subprocess
from urllib.request import urlopen


def domain_rules(checkout, revision):
    suffixes, domains, seen = set(), set(), set()

    def include(name):
        if name in seen:
            return
        seen.add(name)
        data = subprocess.check_output(["git", "-C", checkout, "show", f"{revision}:data/{name}"], text=True)
        for line in data.splitlines():
            parts = line.partition("#")[0].split()
            if not parts:
                continue
            kind, sep, value = parts[0].partition(":")
            if not sep:
                kind, value = "domain", kind
            if kind == "include":
                if len(parts) != 1:
                    raise ValueError(f"Review filtered include {line!r} in {name}")
                include(value)
            elif kind in ("domain", "full"):
                value = value.lower().encode("idna").decode("ascii")
                if not re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)*", value):
                    raise ValueError(f"Invalid domain {value!r} in {name}")
                (domains if kind == "full" else suffixes).add(value)
            else:
                raise ValueError(f"Review new rule type {kind!r} in {name}")

    include("category-ru")

    def covered(name):
        labels = name.split(".")
        return any(".".join(labels[i:]) in suffixes for i in range(1, len(labels)))

    return sorted(d for d in suffixes if not covered(d)), sorted(d for d in domains - suffixes if not covered(d))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    parser.add_argument("--date", type=date.fromisoformat, required=True)
    args = parser.parse_args()
    revision = subprocess.check_output(["git", "-C", args.checkout, "rev-parse", "HEAD"], text=True).strip()
    suffixes, domains = domain_rules(args.checkout, revision)
    url = f"https://stat.ripe.net/data/country-resource-list/data.json?resource=ru&v4_format=prefix&time={args.date}"
    with urlopen(url, timeout=30) as reply:
        snapshot = json.load(reply)["data"]
    cidrs = []
    for family in ("ipv4", "ipv6"):
        networks = list(ipaddress.collapse_addresses(ipaddress.ip_network(s) for s in snapshot["resources"][family]))
        if not networks or not all(n.is_global and n.prefixlen > 0 for n in networks):
            raise ValueError(f"Invalid {family} registry data")
        cidrs += [str(n) for n in networks]
    assert "ru" in suffixes and "xn--p1ai" in suffixes
    dest = Path(__file__).parent / "overlay/assets/hydra-routing"
    data = {"domain_revision": revision, "registry_date": snapshot["query_time"], "domain_suffix": suffixes,
            "domain": domains, "ip_cidr": cidrs}
    (dest / "ru.json").write_text(json.dumps(data, indent=1) + "\n")
    license_text = subprocess.check_output(["git", "-C", args.checkout, "show", f"{revision}:LICENSE"], text=True)
    (dest / "NOTICE.txt").write_text(
        f"Domain data: https://github.com/v2fly/domain-list-community/tree/{revision}/data\n"
        f"IPv4/IPv6 allocations: RIPEstat Country Resource List, derived from RIR statistics.\n{url}\n\n"
        + license_text)


if __name__ == "__main__":
    main()
