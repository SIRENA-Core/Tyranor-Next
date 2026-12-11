#!/usr/bin/env python3
"""Keep Compose dialog footers on the typed DialogActionButton API."""

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE_SETS = ("main", "test", "androidTest")
ACTION_POSITION = {"AppAlertDialog": 3, "AppDialogSpec": 3, "DialogActionButtons": 0}
LEGACY = {"confirmButton", "dismissButton", "buttonArrangement", "showButtonRow"}
TEXT_BUTTONS = {
    "DialogTextButton", "NoRippleTextButton", "NoRippleActionText", "TextButton",
    "OutlinedButton", "FilledTonalButton", "ElevatedButton", "Button", "NoRippleButton",
}
TOKEN = re.compile(
    r'//[^\n]*|/\*|"""[\s\S]*?(?:"""|\Z)|"(?:\\.|[^"\\\n])*"'
    r"|'(?:\\.|[^'\\\n])*'|`[^\n`]+`|\w+|[^\s]"
)
COMMENT_MARK = re.compile(r"/\*|\*/")
IMPORT_ALIAS = re.compile(r"(?m)^\s*import\s+[\w.]+\.(\w+)\s+as\s+(\w+)")


def code_tokens(source):
    """Skip comments and literals while retaining offsets for diagnostics."""
    pos = 0
    while match := TOKEN.search(source, pos):
        value = match[0]
        pos = match.end()
        if value == "/*":
            depth = 1
            for mark in COMMENT_MARK.finditer(source, pos):
                depth += 1 if mark[0] == "/*" else -1
                if depth == 0:
                    pos = mark.end()
                    break
            else:
                return
        elif not value.startswith(("//", '"', "'")):
            yield value.strip("`"), match.start()


def arguments(tokens, opening):
    """Yield each top-level argument, including any nested blocks."""
    depth = 0
    start = opening + 1
    for i in range(start, len(tokens)):
        value, _ = tokens[i]
        if depth == 0 and value in {",", ")"}:
            if i > start:
                yield tokens[start:i]
            if value == ")":
                return
            start = i + 1
        elif value in {"(", "{", "["}:
            depth += 1
        elif value in {")", "}", "]"}:
            depth -= 1


def violations(source):
    tokens = list(code_tokens(source))
    aliases = {alias: name for name, alias in IMPORT_ALIAS.findall(source)}
    for i, (value, start) in enumerate(tokens[:-1]):
        host = aliases.get(value, value)
        if host not in ACTION_POSITION or tokens[i + 1][0] != "(":
            continue
        for index, arg in enumerate(arguments(tokens, i + 1)):
            name, offset = arg[0]
            named = len(arg) > 1 and arg[1][0] in {"=", ":"}
            if named and name in LEGACY:
                yield offset, f"{host} 的 {name} 已停用，请使用 actions"
            is_actions = name == "actions" if named else index == ACTION_POSITION[host]
            if not is_actions:
                continue
            for j, (button, offset) in enumerate(arg[:-1]):
                if aliases.get(button, button) in TEXT_BUTTONS and arg[j + 1][0] in {"(", "{"}:
                    yield offset, f"弹窗按钮区禁止使用 {button}，请声明 DialogActionButton"


def main():
    paths = sorted(
        path for source_set in SOURCE_SETS
        for path in (ROOT / "app" / "src" / source_set).rglob("*.kt")
    )
    count = 0
    for path in paths:
        source = path.read_text(encoding="utf-8")
        for offset, error in violations(source):
            line = source.count("\n", 0, offset) + 1
            print(f"{path.relative_to(ROOT)}:{line}: {error}", file=sys.stderr)
            count += 1
    print(f"Dialog actions: {len(paths)} Kotlin files, {count} violations.")
    return int(count != 0)


if __name__ == "__main__":
    sys.exit(main())
