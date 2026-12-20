#!/usr/bin/env python3
"""Finds the nicks behind UUIDs. v4 UUIDs are looked up from Mojang, v3 (offline) UUIDs are searched for by hashing
names. All v3 UUIDs are searched for at once, so many take about as long as one.

Usage: python UUIDtoNick.py <uuid or file> [<uuid or file> ...]

A UUID may have hyphens or not, and may end in .json. A file lists UUIDs separated by commas, spaces or new lines.
"""

import collections
import functools
import hashlib
import itertools
import multiprocessing
import os
import re
import signal
import string
import sys
import time
import unicodedata
import urllib.request
import uuid

from mc_common import LookupFailed, mojang_name_by_uuid

# ---- search settings: edit these ----

# Every name of up to this many characters from ALL_CHARACTERS. Each further character takes 64 times longer.
BRUTE_FORCE_LENGTH = 5
# Lowercase letters (up to this many) followed by up to MAX_DIGITS digits, like leaves3 or banana22.
# Each further letter takes 26 times longer.
LOWERCASE_LENGTH = 6
MAX_DIGITS = 2
# Carpet also accepts these, so names of up to SPECIAL_LENGTH characters are tried with them too.
SPECIAL_CHARACTERS = ".+"
SPECIAL_LENGTH = 3
# Word lists (most frequent word first), downloaded once into scripts/wordlists/. Add a language by adding a line.
WORD_LISTS = {
    "en": "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_full.txt",
    "pl": "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/pl/pl_full.txt",
}
WORD_SUFFIXES = [""] + list(string.digits)
PROCESSES = os.cpu_count() or 1

# ---- the rest ----

ALL_CHARACTERS = string.ascii_letters + string.digits + "_-"
MAX_NAME_LENGTH = 16
PREFIX = b"OfflinePlayer:"
WORD_LIST_DIRECTORY = os.path.join(os.path.dirname(os.path.abspath(__file__)), "wordlists")
WORDS_PER_TASK = 2000
CALIBRATION_SECONDS = 2.0


# ---- input ----

def parse_uuid(text):
    """A UUID written with or without hyphens, possibly as a stats file name or path; None if it is not one."""
    name = re.split(r"[\\/]", text.strip().strip("\"'"))[-1]
    if name.lower().endswith(".json"):
        name = name[:-len(".json")]
    if not re.fullmatch(r"[0-9a-fA-F]{32}|[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}", name):
        return None
    return uuid.UUID(name)


def read_arguments(arguments):
    """The UUIDs in the arguments and files, without duplicates, in order."""
    found = {}
    for argument in arguments:
        player = parse_uuid(argument)
        if player is not None:
            found[player] = None
        elif os.path.isfile(argument):
            with open(argument, encoding="utf-8-sig", errors="replace") as file:
                for part in re.split(r"[\s,;]+", file.read()):
                    if not part:
                        continue
                    player = parse_uuid(part)
                    if player is None:
                        print("Skipping '%s' in %s: not a UUID" % (part, argument))
                    else:
                        found[player] = None
        else:
            print("Skipping '%s': neither a UUID nor a file" % argument)
    return list(found)


# ---- hashing, in the worker processes ----

_targets = frozenset()


def possible_digests(player):
    """Making a v3 UUID overwrites 6 bits of the MD5, so these 64 digests all give this UUID. Comparing digests with
    them is faster than turning every digest into a UUID."""
    raw = bytearray(player.bytes)
    for version_bits in range(16):
        for variant_bits in range(4):
            raw[6] = (version_bits << 4) | (player.bytes[6] & 0x0F)
            raw[8] = (variant_bits << 6) | (player.bytes[8] & 0x3F)
            yield bytes(raw)


def init_worker(players):
    global _targets
    signal.signal(signal.SIGINT, signal.SIG_IGN)  # Ctrl+C is handled by the main process
    _targets = frozenset(digest for player in players for digest in possible_digests(player))


def to_uuid(digest):
    return uuid.UUID(bytes=digest, version=3)


def check(names):
    """The (uuid, name) pairs among these names (bytes) that are being searched for."""
    md5 = hashlib.md5
    digests = [md5(PREFIX + name).digest() for name in names]
    if _targets.isdisjoint(digests):
        return []
    return [(to_uuid(digest), name.decode()) for name, digest in zip(names, digests) if digest in _targets]


@functools.lru_cache(maxsize=8)
def endings(characters, length):
    return ["".join(part).encode() for part in itertools.product(characters, repeat=length)]


def run_task(task):
    """Returns (number of names tried, matches)."""
    kind = task[0]
    if kind == "brute":  # every ending of one beginning
        _, prefix, characters, length = task
        head = prefix.encode()
        names = [head + ending for ending in endings(characters, length)]
    elif kind == "lowercase":
        _, prefix, length, suffixes = task
        head = prefix.encode()
        names = [head + ending + suffix for ending in endings(string.ascii_lowercase, length) for suffix in suffixes]
    else:  # words
        _, words = task
        suffixes = [suffix.encode() for suffix in WORD_SUFFIXES]
        names = []
        for word in words:
            for form in {word, word.capitalize(), word.upper()}:
                encoded = form.encode()
                names.extend(encoded + suffix for suffix in suffixes if len(encoded) + len(suffix) <= MAX_NAME_LENGTH)
    return len(names), check(names)


# ---- the stages ----

class Stage:
    def __init__(self, title, size, tasks, skip=0):
        self.title = title
        self.skip = skip    # first tasks not to time, as they are tiny (names of one and two characters)
        self.size = size    # how many names it tries
        self.tasks = tasks  # a function returning a new iterator over its tasks
        self.seconds = 0.0


def brute_parts():
    """(characters, name length) for every length of the brute force."""
    for length in range(1, BRUTE_FORCE_LENGTH + 1):
        special = length <= SPECIAL_LENGTH
        yield ALL_CHARACTERS + (SPECIAL_CHARACTERS if special else ""), length


def brute_stage():
    def tasks():
        for characters, length in brute_parts():
            tail = min(length, 3)
            for prefix in itertools.product(characters, repeat=length - tail):
                yield "brute", "".join(prefix), characters, tail

    size = sum(len(characters) ** length for characters, length in brute_parts())
    return Stage("All names up to %d characters" % BRUTE_FORCE_LENGTH, size, tasks, skip=500)


def lowercase_parts():
    """(number of letters, digit endings) without the names the brute force tries anyway."""
    for letters in range(1, min(LOWERCASE_LENGTH, MAX_NAME_LENGTH) + 1):
        suffixes = [""]
        for digits in range(1, MAX_DIGITS + 1):
            suffixes += ["".join(part) for part in itertools.product(string.digits, repeat=digits)]
        suffixes = [s.encode() for s in suffixes if BRUTE_FORCE_LENGTH < letters + len(s) <= MAX_NAME_LENGTH]
        if suffixes:
            yield letters, suffixes


def lowercase_stage():
    def tasks():
        for letters, suffixes in lowercase_parts():
            tail = min(letters, 2)
            for prefix in itertools.product(string.ascii_lowercase, repeat=letters - tail):
                yield "lowercase", "".join(prefix), tail, suffixes

    size = sum(26 ** letters * len(suffixes) for letters, suffixes in lowercase_parts())
    return Stage("Up to %d lowercase letters + up to %d digits" % (LOWERCASE_LENGTH, MAX_DIGITS), size, tasks,
                 skip=500)


def plain_letters(word):
    """The word as someone would type it in a nick: zolw for żółw."""
    word = word.lower().replace("ł", "l")
    return "".join(c for c in unicodedata.normalize("NFKD", word) if not unicodedata.combining(c))


def load_words():
    words = {}  # used as an ordered set
    os.makedirs(WORD_LIST_DIRECTORY, exist_ok=True)
    for language, url in WORD_LISTS.items():
        path = os.path.join(WORD_LIST_DIRECTORY, language + ".txt")
        if not os.path.isfile(path):
            print("Downloading the '%s' word list (once)..." % language)
            try:
                urllib.request.urlretrieve(url, path + ".part")
                os.replace(path + ".part", path)
            except OSError as e:
                print("Could not download it, continuing without: %s" % e)
                continue
        with open(path, encoding="utf-8", errors="replace") as file:
            for line in file:
                word = plain_letters(line.split(" ", 1)[0].strip())
                if re.fullmatch(r"[a-z0-9_]{1,16}", word):
                    words[word] = None
    return list(words)


def word_stage():
    words = load_words()

    def tasks():
        for start in range(0, len(words), WORDS_PER_TASK):
            yield "words", words[start:start + WORDS_PER_TASK]

    forms = sum(len({w, w.capitalize(), w.upper()}) for w in words)
    return Stage("Dictionary words (%s), optionally + one digit" % ", ".join(WORD_LISTS), forms * len(WORD_SUFFIXES),
                 tasks)


# ---- running them ----

def in_parallel(pool, tasks):
    """Results of the tasks as they finish, with only a few queued at a time: there can be millions of them."""
    pending = collections.deque()
    for task in tasks:
        pending.append(pool.apply_async(run_task, (task,)))
        if len(pending) >= PROCESSES * 3:
            yield wait(pending.popleft())
    while pending:
        yield wait(pending.popleft())


def wait(result):
    while not result.ready():
        result.wait(0.2)  # with a timeout, so Ctrl+C gets through on Windows
    return result.get()


def estimate(pool, stage):
    """Runs a sample of the stage for a moment to see how fast it goes. Nothing found here is lost: the stage runs
    again from the start."""
    sample = list(itertools.islice(stage.tasks(), stage.skip, stage.skip + PROCESSES * 8)) or list(stage.tasks())
    if not sample:
        return
    start = time.perf_counter()
    # Stop adding tasks after a moment, then wait for the queued ones, so none are left to slow the next estimate.
    timed = itertools.takewhile(lambda _: time.perf_counter() - start < CALIBRATION_SECONDS, itertools.cycle(sample))
    tried = sum(count for count, _ in in_parallel(pool, timed))
    stage.seconds = stage.size / (tried / (time.perf_counter() - start))


def duration(seconds):
    if seconds < 90:
        return "%d s" % max(1, round(seconds))
    if seconds < 5400:
        return "%d min" % round(seconds / 60)
    if seconds < 172800:
        return "%.1f hours" % (seconds / 3600)
    return "%.0f days" % (seconds / 86400)


def run_stage(pool, stage, missing, found):
    start = time.perf_counter()
    reported = start
    tried = 0
    for count, matches in in_parallel(pool, stage.tasks()):
        tried += count
        for player, name in matches:
            if player in missing:
                missing.remove(player)
                found[player] = name
                print("\r%-70s" % ("  Found: %s = %s" % (player, name)))
        if not missing:
            break
        now = time.perf_counter()
        if now - reported >= 2:
            reported = now
            left = (stage.size - tried) * (now - start) / tried
            print("\r%-70s" % ("  %.1f%%, about %s left" % (100 * tried / stage.size, duration(left))), end="",
                  flush=True)
    print("\r%-70s" % ("  Done in %s" % duration(time.perf_counter() - start)))


def search(players, found):
    print("\nSearching for %d offline (v3) UUIDs on %d processes. Ctrl+C stops." % (len(players), PROCESSES))
    missing = set(players)
    stages = [brute_stage(), word_stage(), lowercase_stage()]
    pool = multiprocessing.Pool(PROCESSES, init_worker, (players,))
    try:
        print("Estimating...")
        for stage in stages:
            estimate(pool, stage)
        stages.sort(key=lambda s: s.seconds)
        for number, stage in enumerate(stages, 1):
            print("  %d. %s: about %s" % (number, stage.title, duration(stage.seconds)))
        for number, stage in enumerate(stages, 1):
            if not missing:
                break
            print("\nStage %d: %s (about %s)" % (number, stage.title, duration(stage.seconds)))
            run_stage(pool, stage, missing, found)
    finally:
        pool.terminate()
        pool.join()


def main():
    if len(sys.argv) < 2 or sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return 2
    players = read_arguments(sys.argv[1:])
    if not players:
        print("No UUIDs given")
        return 2

    found = {}
    notes = {}
    interrupted = False
    try:
        for player in players:
            if player.version == 4:
                try:
                    name = mojang_name_by_uuid(player)
                    if name is None:
                        notes[player] = "no Mojang profile"
                    else:
                        found[player] = name
                except LookupFailed as e:
                    notes[player] = "could not ask Mojang: %s" % e
            elif player.version != 3:
                notes[player] = "version %d UUID: neither a Mojang nor an offline one" % player.version

        offline = [player for player in players if player.version == 3]
        if offline:
            search(offline, found)
    except KeyboardInterrupt:
        interrupted = True
        print("\nStopped.")

    print("\nResults:")
    for player in players:
        print("  %s  %s" % (player, found.get(player) or "(%s)" % notes.get(player, "not found")))
    return 130 if interrupted else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(errors="replace")  # an old console encoding must not end a long search
    sys.exit(main())
