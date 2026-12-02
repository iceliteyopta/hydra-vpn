"""Read the website fields of official public registries. No wildcard expansion."""
import csv
from html.parser import HTMLParser
import io
import ipaddress
from pathlib import Path
import re
from typing import NamedTuple
from urllib.parse import unquote, urlsplit
import zipfile

CBR = 'https://www.cbr.ru/banking_sector/credit/cowebsites/'
FIELDS = ('host', 'source', 'record', 'operator', 'website')
LABEL = re.compile(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?')


class Entry(NamedTuple):
    host: str
    source: str
    record: str
    operator: str
    website: str


def website_host(url):
    try:
        parts = urlsplit(url.strip())
        if (parts.scheme not in ('http', 'https') or not parts.hostname or parts.username is not None
                or parts.password is not None or parts.port is not None or parts.query or parts.fragment
                or parts.path not in ('', '/')):
            return None
        host = unquote(parts.hostname).lower().removesuffix('.').encode('idna').decode('ascii')
        labels = host.split('.')
        if (len(host) > 253 or len(labels) < 2 or not all(LABEL.fullmatch(s) for s in labels)
                or not re.fullmatch(r'[a-z]{2,63}|xn--[a-z0-9-]+', labels[-1])):
            return None
        try:
            ipaddress.ip_address(host)
        except ValueError:
            return host
    except (UnicodeError, ValueError):
        return None


class BankTable(HTMLParser):
    def __init__(self):
        super().__init__()
        self.row = None
        self.column = None
        self.rows = []

    def handle_starttag(self, tag, attrs):
        if tag == 'tr':
            self.row = []
        elif tag == 'td' and self.row is not None:
            self.column = [[], []]
            self.row.append(self.column)
        elif tag == 'a' and self.column is not None:
            self.column[1].append(dict(attrs).get('href', ''))

    def handle_data(self, data):
        if self.column is not None:
            self.column[0].append(data)

    def handle_endtag(self, tag):
        if tag == 'td':
            self.column = None
        if tag == 'tr' and self.row is not None:
            if len(self.row) == 4:
                self.rows.append(self.row)
            self.row = None


def banks(content):
    parser = BankTable()
    parser.feed(content.decode('utf-8-sig'))
    if len(parser.rows) < 100:
        raise ValueError('Bank of Russia website table is missing or incomplete')
    for row in parser.rows:
        links = row[2][1]
        if len(links) != 1 or not re.fullmatch(r'/finorg/foinfo/\?id=[0-9]+', links[0]):
            continue
        name = ' '.join(''.join(row[2][0]).split())
        for url in row[3][1]:
            host = website_host(url)
            if host:
                yield Entry(host, 'cbr', 'https://www.cbr.ru' + links[0], name, url)


def research(path, country='RU'):
    # The official release CSV fits in a streaming reader on modest CI hosts.
    with zipfile.ZipFile(path) as archive:
        files = [f for f in archive.namelist() if f.endswith('-ror-data.csv')]
        if len(files) != 1:
            raise ValueError('Expected one ROR release CSV')
        with archive.open(files[0]) as data:
            for row in csv.DictReader(io.TextIOWrapper(data, encoding='utf-8-sig')):
                if row['locations.geonames_details.country_code'] != country or row['status'] != 'active':
                    continue
                name = row['names.types.ror_display']
                for url in row['links.type.website'].split('; '):
                    host = website_host(url)
                    if host:
                        yield Entry(host, 'ror', row['id'], name, url)


def journals(path):
    with Path(path).open(encoding='utf-8-sig', newline='') as f:
        for row in csv.DictReader(f):
            if row['Country of publisher'] not in ('Russian Federation', 'Russia'):
                continue
            url = row['Journal URL']
            host = website_host(url)
            if host:
                yield Entry(host, 'doaj', row['URL in DOAJ'], row['Publisher'], url)


class SiteLinks(HTMLParser):
    def __init__(self):
        super().__init__()
        self.links = set()

    def handle_starttag(self, tag, attrs):
        if tag == 'a':
            self.links.add(dict(attrs).get('href', ''))


def university(content):
    parser = SiteLinks()
    parser.feed(content.decode('utf-8-sig'))
    for url in sorted(parser.links):
        host = website_host(url)
        if host and host.endswith('.innopolis.university'):
            yield Entry(host, 'innopolis', 'https://innopolis.university/', 'Innopolis University', url)


def read_entries(path):
    with Path(path).open(encoding='utf-8', newline='') as f:
        reader = csv.DictReader(f, delimiter='\t')
        if tuple(reader.fieldnames or ()) != FIELDS:
            raise ValueError(f'Invalid columns in {path}')
        rows = [Entry(**r) for r in reader]
    for e in rows:
        if website_host(e.website) != e.host or not all(e):
            raise ValueError(f'Invalid evidence entry: {e}')
        sources = {'cbr': r'https://www\.cbr\.ru/finorg/foinfo/\?id=\d+',
                   'doaj': r'https://doaj\.org/toc/[0-9a-f]{32}',
                   'innopolis': r'https://innopolis\.university/',
                   'ror': r'https://ror\.org/0[a-z0-9]{8}'}
        if e.source not in sources or not re.fullmatch(sources[e.source], e.record):
            raise ValueError(f'Invalid registry reference: {e}')
    return rows


def write_entries(path, rows):
    with Path(path).open('w', encoding='utf-8', newline='') as f:
        writer = csv.writer(f, delimiter='\t', lineterminator='\n')
        writer.writerow(FIELDS)
        writer.writerows(sorted(set(rows)))
