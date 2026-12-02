#!/usr/bin/env python3
"""Record public A/AAAA answers from the machine's resolver without probing website traffic."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import ipaddress
import json
from pathlib import Path
import socket

from sources import read_entries


def lookup(host):
    try:
        replies = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
    except socket.gaierror:
        return host, []
    ips = {ipaddress.ip_address(row[4][0]) for row in replies}
    if not all(ip.is_global and not ip.is_multicast for ip in ips):
        return host, []
    return host, sorted(map(str, ips))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--hosts', type=Path, required=True, help='review table in evidence.tsv format')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    hosts = sorted({r.host for r in read_entries(args.hosts)})
    with ThreadPoolExecutor(max_workers=16) as pool:
        results = dict(pool.map(lookup, hosts))
    now = datetime.now(timezone.utc).isoformat(timespec='seconds')
    args.output.write_text(json.dumps({'queried_utc': now, 'addresses': results}, indent=1) + '\n')
    print(f'{sum(bool(a) for a in results.values())}/{len(hosts)} returned public addresses')


if __name__ == '__main__':
    main()
