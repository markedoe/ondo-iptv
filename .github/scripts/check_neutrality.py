#!/usr/bin/env python3
"""The repository stays neutral (CLAUDE.md): no other IPTV app is named, IPTV is never called free, and
tests and comments use fictional channels, not real ones.

File names are checked as well as contents, and a wording split over two lines ("Watch free" / "IPTV") is read as one.
A text file that is not UTF-8 (UTF-16 with its byte order mark is read as such) cannot be checked, so it is a problem
too; a file with NUL bytes and no byte order mark is binary and skipped.

Usage: check_neutrality.py [repository root]. Exit code 1 lists each place found.
"""
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[2]
# The rules themselves, and the tests that show they work, contain the words.
EXCLUDED = {".github/scripts/check_neutrality.py", ".github/scripts/tests/test_checks.py"}
BINARY = {".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".icns", ".gz", ".zip", ".jar", ".aab", ".apk",
          ".pdf", ".ttf", ".otf", ".car", ".p8", ".jks", ".keystore", ".pyc", ".mp4", ".mov"}

RULES = [
    ("names another IPTV app", re.compile(
        r"(?i)\b(?:tivimate|iptv\s*smarters|smarters\s*pro|gse\s*smart|perfect\s*player|ott\s*navigator|siptv|"
        r"smart\s*iptv|iptv\s*simple|iptvnator|purple\s*player|xciptv|implayer|flex\s*iptv|televizo|ott\s*player|iptvx|"
        r"plex)\b|\bkodi's\b|\b(?:like|than|alternative to|instead of|replaces?)\s+kodi\b")),
    # In every language of the apps and their listings. No `\b` next to Chinese, Arabic or Hindi words:
    # Chinese has no spaces ("最佳免费IPTV"), and a letter followed by "IPTV" is no word boundary.
    ("calls IPTV free", re.compile(
        r"(?i)\bfree[\s-]*iptv\b|\biptv[\s-]*(?:for\s+)?free\b"
        # With a word or two between: "IPTV 100% free", "IPTV totally free", "free live TV channels", "free m3u
        # playlists", "free Xtream IPTV lists".
        r"|\biptv[\s-]+(?:(?:100\s*%|totally|completely|entirely|really|always|is|are|and|for|at\s+no\s+cost,?)\s+)+free\b"
        r"|\bfree[\s-]+(?:[\w-]+[\s-]+){0,2}(?:iptv|m3u8?|xtream|playlists?|(?:tv\s+)?channels)\b"
        # French, Spanish, Portuguese: gratuit(e)(s), gratuito/a(s), gratis, grátis, de graça.
        r"|\biptv\s+(?:gratuit[eoa]?s?|gratuitement|gr[aá]tis|de\s+gra[çc]a)\b|\b(?:gratuit[eoa]?s?|gr[aá]tis)\s+iptv\b"
        r"|\b(?:cha[iî]nes|canales|canais|listas?|listes?)\s+(?:iptv\s+)?(?:gratuit[eoa]?s|gr[aá]tis)\b"
        # Chinese (simplified and traditional): 免费IPTV, 免费的IPTV, IPTV免费.
        r"|免[费費]\s*的?\s*iptv|iptv\s*免[费費]"
        # Arabic: IPTV مجاني / مجانية / مجانا, and the reverse order.
        r"|iptv\s*مجان[؀-ۿ]*|مجان[؀-ۿ]*\s*iptv"
        # Hindi: मुफ़्त / मुफ्त (with or without the nukta, precomposed or not) IPTV, and the reverse order.
        r"|मु(?:फ़?|फ़)्त\s*iptv|iptv\s*मु(?:फ़?|फ़)्त")),
    ("uses a real channel name (tests and comments use fictional ones)", re.compile(
        r"\b(?:TF ?1|BFMTV|CNews|beIN|France (?:[2-5]|24)|M6|Arte|BBC (?:One|Two|News)|CNN|ESPN|Sky (?:Sports|News)|RTL (?:Television|Zwei|Nitro|9)|"
        r"Canal Plus|Eurosport|RMC Sport)\b|Canal\+")),
]


# The words of "calls IPTV free": a wording split over two lines ("Watch free" / "IPTV") has one on either line.
FREE_HINT = re.compile(r"(?i)free|gratu|gr[aá]tis|gra[çc]a|免|مجان|मु")


def files(root: Path):
    try:
        listed = subprocess.run(["git", "-C", str(root), "ls-files"], capture_output=True, text=True, check=True).stdout.split("\n")
        paths = [root / name for name in listed if name]
    except (OSError, subprocess.CalledProcessError):
        paths = [path for path in root.rglob("*") if ".git" not in path.parts]
    for path in sorted(paths):
        relative = path.relative_to(root).as_posix()
        if path.is_file() and path.suffix.lower() not in BINARY and relative not in EXCLUDED:
            yield path, relative


def read_text(path: Path):
    """The text of a file, or None for a binary one; raises UnicodeDecodeError for text it cannot read."""
    data = path.read_bytes()
    for bom, encoding in ((b"\xef\xbb\xbf", "utf-8-sig"), (b"\xff\xfe", "utf-16"), (b"\xfe\xff", "utf-16")):
        if data.startswith(bom):
            return data.decode(encoding)
    if b"\0" in data:
        return None
    return data.decode("utf-8")


def main() -> int:
    problems = []
    for path, relative in files(ROOT):
        for reason, pattern in RULES:
            match = pattern.search(relative)
            if match:
                problems.append(f"{relative}: its name {reason}: {match.group(0)!r}")
        try:
            text = read_text(path)
        except UnicodeDecodeError:
            problems.append(f"{relative}: not UTF-8 text, so it cannot be checked (save it as UTF-8)")
            continue
        if text is None:
            continue
        lines = text.split("\n")
        # The lines a wording over a line break could start or end on (a quick look before the rules).
        hinted = [bool(FREE_HINT.search(line)) for line in lines]
        for number, line in enumerate(lines, start=1):
            for reason, pattern in RULES:
                match = pattern.search(line)
                if match:
                    problems.append(f"{relative}:{number}: {reason}: {match.group(0)!r}")
                elif reason == "calls IPTV free" and number < len(lines) and (hinted[number - 1] or hinted[number]) \
                        and not pattern.search(lines[number]):
                    # Over the line break: "Watch free" / "IPTV".
                    match = pattern.search(line + " " + lines[number])
                    if match:
                        problems.append(f"{relative}:{number}-{number + 1}: {reason}: {match.group(0)!r}")
    for problem in problems:
        print(f"::error::{problem}")
    print(f"{len(problems)} problem(s).")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
