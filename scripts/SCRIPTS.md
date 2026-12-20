# Utility scripts

Console scripts for working out who is behind a UUID. They need Python 3.8+ and nothing else. Run them from this folder.

Offline-mode (**v3**) UUIDs, which most Carpet bots have, are a hash of the nick. Mojang accounts have **v4** UUIDs.
The third group of a UUID starts with the version: `xxxxxxxx-xxxx-3xxx-...` is v3.

## nickToUUID.py

```
python nickToUUID.py <nick>
```

Prints the v3 UUID of the nick, and the v4 UUID if Mojang has an account with that name, otherwise
`No Mojang profile`.

The v3 UUID is case-sensitive: `steve` and `Steve` give different ones. It is computed from the nick as you type it,
and also from Mojang's spelling if that differs. A Carpet bot with a real account's name usually gets the v4 UUID.

## UUIDtoNick.py

```
python UUIDtoNick.py <uuid or file> [<uuid or file> ...]
```

```
python UUIDtoNick.py 069a79f4-44e9-4726-a5be-fca90e38aaf5
python UUIDtoNick.py b50ad385829d3141a2167e7d7539ba7f another-uuid.json
python UUIDtoNick.py uuids.txt
```

A UUID may be written with or without hyphens, and may end in `.json`, like a stats file. A text file lists UUIDs
separated by commas, spaces, semicolons or new lines.

- **v4** UUIDs are looked up from Mojang, which gives the current name.
- **v3** UUIDs are searched for by hashing names. All of them are searched for at once, so 50 take about as long as 1.

Found names are printed as soon as they are found, and all results at the end. The search stops early when everything
is found. **Ctrl+C** stops it and prints what was found so far.

### Search stages

The script first times a sample of each stage (a few seconds), prints the estimates and runs the quickest stage first.
It uses every CPU thread; lower `PROCESSES` to keep the computer responsive.

| Stage | What it tries |
|---|---|
| Brute force | Every name of up to 5 characters from `a-z A-Z 0-9 _ -`, also `.` and `+` up to 3 characters |
| Dictionary | English and Polish words as `word`, `Word` and `WORD`, optionally followed by one digit |
| Lowercase + digits | Up to 6 lowercase letters followed by up to 2 digits, like `leaves3` or `banana22` |

Polish letters are replaced by plain ones (`żółw` is tried as `zolw`).

A name outside these, such as `DarkWolf` or `Steve_farm`, is not found.

### Settings

They are at the top of `UUIDtoNick.py`.

| Setting | Default | Meaning |
|---|---|---|
| `BRUTE_FORCE_LENGTH` | 5 | Longest name in the brute force |
| `LOWERCASE_LENGTH` | 6 | Most letters in the lowercase stage |
| `MAX_DIGITS` | 2 | Most digits after those letters |
| `WORD_LISTS` | en, pl | Word lists to download and use |
| `WORD_SUFFIXES` | none, 0-9 | What may follow a word |
| `PROCESSES` | all threads | Worker processes |

One more character makes the brute force 64 times longer, and one more letter makes the lowercase stage 26 times
longer. As a rough guide, at 8 million names a second (a 12-thread desktop):

| Length | Brute force | Lowercase + up to 2 digits |
|---|---|---|
| 5 | 2 minutes | 3 minutes |
| 6 | 2.5 hours | 1 hour |
| 7 | 6 days | 31 hours |

### Word lists

They are downloaded on the first run into `scripts/wordlists/` (not part of the repository), from
[FrequencyWords](https://github.com/hermitdave/FrequencyWords) by Hermit Dave, licensed CC BY-SA 4.0. Delete the folder
to download them again. To add a language, add a line to `WORD_LISTS`.
