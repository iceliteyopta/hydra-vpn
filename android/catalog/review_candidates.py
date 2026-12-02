#!/usr/bin/env python3
"""Extract candidate sites from registries. Output is for review only."""
import argparse
import hashlib
from itertools import chain
import json
from pathlib import Path
from zipfile import ZipFile

from build_catalog import fetch
from sources import CBR, banks, journals, research, university, read_entries, write_entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--sources', type=Path, help='directory containing banks, ror.zip, doaj.csv and innopolis.html')
    group.add_argument('--canadian-controls', type=Path, help='recreate the independent sample from a ROR release ZIP')
    group.add_argument('--live-banks', action='store_true', help='collect unreviewed websites from the current bank registry')
    parser.add_argument('--apk', type=Path, help='use the routing assets in this baseline APK')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.canadian_controls:
        controls = {}
        for row in research(args.canadian_controls, 'CA'):
            controls.setdefault(row.host, row)
        ordered = sorted(controls, key=lambda h: hashlib.sha256(h.encode()).digest())
        write_entries(args.output, (controls[h] for h in ordered[:600]))
        return
    if args.apk:
        with ZipFile(args.apk) as apk:
            rules = json.loads(apk.read('assets/hydra-routing/ru.json'))
    else:
        rules = json.loads((Path(__file__).resolve().parents[1] / 'overlay/assets/hydra-routing/ru.json').read_text())
    suffix = set(rules['domain_suffix'])
    excluded = set(rules['domain'])
    if args.live_banks:
        excluded.update(r.host for r in read_entries(Path(__file__).with_name('evidence.tsv')))
        candidates = banks(fetch(CBR))
    else:
        candidates = chain(banks((args.sources / 'banks').read_bytes()), research(args.sources / 'ror.zip'),
                           journals(args.sources / 'doaj.csv'), university((args.sources / 'innopolis.html').read_bytes()))
    rows = []
    for row in candidates:
        labels = row.host.split('.')
        if row.host not in excluded and not any('.'.join(labels[i:]) in suffix for i in range(len(labels))):
            rows.append(row)
    write_entries(args.output, rows)


if __name__ == '__main__':
    main()
