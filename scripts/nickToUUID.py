#!/usr/bin/env python3
"""Prints a nick's offline-mode (v3) UUID and, if there is a Mojang account with that name, its v4 UUID.

Usage: python nickToUUID.py <nick>
"""

import re
import sys

from mc_common import LookupFailed, mojang_profile_by_name, offline_uuid

MOJANG_NAME = re.compile(r"[A-Za-z0-9_]{1,25}")  # anything else cannot be an account, so it is not asked


def main():
    if len(sys.argv) != 2 or sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return 2
    name = sys.argv[1]

    print("Offline UUID (v3) of %s: %s" % (name, offline_uuid(name)))
    try:
        profile = mojang_profile_by_name(name) if MOJANG_NAME.fullmatch(name) else None
    except LookupFailed as e:
        print("Could not ask Mojang: %s" % e)
        return 1

    if profile is None:
        print("No Mojang profile")
        return 0
    player, official = profile
    print("Mojang UUID (v4) of %s: %s" % (official, player))
    if official != name:
        print("Offline UUID (v3) of %s (Mojang's spelling): %s" % (official, offline_uuid(official)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
