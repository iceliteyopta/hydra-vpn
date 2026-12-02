#!/usr/bin/env python3
"""Build a versioned, unsigned exact-host supplement from reviewed evidence."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import tempfile
from urllib.request import Request, urlopen

from sources import CBR, banks, journals, research, university, read_entries


def fetch(url, limit_mib=8):
    request = Request(url, headers={'User-Agent': 'Hydra-routing-catalog/1.0 (https://github.com/iceliteyopta/hydra-vpn)'})
    with urlopen(request, timeout=60) as reply:
        if not reply.geturl().startswith('https://'):
            raise ValueError('Source redirected away from HTTPS')
        data = reply.read(limit_mib * 1024 * 1024 + 1)
    if len(data) > limit_mib * 1024 * 1024:
        raise ValueError('Source response exceeds the size limit')
    return data


def download_sources(dest):
    (dest / 'banks').write_bytes(fetch(CBR))
    (dest / 'innopolis.html').write_bytes(fetch('https://innopolis.university/'))
    (dest / 'doaj.csv').write_bytes(fetch('https://doaj.org/csv', 64))
    meta = json.loads(fetch('https://zenodo.org/api/records/6347574'))
    if str(meta['conceptrecid']) != '6347574':
        raise ValueError('Unexpected ROR concept record')
    entry, = [f for f in meta['files'] if f['key'].endswith('-ror-data.zip')]
    url = entry['links']['self']
    if not url.startswith('https://zenodo.org/api/records/'):
        raise ValueError('Unexpected ROR download location')
    data = fetch(url, 100)
    if entry['checksum'] != 'md5:' + hashlib.md5(data, usedforsecurity=False).hexdigest():
        raise ValueError('ROR release checksum mismatch')
    (dest / 'ror.zip').write_bytes(data)


def refresh(reviewed, folder):
    # Scope is explicit: a regulated bank can publish additional endpoints here via CBR.
    # An ordinary reviewed host never grants permission to bypass its other subdomains.
    scopes = read_entries(Path(__file__).with_name('bank-scopes.tsv'))
    if not set(scopes).issubset(set(reviewed)):
        raise ValueError('Bank scope missing from the reviewed evidence')
    bank_roots = {(r.record, r.host) for r in scopes}
    exact = {(r.source, r.record, r.host) for r in reviewed}
    valid = set()
    for live in banks((folder / 'banks').read_bytes()):
        parts = live.host.split('.')
        if ((live.source, live.record, live.host) in exact or
                any((live.record, '.'.join(parts[i:])) in bank_roots for i in range(1, len(parts) - 1))):
            valid.add((live.source, live.record, live.host))
    for entries in (research(folder / 'ror.zip'), journals(folder / 'doaj.csv'),
                    university((folder / 'innopolis.html').read_bytes())):
        for live in entries:
            key = (live.source, live.record, live.host)
            if key in exact:
                valid.add(key)
    counts = Counter(k[0] for k in valid & exact)
    for source, old in Counter(k[0] for k in exact).items():
        if counts[source] * 4 < old * 3:
            raise ValueError(f'{source}: over a quarter of reviewed records disappeared; inspect the source before publishing')
    return {k[2] for k in valid}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', type=int, required=True)
    parser.add_argument('--output', type=Path, required=True)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--refresh', action='store_true', help='revalidate all four sources via verified HTTPS')
    group.add_argument('--snapshots', type=Path, help='replay refresh with saved source files')
    args = parser.parse_args()
    if not 0 < args.version < 2**63:
        parser.error('version must be a positive signed 64-bit integer')
    reviewed = read_entries(Path(__file__).with_name('evidence.tsv'))
    hosts = {r.host for r in reviewed}
    if args.refresh:
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            download_sources(folder)
            hosts = refresh(reviewed, folder)
    elif args.snapshots:
        hosts = refresh(reviewed, args.snapshots)
    if not hosts or len(hosts) > 20000:
        raise ValueError('Empty or oversized catalog')
    payload = {'schema': 1, 'version': args.version, 'domains': sorted(hosts)}
    args.output.write_text(json.dumps(payload, sort_keys=True, separators=(',', ':')) + '\n', encoding='utf-8')
    print(f'Generated {len(hosts)} exact hosts at version {args.version}')


if __name__ == '__main__':
    main()
