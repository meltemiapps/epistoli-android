#!/usr/bin/env python3
"""Counts the characters in docs/store/PLAY_LISTING.md against Google Play's limits."""
import pathlib, re, sys
text = (pathlib.Path(__file__).parent.parent / "docs/store/PLAY_LISTING.md").read_text()
bad = False
def check(name, value, limit):
    global bad
    ok = 0 < len(value) <= limit
    bad |= not ok
    print(f"{'ok ' if ok else 'BAD'} {name}: {len(value)} of {limit}")
for name, value, limit in re.findall(r"^\| (App name|Short description) \| (.+?) \| (\d+) \|$", text, re.M): check(name, value, int(limit))
check("Full description", text.split("<!-- description:start -->")[1].split("<!-- description:end -->")[0].strip(), 4000)
sys.exit(bad)
