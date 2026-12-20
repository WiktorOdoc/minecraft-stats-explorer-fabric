"""Shared by nickToUUID.py and UUIDtoNick.py: offline-mode UUIDs and the Mojang API. Standard library only."""

import hashlib
import json
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

NAME_URL = "https://api.mojang.com/users/profiles/minecraft/"
PROFILE_URL = "https://sessionserver.mojang.com/session/minecraft/profile/"
RATE_LIMIT_WAIT_SECONDS = 30
ATTEMPTS = 3


class LookupFailed(Exception):
    """Mojang could not be asked, which says nothing about whether the account exists."""


def offline_uuid(name):
    """The version 3 UUID of an offline-mode player (and of most Carpet bots). Case matters."""
    digest = hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest()
    return uuid.UUID(bytes=digest, version=3)


def _get_json(url):
    """The response as a dict, or None if Mojang says there is no such account."""
    request = urllib.request.Request(url, headers={"User-Agent": "stats-explorer-scripts"})
    error = "no answer"
    for attempt in range(ATTEMPTS):
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                body = response.read()
                return json.loads(body) if response.status == 200 and body else None
        except urllib.error.HTTPError as e:
            if e.code in (204, 404):
                return None
            error = "HTTP %d" % e.code
            if e.code != 429:
                break
            if attempt + 1 < ATTEMPTS:
                print("Mojang rate limit hit, waiting %d s..." % RATE_LIMIT_WAIT_SECONDS)
                time.sleep(RATE_LIMIT_WAIT_SECONDS)
        except (OSError, ValueError) as e:
            error = str(e)
            break
    raise LookupFailed(error)


def mojang_profile_by_name(name):
    """(uuid, official spelling) of the account with this name, or None if there is none."""
    result = _get_json(NAME_URL + urllib.parse.quote(name, safe=""))
    return None if result is None else (uuid.UUID(result["id"]), result["name"])


def mojang_name_by_uuid(player):
    """The current name of the account with this UUID, or None if there is none."""
    result = _get_json(PROFILE_URL + player.hex)
    return None if result is None else result["name"]
