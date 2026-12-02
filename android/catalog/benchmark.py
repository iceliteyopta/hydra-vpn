#!/usr/bin/env python3
"""Compare the released smart route with reviewed exact domains, using its APK data and model."""
import argparse
from bisect import bisect_right
from collections import Counter
import hashlib
import ipaddress
import json
from pathlib import Path
import subprocess
from zipfile import ZipFile

from sources import read_entries

HERE = Path(__file__).resolve().parent
OLD_APK_SHA = 'b04afa4f758921fdfe81125ac8603e88879845a57f81f268af92c4a48ae7d4a6'


def routes(apk_path, engine, hosts, go, modfile):
    if hashlib.sha256(apk_path.read_bytes()).hexdigest() != OLD_APK_SHA:
        raise ValueError('Expected the published android-2504 APK')
    model = (engine / 'common/hydradomain/weights.txt').read_bytes()
    with ZipFile(apk_path) as apk:
        rules = json.loads(apk.read('assets/hydra-routing/ru.json'))
        if model not in apk.read('lib/arm64-v8a/libbox.so'):
            raise ValueError('Engine weights differ from published arm64 libbox.so')
    args = [go, 'run']
    if modfile:
        args += ['-mod=mod', f'-modfile={modfile.resolve()}']
    result = subprocess.run([*args, str(HERE / 'old_model.go')], cwd=engine, input='\n'.join(sorted(hosts)) + '\n',
                            capture_output=True, text=True, check=True)
    suffix = set(rules['domain_suffix'])
    exact = set(rules['domain'])
    base = {}
    known = {}
    for line in result.stdout.splitlines():
        host, matched = line.split('\t')
        parts = host.split('.')
        known[host] = host in exact or any('.'.join(parts[i:]) in suffix for i in range(len(parts)))
        base[host] = known[host] or matched == 'true'
    if set(base) != hosts:
        raise ValueError('Incomplete prediction table')
    ranges = {4: [], 6: []}
    for cidr in rules['ip_cidr']:
        n = ipaddress.ip_network(cidr)
        ranges[n.version].append((int(n.network_address), int(n.broadcast_address)))
    for entries in ranges.values():
        entries.sort()
        if any(a[1] >= b[0] for a, b in zip(entries, entries[1:])):
            raise ValueError('Overlapping baseline IP ranges')
    return base, known, ranges


def covered(address, ranges):
    ip = ipaddress.ip_address(address)
    entries = ranges[ip.version]
    value = int(ip)
    i = bisect_right(entries, (value, 1 << 128)) - 1
    return i >= 0 and value <= entries[i][1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path, required=True)
    parser.add_argument('--engine', type=Path, required=True, help='android-2504 patched sing-box checkout')
    parser.add_argument('--go', default='go')
    parser.add_argument('--modfile', type=Path)
    parser.add_argument('--positive-dns', type=Path, required=True)
    parser.add_argument('--control-dns', type=Path)
    args = parser.parse_args()
    positive = read_entries(HERE / 'evidence.tsv')
    negative = read_entries(HERE / 'controls.tsv')
    catalog = {r.host for r in positive}
    hosts = catalog | {r.host for r in negative}
    base, known, ranges = routes(args.apk, args.engine, hosts, args.go, args.modfile)
    fixed = '192.0.2.1'
    if covered(fixed, ranges):
        raise ValueError('Test address unexpectedly inside the Russian IP baseline')
    for label, rows, path in [('confirmed', positive, args.positive_dns), ('foreign', negative, args.control_dns)]:
        names = {r.host for r in rows}
        fixed_old = sum(base[h] for h in names)
        fixed_new = sum(known[h] or h in catalog for h in names)
        print(f'{label}: {len(names)} hosts; {len({r.record for r in rows})} registry records; '
              f'fixed {fixed}: old direct {fixed_old}, new direct {fixed_new}, delta {fixed_new-fixed_old}')
        if path is None:
            continue
        data = json.loads(path.read_text())
        counts = Counter()
        for host in sorted(names):
            addresses = data['addresses'][host]
            if not addresses:
                counts['unresolved'] += 1
                continue
            ips = [covered(ip, ranges) for ip in addresses]
            was = [base[host] or ip for ip in ips]
            now = [known[host] or host in catalog or ip for ip in ips]
            delta = [new and not old for old, new in zip(was, now)]
            counts['new_direct_all'] += all(now)
            counts['new_direct_some'] += any(now) and not all(now)
            counts['reverted_to_vpn'] += all(was) and not any(now)
            counts['resolved'] += 1
            counts['old_direct_all'] += all(was)
            counts['old_direct_some'] += any(was) and not all(was)
            counts['delta_all'] += all(delta)
            counts['delta_mixed'] += any(delta) and not all(delta)
            counts['delta_addresses'] += sum(delta)
            counts['host_addresses'] += len(addresses)
        print(f"DNS {data['queried_utc']}: {dict(sorted(counts.items()))}")


if __name__ == '__main__':
    main()
