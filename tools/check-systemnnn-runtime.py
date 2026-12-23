#!/usr/bin/env python3
"""Verify the pinned SystemNNN runtime against its lock, source record and JNI contract."""

import argparse
from hashlib import sha256
from io import BytesIO
import lzma
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "engine/src/main"
LOCK_PATH = ROOT / "gradle/systemnnn.properties"
LIBRARY_NAME = "libsystemnnn.so"
LIBRARY_PATH = ROOT / "build/systemnnn-runtime/arm64-v8a" / LIBRARY_NAME
SOURCE_NOTE_PATH = ENGINE / "assets/licenses/systemnnn/ffmpeg-source.txt"
PACK_PATH = "assets/engine-runtime/systemnnn.zip.xz"
ALLOWED_LOCK_KEYS = {"release", LIBRARY_NAME}
JNI_CLASSES = ("NativeGame", "NativeUiPreview", "MoviePlayback")


def sdk_directories():
    try:
        properties = (ROOT / "local.properties").read_text(encoding="utf-8", errors="replace")
    except OSError:
        properties = ""
    configured = re.search(r"^[ \t]*sdk\.dir[ \t]*=[ \t]*([^\r\n]+)", properties, re.MULTILINE)
    if configured and (directory := configured[1].strip()):
        yield Path(re.sub(r"\\([\\:= ])", r"\1", directory))
    for variable in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if directory := os.environ.get(variable):
            yield Path(directory)
    if sys.platform == "win32":
        if directory := os.environ.get("LOCALAPPDATA"):
            yield Path(directory) / "Android/Sdk"
    elif sys.platform == "darwin":
        yield Path.home() / "Library/Android/sdk"
    elif sys.platform == "linux":
        yield Path.home() / "Android/Sdk"


def nm_candidates():
    if llvm_nm := shutil.which("llvm-nm"):
        yield llvm_nm
    ndks = []
    for variable in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT"):
        if directory := os.environ.get(variable):
            ndks.append(Path(directory))
    for sdk in sdk_directories():
        ndks.extend(sorted((sdk / "ndk").glob("*"), reverse=True))
        ndks.append(sdk / "ndk-bundle")
    host = "windows" if sys.platform == "win32" else sys.platform
    executable = "llvm-nm.exe" if host == "windows" else "llvm-nm"
    for ndk in ndks:
        for llvm_nm in sorted((ndk / "toolchains/llvm/prebuilt").glob(f"{host}-*/bin/{executable}")):
            yield str(llvm_nm)
    if nm := shutil.which("nm"):
        yield nm


def read_exports(library: Path, override):
    failures = {}
    candidates = (override,) if override is not None else nm_candidates()
    for nm in candidates:
        if nm in failures:
            continue
        try:
            output = subprocess.check_output(
                [nm, "-D", "--defined-only", "-j", str(library)],
                stderr=subprocess.PIPE, text=True, errors="replace",
            )
            return set(output.splitlines())
        except OSError as error:
            failures[nm] = str(error)
        except subprocess.CalledProcessError as error:
            stderr = error.stderr.strip().splitlines()
            failures[nm] = stderr[0] if stderr else f"exit status {error.returncode}"
    print("No compatible nm could read the SystemNNN ELF exports. "
          "Install the Android NDK or pass --nm with the path to its llvm-nm.", file=sys.stderr)
    for nm, detail in failures.items():
        print(f"  {nm}: {detail}", file=sys.stderr)
    return None


def read_lock() -> dict:
    text = LOCK_PATH.read_text(encoding="utf-8")
    pins = {}
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        if not separator:
            raise ValueError(f"line {number}: expected key=value")
        if key not in ALLOWED_LOCK_KEYS:
            raise ValueError(f"line {number}: unexpected key {key!r}")
        if key in pins:
            raise ValueError(f"line {number}: duplicate key {key!r}")
        pins[key] = value
    if set(pins) != ALLOWED_LOCK_KEYS:
        missing = sorted(ALLOWED_LOCK_KEYS - set(pins))
        raise ValueError(f"expected exactly release and {LIBRARY_NAME}, missing {missing}")
    if not re.fullmatch(r"native-arm64-[0-9a-f]{7}-[0-9]+", pins["release"]):
        raise ValueError(f"invalid release {pins['release']!r}")
    if not re.fullmatch(r"[0-9a-f]{64}", pins[LIBRARY_NAME]):
        raise ValueError(f"invalid {LIBRARY_NAME} SHA-256 {pins[LIBRARY_NAME]!r}")
    return pins


def read_source_note(pins: dict):
    note = SOURCE_NOTE_PATH.read_text(encoding="utf-8")
    if "PorisRora" in note:
        raise ValueError("must not cite PorisRora repositories as the source of the pinned runtime")
    source_lines = re.findall(r"^Emberfall native build source: (.*)$", note, re.MULTILINE)
    if len(source_lines) != 1:
        raise ValueError("expected exactly one 'Emberfall native build source:' line")
    source = re.fullmatch(
        r"https://github\.com/SIRENA-Core/SystemNNN-Emberfall/tree/([0-9a-f]{40})",
        source_lines[0],
    )
    if source is None:
        raise ValueError(
            "Emberfall native build source must be "
            "https://github.com/SIRENA-Core/SystemNNN-Emberfall/tree/<40 lowercase hex>"
        )
    commit = source[1]
    release_lines = re.findall(r"^Emberfall release: (.*)$", note, re.MULTILINE)
    if len(release_lines) != 1:
        raise ValueError("expected exactly one 'Emberfall release:' line")
    release = release_lines[0]
    release_match = re.fullmatch(r"native-arm64-([0-9a-f]{7})-([0-9]+)", release)
    if release_match is None:
        raise ValueError(f"invalid Emberfall release {release!r}")
    if release != pins["release"]:
        raise ValueError(f"Emberfall release {release!r} does not match locked release {pins['release']!r}")
    if release_match[1] != commit[:7]:
        raise ValueError(f"Emberfall release {release!r} does not match source commit {commit}")
    library_lines = re.findall(
        r"^libsystemnnn\.so: ([0-9]+) bytes, SHA-256 ([0-9a-f]{64})$", note, re.MULTILINE
    )
    if len(library_lines) != 1:
        raise ValueError("expected exactly one 'libsystemnnn.so: <size> bytes, SHA-256 <digest>' line")
    size_text, digest = library_lines[0]
    return commit, release, int(size_text), digest


def verify_elf(data: bytes) -> None:
    if len(data) < 64 or data[:4] != b"\x7fELF":
        raise ValueError("Expected an ELF64 AArch64 shared library for SystemNNN.")
    if data[4] != 2 or data[5] != 1 or data[6] != 1:
        raise ValueError("Expected a 64-bit little-endian ELF for SystemNNN.")
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    if e_type != 3:
        raise ValueError("Expected an ET_DYN shared library for SystemNNN.")
    if e_machine != 183:
        raise ValueError("Expected an AArch64 (EM_AARCH64) library for SystemNNN.")


def expected_jni_symbols() -> list:
    java = ENGINE / "java/com/tyranor/runtime/systemnnn"
    symbols = []
    for name in JNI_CLASSES:
        methods = re.findall(
            r"\bstatic\s+native\s+[\w\[\]]+\s+(\w+)\s*\(",
            (java / f"{name}.java").read_text(encoding="utf-8"),
        )
        if not methods:
            raise ValueError(f"no static native declarations found in {name}.java")
        for method in methods:
            symbols.append(f"Java_com_tyranor_runtime_systemnnn_{name}_{method.replace('_', '_1')}")
    return symbols


def verify_packaged_library(apk: Path, data: bytes) -> None:
    with zipfile.ZipFile(apk) as package:
        names = package.namelist()
        if any(name.startswith("lib/") and Path(name).name == LIBRARY_NAME for name in names):
            raise ValueError(f"{LIBRARY_NAME} must only ship in the runtime pack")
        if names.count(PACK_PATH) != 1:
            raise ValueError(f"Expected one {PACK_PATH} in the APK, found {names.count(PACK_PATH)}")
        container = lzma.decompress(package.read(PACK_PATH))
    with zipfile.ZipFile(BytesIO(container)) as runtime:
        entries = runtime.namelist()
        if entries != [LIBRARY_NAME]:
            raise ValueError(f"Expected only {LIBRARY_NAME} in the runtime pack, found {entries}")
        if runtime.read(LIBRARY_NAME) != data:
            raise ValueError("Packaged SystemNNN runtime does not match the verified source library")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--nm", help="path to a compatible llvm-nm or GNU nm (override auto-discovery)")
    parser.add_argument("--apk", type=Path, help="also verify the APK's SystemNNN runtime pack")
    args = parser.parse_args()

    try:
        pins = read_lock()
    except (OSError, ValueError) as error:
        print(f"Invalid SystemNNN version lock {LOCK_PATH}: {error}", file=sys.stderr)
        return 1
    try:
        commit, release, note_size, note_digest = read_source_note(pins)
    except (OSError, ValueError) as error:
        print(f"Invalid SystemNNN source record {SOURCE_NOTE_PATH}: {error}", file=sys.stderr)
        return 1

    try:
        data = LIBRARY_PATH.read_bytes()
    except OSError as error:
        print(
            f"Cannot read {LIBRARY_PATH}: {error}. "
            "Run ./gradlew fetchSystemNnnRuntime to download and verify the pinned release.",
            file=sys.stderr,
        )
        return 1
    try:
        verify_elf(data)
    except ValueError as error:
        print(str(error), file=sys.stderr)
        return 1
    actual_digest = sha256(data).hexdigest()
    if len(data) != note_size:
        print(
            f"SystemNNN runtime size {len(data)} does not match ffmpeg-source.txt ({note_size} bytes).",
            file=sys.stderr,
        )
        return 1
    if note_digest != pins[LIBRARY_NAME]:
        print(
            "SystemNNN SHA-256 in ffmpeg-source.txt does not match gradle/systemnnn.properties.",
            file=sys.stderr,
        )
        return 1
    if actual_digest != pins[LIBRARY_NAME]:
        print(
            f"SystemNNN runtime SHA-256 {actual_digest} does not match gradle/systemnnn.properties "
            f"({pins[LIBRARY_NAME]}). Run ./gradlew fetchSystemNnnRuntime to re-fetch the pinned release.",
            file=sys.stderr,
        )
        return 1

    try:
        symbols = expected_jni_symbols()
    except (OSError, ValueError) as error:
        print(f"Cannot read SystemNNN JNI declarations: {error}", file=sys.stderr)
        return 1
    exported = read_exports(LIBRARY_PATH, args.nm)
    if exported is None:
        return 1
    missing = [symbol for symbol in symbols if symbol not in exported]
    if missing:
        print("Missing SystemNNN JNI exports:\n" + "\n".join(missing), file=sys.stderr)
        return 1

    if args.apk is not None:
        try:
            verify_packaged_library(args.apk, data)
        except (OSError, ValueError, zipfile.BadZipFile, lzma.LZMAError) as error:
            print(f"Invalid SystemNNN APK runtime pack in {args.apk}: {error}", file=sys.stderr)
            return 1

    suffix = f", verified pack in {args.apk}" if args.apk is not None else ""
    print(
        f"Verified SystemNNN ARM64 runtime from Emberfall {commit} "
        f"(release {release}, {len(data)} bytes, SHA-256 {actual_digest}, "
        f"{len(symbols)} JNI exports{suffix})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
