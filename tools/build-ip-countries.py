#!/usr/bin/env python3
"""Builds app/src/main/assets/ip_countries.bin, the flags of the network statistics (IpCountryLookup.kt).

    python3 tools/build-ip-countries.py [delegated-xxx-extended-latest ...]

Without arguments it only uses tools/ip-countries.txt. For all the countries, download the public
tables of the five registries and give them as arguments; the ones of the text file fill the gaps:

    https://ftp.arin.net/pub/stats/arin/delegated-arin-extended-latest
    https://ftp.ripe.net/pub/stats/ripencc/delegated-ripencc-extended-latest
    https://ftp.apnic.net/pub/stats/apnic/delegated-apnic-extended-latest
    https://ftp.lacnic.net/pub/stats/lacnic/delegated-lacnic-extended-latest
    https://ftp.afrinic.net/pub/stats/afrinic/delegated-afrinic-extended-latest

The file: "OMIC", a version, how many countries and their codes, and then for IPv4 and for IPv6 (only
its first 64 bits) how many ranges, where each one starts and the number of its country (0: none).
A range goes on until the next one. Everything is big endian.
"""
import heapq
import ipaddress
import os
import re
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SOURCE = os.path.join(HERE, "ip-countries.txt")
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "ip_countries.bin")
# What each family may take, in bytes. The smallest blocks are left out first.
BUDGETS = {4: 140_000, 6: 55_000}
ENTRY = {4: 5, 6: 9}
CODE = re.compile(r"^[A-Z]{2}$")


def read_text(path):
    """(family, start, end, code) of each block."""
    with open(path, encoding="utf-8") as file:
        for line in file:
            words = line.split("#")[0].split()
            if not words:
                continue
            if not CODE.match(words[0]):
                raise SystemExit(f"{path}: {words[0]} is not a country")
            for text in words[1:]:
                block = ipaddress.ip_network(text)
                shift = 0 if block.version == 4 else 64
                start = int(block.network_address) >> shift
                yield block.version, start, start + max(block.num_addresses >> shift, 1), words[0]


def read_registry(path):
    """registry|code|ipv4|first|addresses|date|status, or ipv6 with the length of the prefix."""
    with open(path, encoding="utf-8") as file:
        for line in file:
            fields = line.strip().split("|")
            if len(fields) < 7 or fields[6] not in ("allocated", "assigned"):
                continue
            # EU, AP and ZZ are not countries.
            if not CODE.match(fields[1]) or fields[1] in ("EU", "AP", "ZZ"):
                continue
            if fields[2] == "ipv4":
                start = int(ipaddress.IPv4Address(fields[3]))
                yield 4, start, start + int(fields[4]), fields[1]
            elif fields[2] == "ipv6" and int(fields[4]) <= 64:
                start = int(ipaddress.IPv6Address(fields[3])) >> 64
                yield 6, start, start + (1 << (64 - int(fields[4]))), fields[1]


def flatten(blocks):
    """Ranges that do not overlap, [(start, code or "")]. The best block of each place: (level, size)."""
    blocks = sorted(blocks)
    edges = sorted({edge for start, end, _, _ in blocks for edge in (start, end)})
    ranges, open_blocks, at = [], [], 0
    for edge in edges:
        while at < len(blocks) and blocks[at][0] == edge:
            start, end, level, code = blocks[at]
            heapq.heappush(open_blocks, (level, end - start, end, code))
            at += 1
        while open_blocks and open_blocks[0][2] <= edge:
            heapq.heappop(open_blocks)
        code = open_blocks[0][3] if open_blocks else ""
        if not ranges or ranges[-1][1] != code:
            ranges.append((edge, code))
    return ranges


def fit(ranges, limit):
    """Leaves out the smallest blocks until there are at most `limit` ranges."""
    smallest = 2
    while len(ranges) > limit:
        kept = []
        for i, (start, code) in enumerate(ranges):
            if i + 1 < len(ranges) and ranges[i + 1][0] - start < smallest:
                code = ""
            if not kept or kept[-1][1] != code:
                kept.append((start, code))
        ranges = kept
        smallest *= 2
    return ranges


def main():
    registry_blocks = {4: [], 6: []}
    for path in sys.argv[1:]:
        for family, start, end, code in read_registry(path):
            registry_blocks[family].append((start, end, 0, code))
    curated_blocks = {4: [], 6: []}
    for family, start, end, code in read_text(SOURCE):
        curated_blocks[family].append((start, end, 1, code))

    ranges = {}
    for family in (4, 6):
        limit = BUDGETS[family] // ENTRY[family]
        curated = curated_blocks[family]
        if registry_blocks[family]:
            # Prune the smallest RIR allocations first, reserving headroom so curated blocks
            # (e.g. 1.1.1.0/24, Google/Cloudflare/Hetzner IPv6) are never evicted.
            curated_edges = 2 * len(curated) + 64
            pruned_rir = fit(flatten(registry_blocks[family]), max(1, limit - curated_edges))
            combined = []
            max_end = 1 << (32 if family == 4 else 64)
            for i, (start, code) in enumerate(pruned_rir):
                if not code:
                    continue
                end = pruned_rir[i + 1][0] if i + 1 < len(pruned_rir) else max_end
                combined.append((start, end, 0, code))
            combined.extend(curated)
            ranges[family] = fit(flatten(combined), limit)
        else:
            ranges[family] = fit(flatten(curated), limit)
    codes = sorted({code for own in ranges.values() for _, code in own if code})
    number = {code: i + 1 for i, code in enumerate(codes)}
    number[""] = 0
    if len(codes) > 255:
        raise SystemExit("too many countries")
    data = b"OMIC" + bytes([1, len(codes)]) + "".join(codes).encode()
    for family, form in ((4, ">I"), (6, ">Q")):
        # The end of the last block may be the end of all the addresses.
        own = [(start, code) for start, code in ranges[family] if start < 1 << (32 if family == 4 else 64)]
        data += struct.pack(">I", len(own))
        data += b"".join(struct.pack(form, start) for start, _ in own)
        data += bytes(number[code] for _, code in own)
    with open(OUT, "wb") as file:
        file.write(data)
    print(f"{len(codes)} countries, {len(ranges[4])} + {len(ranges[6])} ranges, {len(data)} bytes")


main()
