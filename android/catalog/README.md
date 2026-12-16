# Verified routing catalog

## Android app list

Edit [apps.txt](../overlay/assets/hydra-routing/apps.txt) on `rust-android-port`. Enter one exact, case-sensitive package ID per line. Include the app name and a link to the publisher or store after a `#`. Check the package ID against the linked listing. Remove an entry by deleting its line.

On push, [the app catalog workflow](../../.github/workflows/app-catalog.yml) rejects duplicates and malformed IDs, signs the sorted list, and writes [apps-v1.json](https://raw.githubusercontent.com/iceliteyopta/hydra-vpn/hydra-routing-data/apps-v1.json) only when the IDs change. Editing this list alone does not trigger an APK build.

Starting with 2.5.9, Hydra checks the signed list on opening the dashboard or app discovery when the last successful check is at least 24 hours old. A failed check is retried after an hour of elapsed time on the next visit. Use the refresh button in app discovery to check immediately. The bundled list and the last verified download work offline. Matching runs locally. Only the user's saved choices affect discovery-based exclusions, and removing a listing does not erase those choices.

## Domain list

The APK and independent catalog publisher consume exact DNS names. Source records, including the registered organization, precise website URL and a stable registry reference, are in `evidence.tsv`. An entry covers only the named host. The client receives the signed domain list and the verification key.

## Building and refreshing

```sh
python3 android/catalog/build_catalog.py --version 1 --output payload.json
python3 android/catalog/build_catalog.py --refresh --version 2 --output updated.json
```

The first command reproduces the reviewed snapshot without network access. The second checks all four public sources over TLS. ROR records must still be active and have a Russian location, DOAJ still has to list the exact website under a Russian publisher, CBR must associate the website with the same bank, and university links must remain on its public homepage. Withdrawn records disappear. A live response removing more than one quarter of a source's reviewed records requires inspection. On failure the generator exits before writing the output and the existing signed catalog remains usable.

New unrelated sites require a change to the review table. For banking sites in `bank-scopes.tsv`, a new **exact** hostname can also be added when CBR itself lists its root URL in the same bank's entry underneath one of these dedicated domains. This covers the Gazprombank technology and design-system websites. No wildcard is shipped to the app.

Review source candidates with `review_candidates.py --sources DIR --apk PREVIOUS.apk --output candidates.tsv`. Pass `--live-banks --output candidates.tsv` for current unreviewed bank names. Review the current TLS homepage or a verified redirect to the same operator as a second check. Skip foreign parents/branches, shared platforms, unverified, repurposed, broken and parked names. Generic social or publisher URLs containing a path are discarded during candidate extraction. DNS resolution alone cannot validate control of a website.

## December 2026 source evidence

The 144 exact sites are associated with 128 distinct source references. Several references and services belong to the same institution. There are 117 differently spelled operator/publisher names across the sources.

| Source | Hostnames | Source references | Basis |
| --- | ---: | ---: | --- |
| [Bank of Russia](https://www.cbr.ru/banking_sector/credit/cowebsites/) | 21 | 14 | Public bank website table dated 2 November 2026, linked to each supervised bank |
| [Research Organization Registry, release 2.16](https://doi.org/10.5281/zenodo.24378467) | 51 | 51 | Russian location, active organization and explicit website; data under CC0, location data from GeoNames under CC BY 4.0 |
| [Directory of Open Access Journals](https://doaj.org/docs/journal-csv) | 62 | 62 | Journal homepage and Russian publisher, 53 publisher name strings; journal-level metadata under [CC0](https://doaj.org/terms/) |
| [Innopolis University](https://innopolis.university/) | 10 | 1 | Dedicated admissions, careers, education, alumni and news services linked by their owner |

The release data sources are saved under the following file names when replaying a review. Bank, DOAJ and university pages can change at the same URLs. To reproduce a historical review use the checked-in table or the matching snapshots.

| Snapshot | Source | SHA-256 |
| --- | --- | --- |
| `banks` | [CBR website table](https://www.cbr.ru/banking_sector/credit/cowebsites/) | `403b152d44973e71f2e82f579a9002f7a9c7421db2c40ddc81d257e60c322986` |
| `ror.zip` | [ROR 2.16](https://zenodo.org/records/24378467) | `40bdfe53bcf8c5216ce9f1af35ab07b4851aa6083738654ac6c570834f98136b` |
| `doaj.csv` | [DOAJ public journal CSV](https://doaj.org/csv) | `24c59baaef1be3bf9fbbd2f9d201cdf77944bbb16fcab33381a951d13c34a5f6` |
| `innopolis.html` | [University services](https://innopolis.university/) | `2a884e4dd13ce1022df61db2a7570494a08e89d0d50b97acc0c8cc3834368868` |

Replay `build_catalog.py --snapshots DIR --version 1 --output payload.json` with these source files to check membership.

## Comparison with Android 2.5.4

The old direct route considered bundled domain rules, Russian IP allocations and the 2.5.4 classifier. The new route here considers the same bundled domain/IP data and the exact catalog. Benchmark inputs use a visible hostname, no user overrides and no app-specific rules. The script reads `assets/hydra-routing/ru.json` from the published APK, verifies its SHA-256 and checks that the historical Go matcher uses the exact weight bytes embedded inside that APK's arm64 library. The old matcher is used solely to reproduce the **previous** release. The calculations cover route decisions, with no claims about connection speed or availability.

| Input | Hosts | Old direct | New direct |
| --- | ---: | ---: | ---: |
| Confirmed names, same fixed address outside the Russian allocation list (`192.0.2.1`) | 144 | 1 | 144 |
| Canadian controls, same fixed address | 600 | 1 | 0 |
| Confirmed names, real DNS answers | 144 | 141 | 144 |
| Canadian controls with real public A/AAAA answers | 588 | 2 | 1 |

Real DNS was captured on 2 December 2026 from one resolver. Twelve of 600 controls had no public answers. On the confirmed sites, six of 193 host–address pairs moved from VPN to direct across three hosts, `gorskigau.com`, `mti-edu.com` and `rujec.org`. All 141 others already qualified at their sampled addresses. One Canadian control, `www.bceohrn.ca`, resolved to an IP in the old Russian allocation data. The fixed-address assay isolates the change at the hostname layer. These samples cover catalog membership and current DNS, under the benchmark conditions.

Reproduce with the Go toolchain and patched engine checkout used for 2.5.4.

```sh
python3 android/catalog/benchmark.py --apk Hydra-Mobile-2504.apk --engine /path/to/old-engine \
  --positive-dns android/catalog/positive-dns.json --control-dns android/catalog/control-dns.json
```

The 600 controls in `controls.tsv` are an independent deterministic sample of Canadian ROR website names. Their source records are separate from the catalog. Recreate them with `review_candidates.py --canadian-controls ror.zip --output controls.tsv`. Obtain new address observations with `resolve_snapshot.py --hosts evidence.tsv --output new-dns.json`. Results can vary by resolver and date.

## VPN service domains

The independent [VPN list](vpn-services.txt) adds domain suffixes to the tunnel. A line beginning with `!` excludes that domain and its children from the imported list. The normal Hydra routing rules then apply. The feed affects traffic and DNS only in Hydra rules mode. Explicit user rules take precedence.

[Re:filter](https://github.com/1andrevich/Re-filter-lists) provides `domains_all.lst` and `community.lst` under the [MIT license](Re-filter-LICENSE.txt). These lists reflect reported restrictions and may contain errors. The publisher checks names against libpsl, filters public suffixes, applies the reviewed overrides and rejects large unexplained changes. A signed revision of `vpn-v1.json` contains only DNS suffixes, with no executable rules or server addresses. Only this feed can supply VPN suffixes. The direct host and Android package catalogs use distinct signed fields.

The scheduled publisher runs on the default branch and reads the Android branch daily. For a local check on Linux with libpsl, run `python3 android/catalog/build_services.py --version 1 --output services.json`. To replay a snapshot, supply both upstream files in a directory with `--sources DIR`.

Android 2.5.11 ships an offline, signed snapshot and writes verified suffixes to a private sing-box rule-set file. While Hydra rules are active, it checks for updates once a day and retries after a failed download. New connections pick up the replacement file. Android app exclusions change on reconnect. Habr, its static files and Shazoo use the regional direct rule unless the user overrides it. The list cannot identify every restriction or guarantee that a given VPN exit will work.
