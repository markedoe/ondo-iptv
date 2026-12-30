#!/usr/bin/env python3
"""Every Android test class (app and core, unit and device tests) takes HangGuard as its first rule.

HangGuard (android/*/src/test/.../HangGuard.kt) fails a test that runs over its time with every thread's stack in the
log, instead of the CI job waiting in silence until its own timeout. A test class without it can hang unnamed again.
A class with a @Test needs `@get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard(…)` in its body, in code (not
in a comment), with a time limit of at most MAX_LIMIT_SECONDS written as a number (or the default).

Every class declaration counts, whatever its modifiers, annotations or indentation (abstract, private, final, sealed,
nested, `@RunWith(…) class X`), and every spelling of the test annotation (`@Test`, `@org.junit.Test`, an import
alias).

Usage: check_hang_guard.py [repository root]. Exit code 1 lists the classes without it.
"""
import re
import sys
from pathlib import Path

ROOT = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[2]
# The test source sets of every Android module: test, androidTest, testDebug…
SOURCES = sorted(path for path in ROOT.glob("android/*/src/*") if path.is_dir() and "test" in path.name.lower())
CLASS = re.compile(
    r"(?m)^[ \t]*(?:@[\w.]+(?:\([^)\n]*\))?\s+)*"
    r"(?:(?:public|internal|private|protected|open|abstract|final|sealed|data|inner|enum|annotation)\s+)*"
    r"class\s+(\w+)")
GUARD = re.compile(r"@get:Rule\(\s*order\s*=\s*Int\.MIN_VALUE\s*\)\s*val\s+hangGuard\s*=\s*HangGuard\(([^)]*)\)")
# Above this, HangGuard would stop nothing before the CI job's own timeout.
MAX_LIMIT_SECONDS = 900


def without_comments(text: str) -> str:
    """Kotlin without its comments, and with its strings blanked (plain and raw: a brace or a `//` in a string is
    text); line breaks kept."""
    out, index = [], 0
    while index < len(text):
        if text.startswith("//", index):
            end = text.find("\n", index)
            index = len(text) if end < 0 else end
        elif text.startswith("/*", index):
            end = text.find("*/", index + 2)
            end = len(text) if end < 0 else end + 2
            out.append(re.sub(r"[^\n]", " ", text[index:end]))
            index = end
        elif text.startswith('"""', index):
            end = text.find('"""', index + 3)
            end = len(text) if end < 0 else end + 3
            while text.startswith('"', end):  # """…""""" ends at its last quote
                end += 1
            out.append('"' + re.sub(r"[^\n]", " ", text[index + 1:end - 1]) + '"')
            index = end
        elif text[index] == '"':
            end = index + 1
            while end < len(text) and text[end] not in '"\n':
                end += 2 if text[end] == "\\" else 1
            out.append('"' + " " * (end - index - 1) + '"')
            index = end + 1
        elif text[index] == "'":
            end = text.find("'", index + 2 if text.startswith("'\\", index) else index + 1)
            end = index if end < 0 or end - index > 8 else end
            out.append(text[index:end + 1])
            index = end + 1
        else:
            out.append(text[index])
            index += 1
    return "".join(out)


def test_annotation(text: str):
    """The test annotation of a file: @Test, @org.junit.Test, and any name `import org.junit.Test as X` gives it."""
    aliases = re.findall(r"(?m)^import\s+org\.junit(?:\.jupiter\.api)?\.Test\s+as\s+(\w+)", text)
    names = "|".join(["(?:[\\w.]*\\.)?Test"] + [re.escape(alias) for alias in aliases])
    return re.compile(rf"@(?:{names})\b(?!\w)")


def guard_problem(body: str):
    """None when the class body has the guard with a limit in bounds, else what is wrong."""
    match = GUARD.search(body)
    if not match:
        return "no HangGuard"
    arguments = match.group(1).strip()
    named = re.search(r"\blimitSeconds\s*=\s*([^,]+)", arguments)
    first = arguments.split(",")[0].strip()
    value = named.group(1) if named else (first if first and "=" not in first else None)
    if value is None:
        return None  # the default limit
    number = re.fullmatch(r"(\d[\d_]*)L?", value.strip())
    if not number or int(number.group(1).replace("_", "")) > MAX_LIMIT_SECONDS:
        return f"HangGuard({arguments}): its limit must be a number of seconds up to {MAX_LIMIT_SECONDS}"
    return None


def body_span(text: str, start: int):
    """(start, end) of the braces of the class declared at [start], or None for a class without a body."""
    depth, index = 0, start
    while index < len(text):
        char = text[index]
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        elif char == "{" and depth == 0:
            level = 0
            for end in range(index, len(text)):
                level += {"{": 1, "}": -1}.get(text[end], 0)
                if level == 0:
                    return index, end + 1
            return index, len(text)
        elif char == "\n" and depth == 0 and not text[:index].rstrip().endswith((",", ":")):
            return None
        index += 1
    return None


def missing(path: Path) -> list[str]:
    text = without_comments(path.read_text(encoding="utf-8"))
    test = test_annotation(text)
    if not test.search(text):
        return []
    spans = []
    for match in CLASS.finditer(text):
        span = body_span(text, match.end())
        if span:
            spans.append((match.group(1), *span))
    names = []
    for name, start, end in spans:
        # The class's own body: the bodies of the classes nested in it are theirs.
        own = text[start:end]
        for _, inner_start, inner_end in spans:
            if start < inner_start and inner_end <= end:
                own = own[:inner_start - start] + " " * (inner_end - inner_start) + own[inner_end - start:]
        if test.search(own):
            problem = guard_problem(own)
            if problem:
                names.append(name + ("" if problem == "no HangGuard" else f" ({problem})"))
    return names


def main() -> int:
    problems = [
        f"{path.relative_to(ROOT)}: {name}"
        for source in SOURCES
        for path in sorted(source.rglob("*.kt"))
        for name in missing(path)
    ]
    if problems:
        print("Test classes without HangGuard as their first rule:")
        print("\n".join(f"  {problem}" for problem in problems))
        return 1
    print("Every Android test class has HangGuard.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
