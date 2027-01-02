#!/usr/bin/env python3
"""Fail-closed provenance gate for the vendored mkxp-z runtime pack.

Cross-checks the three committed arm64-v8a libraries (``libmkxp-z.so``,
``libSDL2_mkxp.so`` and ``libc++_shared.so``) against
``libmkxp-z.provenance.json``, optionally the pinned NDK 30.0.16248370 LLVM
views (llvm-readelf/llvm-nm) and the exact bytes inside an APK's
``assets/engine-runtime/mkxp.zip.xz`` pack.

This gate is source-free: it proves artifact/provenance consistency and the
static Android ABI contract only. It does not rebuild the libraries, fetch the
upstream or fork source, prove device behavior or certify commercial-game
compatibility.
"""

import argparse
import hashlib
import io
import json
import lzma
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

ABI = "arm64-v8a"
API_LEVEL = 26
TARGET = "aarch64-linux-android"
PAGE_SIZE = 0x4000
NDK_VERSION = "30.0.16248370"
LIBRARIES = ("libmkxp-z.so", "libSDL2_mkxp.so", "libc++_shared.so")
MAIN_LIBRARY = "libmkxp-z.so"
LIBRARY_DIR = Path("engine/src/main/jniLibs/arm64-v8a")
PROVENANCE_FILE = LIBRARY_DIR / "libmkxp-z.provenance.json"
APK_RUNTIME_PACK = "assets/engine-runtime/mkxp.zip.xz"
APPROVED_UPSTREAM_REPOSITORIES = frozenset({
    "https://github.com/mkxp-z/mkxp-z",
})
APPROVED_UPSTREAM_COMMITS = frozenset({
    "a8f9d9ee331034b7778d0f6c3a5603de8b87388f",
})
APPROVED_FORK_REPOSITORIES = frozenset({
    "https://github.com/SIRENA-Core/Tyranor-Next-mkxp",
})
APPROVED_FORK_BRANCHES = frozenset({"tyn"})
EXPECTED_LICENSE = "GPL-2.0-or-later"
EXPECTED_BUILD_OPTIONS = {
    "default_system": "disabled",
    "openssl": "disabled",
    "angle": "disabled",
    "extra_shaders": "disabled",
    "use_miniffi": False,
    "cjk_fallback_font": True,
    "workdir_current": True,
    "alsa": "disabled",
    "jack": "disabled",
    "oss": "disabled",
    "pipewire": "disabled",
    "pulseaudio": "disabled",
}
# Android linker dependencies allowed per library; anything else is drift.
ALLOWED_NEEDED = {
    "libmkxp-z.so": frozenset({
        "libSDL2_mkxp.so", "liblog.so", "libandroid.so", "libm.so", "libdl.so", "libc.so",
    }),
    "libSDL2_mkxp.so": frozenset({
        "libdl.so", "libGLESv1_CM.so", "libGLESv2.so", "libOpenSLES.so", "liblog.so",
        "libandroid.so", "libc.so", "libm.so", "libstdc++.so",
    }),
    "libc++_shared.so": frozenset({"libc.so", "libm.so", "libdl.so"}),
}
# Never let the mkxp pack pull in the shared SDL2 libraries used by ONS/xsystem.
FORBIDDEN_NEEDED = frozenset({"libSDL2.so", "libSDL2x.so"})
# libmkxp-z.so and libSDL2_mkxp.so target API 26; NDK r30's prebuilt
# libc++_shared.so carries its own API 21 note.
EXPECTED_API_NOTES = {
    "libmkxp-z.so": (API_LEVEL,),
    "libSDL2_mkxp.so": (API_LEVEL,),
    "libc++_shared.so": (21,),
}
REQUIRED_TEXT_EXPORTS = {
    "libmkxp-z.so": ("JNI_OnLoad", "SDL_main"),
    "libSDL2_mkxp.so": ("JNI_OnLoad",),
    "libc++_shared.so": (),
}
FORBIDDEN_EXPORTS = {
    "libSDL2_mkxp.so": ("SDL_main",),
}


class ValidationError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise ValidationError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def object_pairs(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"duplicate JSON key: {key}")
        result[key] = value
    return result


def read_manifest(path):
    value = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=object_pairs)
    require(isinstance(value, dict), "provenance must be a JSON object")
    return value


def hash_value(value, label):
    require(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value),
            f"invalid SHA256: {label}")
    return value


def verify_manifest(manifest):
    require(manifest.get("schema") == 1, "manifest schema must be 1")
    for key in ("hostApiVersion", "runtimeDataVersion", "overlayFormatVersion"):
        version = manifest.get(key)
        require(type(version) is int and version == 1, f"unsupported mkxp-z {key}: {version!r}")
    if "library" in manifest:
        require(manifest["library"] == MAIN_LIBRARY,
                f"manifest library name must be {MAIN_LIBRARY}")
    require(manifest.get("abi") == ABI, f"manifest ABI must be {ABI}")
    if "target" in manifest:
        require(manifest["target"] == TARGET, f"manifest target must be {TARGET}")
    require(manifest.get("api") == API_LEVEL, f"manifest API must be {API_LEVEL}")
    require(manifest.get("ndk") == NDK_VERSION, f"manifest NDK must be {NDK_VERSION}")
    require(manifest.get("upstream_repository") in APPROVED_UPSTREAM_REPOSITORIES,
            "unapproved upstream repository")
    commit = manifest.get("upstream_commit")
    require(isinstance(commit, str) and re.fullmatch(r"[0-9a-f]{40}", commit),
            "upstream_commit must be a full 40-character Git commit SHA")
    require(commit in APPROVED_UPSTREAM_COMMITS, "unapproved upstream commit")
    require(manifest.get("fork_repository") in APPROVED_FORK_REPOSITORIES,
            "unapproved fork repository")
    branch = manifest.get("fork_branch")
    require(isinstance(branch, str) and branch in APPROVED_FORK_BRANCHES,
            "unapproved fork_branch")
    require(manifest.get("license") == EXPECTED_LICENSE,
            f"manifest license must be {EXPECTED_LICENSE}")
    options = manifest.get("build_options")
    require(isinstance(options, dict), "missing build_options")
    for key, expected in EXPECTED_BUILD_OPTIONS.items():
        require(options.get(key) == expected,
                f"build_options.{key} must be {expected!r}")

    libraries = manifest.get("libraries")
    require(isinstance(libraries, list), "libraries must be a list")
    entries = {}
    for entry in libraries:
        require(isinstance(entry, dict), "each library entry must be an object")
        name = entry.get("name")
        require(name in LIBRARIES, f"unexpected library entry: {name!r}")
        require(name not in entries, f"duplicate library entry: {name}")
        size = entry.get("size")
        require(type(size) is int and size > 0, f"invalid size for {name}")
        entries[name] = {
            "name": name,
            "size": size,
            "sha256": hash_value(entry.get("sha256"), name),
        }
    require(set(entries) == set(LIBRARIES),
            f"manifest must list exactly {list(LIBRARIES)}")
    main_entry = entries[MAIN_LIBRARY]
    require(manifest.get("sha256") == main_entry["sha256"],
            "top-level sha256 must match the libmkxp-z.so entry")
    require(manifest.get("size") == main_entry["size"],
            "top-level size must match the libmkxp-z.so entry")
    if "load_segment_align" in manifest:
        require(str(manifest["load_segment_align"]).lower() == hex(PAGE_SIZE),
                "manifest load_segment_align must be 0x4000")

    needed = manifest.get("needed")
    if needed is not None:
        require(isinstance(needed, dict) and set(needed) == set(LIBRARIES),
                "manifest needed must map each runtime library")
        for name, dependencies in needed.items():
            require(isinstance(dependencies, list)
                    and all(isinstance(item, str) for item in dependencies),
                    f"invalid needed list for {name}")
    return entries, needed


def verify_libraries(library_dir, entries):
    data = {}
    for name in LIBRARIES:
        library = library_dir / name
        require(library.is_file(), f"missing runtime library: {library}; no skip is permitted")
        raw = library.read_bytes()
        expected = entries[name]
        require(len(raw) == expected["size"],
                f"{name} size differs from provenance: {len(raw)} != {expected['size']}")
        actual = sha256(raw)
        require(actual == expected["sha256"],
                f"{name} SHA256 differs from provenance: {actual} != {expected['sha256']}")
        data[name] = raw
    return data


def run(command):
    result = subprocess.run([str(part) for part in command], capture_output=True,
                            text=True, env={**os.environ, "LC_ALL": "C"}, timeout=120)
    require(result.returncode == 0,
            f"tool failed: {command[0]}: {result.stderr.strip()}")
    return result.stdout


def resolve_tools(ndk, host_tag, tool_bin):
    if tool_bin:
        directory = Path(tool_bin)
    else:
        require(ndk, "supply --ndk or --tool-bin for ELF verification")
        root = Path(ndk) / "toolchains/llvm/prebuilt"
        if host_tag:
            directory = root / host_tag / "bin"
        else:
            hosts = [path for path in sorted(root.glob("*/bin")) if path.is_dir()]
            require(len(hosts) == 1, "ambiguous/missing NDK host; supply --host-tag")
            directory = hosts[0]
    suffix = ".exe" if os.name == "nt" else ""
    tools = {name: directory / ("llvm-" + name + suffix) for name in ("readelf", "nm")}
    for path in tools.values():
        require(path.is_file(), f"missing NDK tool: {path}")
    return tools


def require_pinned_ndk(ndk):
    properties = Path(ndk) / "source.properties"
    require(properties.is_file(), f"missing NDK source.properties: {ndk}")
    text = properties.read_text(encoding="utf-8")
    require(re.search(r"^Pkg\.Revision\s*=\s*" + re.escape(NDK_VERSION) + r"\s*$", text, re.M),
            f"static gate requires official NDK {NDK_VERSION}")


def parse_readelf_header(text):
    def field(label):
        values = re.findall(r"^\s*" + re.escape(label) + r":\s*(.+)$", text, re.M)
        require(len(values) == 1, f"readelf missing/duplicate {label}")
        return values[0].strip()

    require(field("Class") == "ELF64", "runtime is not ELF64")
    require(field("Machine") == "AArch64", "runtime is not AArch64")
    require(field("Data") == "2's complement, little endian", "runtime is not little endian")
    require(field("Type").startswith("DYN "), "runtime is not a shared object")
    require(field("OS/ABI") in ("UNIX - System V", "UNIX - GNU"),
            "unexpected runtime OS/ABI")


def parse_segments(text):
    segments = []
    for line in text.splitlines():
        match = re.match(r"^\s*(LOAD|GNU_RELRO)\s+"
                         r"(0x[0-9a-fA-F]+)\s+(0x[0-9a-fA-F]+)\s+"
                         r"(0x[0-9a-fA-F]+)\s+(0x[0-9a-fA-F]+)\s+"
                         r"(0x[0-9a-fA-F]+)\s+([RWE ]+)\s+(0x[0-9a-fA-F]+)\s*$", line)
        if match:
            kind, off, va, _pa, size, mem, _flags, align = match.groups()
            segments.append({"kind": kind, "offset": int(off, 16), "vaddr": int(va, 16),
                             "filesz": int(size, 16), "memsz": int(mem, 16),
                             "align": int(align, 16)})
        elif re.match(r"^\s*(LOAD|GNU_RELRO)\s", line):
            raise ValidationError(f"unrecognized program header: {line}")
    return segments


def segment_errors(segments):
    loads = [segment for segment in segments if segment["kind"] == "LOAD"]
    require(loads, "runtime has no LOAD segments")
    errors = []
    for index, segment in enumerate(loads):
        align = segment["align"]
        if align != PAGE_SIZE:
            errors.append(f"LOAD[{index}] p_align={align:#x}, expected {PAGE_SIZE:#x} (16 KB)")
        if (segment["vaddr"] - segment["offset"]) % max(align, 1):
            errors.append(f"LOAD[{index}] file/virtual addresses are not congruent")
        if segment["filesz"] > segment["memsz"]:
            errors.append(f"LOAD[{index}] filesz exceeds memsz")
    return errors


def parse_soname(text):
    require(len(re.findall(r"\(SONAME\)", text)) == 1,
            "readelf missing/duplicate SONAME")
    match = re.search(r"\(SONAME\)\s+Library soname:\s*\[([^\]]+)\]", text)
    require(match is not None, "unparsed SONAME")
    return match.group(1)


def parse_needed(text):
    needed = re.findall(r"\(NEEDED\)\s+Shared library:\s*\[([^\]]+)\]", text)
    require(len(needed) == len(set(needed)), "duplicate DT_NEEDED")
    require(len(needed) == len(re.findall(r"\(NEEDED\)", text)), "unparsed DT_NEEDED")
    return needed


def parse_android_api_notes(text):
    notes = []
    for match in re.finditer(r"Android\s+0x[0-9a-fA-F]+\s+NT_ANDROID_TYPE_IDENT\s*\n"
                             r"\s*description data:\s*([0-9a-fA-F ]+)", text):
        data = bytes.fromhex(match.group(1).replace(" ", ""))
        require(len(data) >= 4, "short Android API note")
        notes.append(int.from_bytes(data[:4], "little"))
    require(len(notes) == len(re.findall(r"NT_ANDROID_TYPE_IDENT", text)),
            "unparsed Android ident note")
    return notes


def parse_nm(text):
    symbols = {}
    for line in text.splitlines():
        if not line.strip():
            continue
        match = re.fullmatch(r"(\S+)\s+([A-Za-z?])(?:\s+[0-9a-fA-F]+){0,2}\s*", line)
        require(match is not None, f"unrecognized llvm-nm line: {line}")
        name, kind = match.groups()
        symbols[name] = kind
    require(symbols, "no dynamic symbols from llvm-nm")
    return symbols


def verify_elf(library_dir, tools, manifest_needed):
    errors = []
    for name in LIBRARIES:
        library = library_dir / name
        try:
            readelf = run([tools["readelf"], "-h", "-lW", "-dW", "-n", library])
            nm = run([tools["nm"], "--dynamic", "--defined-only", "--format=posix", library])
        except ValidationError as error:
            errors.append(f"{name}: {error}")
            continue
        try:
            parse_readelf_header(readelf)
        except ValidationError as error:
            errors.append(f"{name}: {error}")
        try:
            segments = parse_segments(readelf)
            errors.extend(f"{name}: {message}" for message in segment_errors(segments))
        except ValidationError as error:
            errors.append(f"{name}: {error}")
        try:
            notes = parse_android_api_notes(readelf)
            if tuple(notes) != EXPECTED_API_NOTES[name]:
                errors.append(f"{name}: expected Android API note {EXPECTED_API_NOTES[name]}; "
                              f"got {notes}")
        except ValidationError as error:
            errors.append(f"{name}: {error}")
        try:
            needed = parse_needed(readelf)
            for dependency in needed:
                if dependency in FORBIDDEN_NEEDED:
                    errors.append(f"{name}: forbidden DT_NEEDED: {dependency}")
                elif dependency not in ALLOWED_NEEDED[name]:
                    errors.append(f"{name}: DT_NEEDED is not in the approved whitelist: "
                                  f"{dependency}")
            if name == MAIN_LIBRARY and "libSDL2_mkxp.so" not in needed:
                errors.append(f"{name}: DT_NEEDED must include libSDL2_mkxp.so")
            if manifest_needed is not None and name in manifest_needed:
                if sorted(needed) != sorted(manifest_needed[name]):
                    errors.append(f"{name}: manifest DT_NEEDED differs from ELF: "
                                  f"{manifest_needed[name]} != {needed}")
        except ValidationError as error:
            errors.append(f"{name}: {error}")
        try:
            soname = parse_soname(readelf)
            if soname != name:
                errors.append(f"{name}: SONAME is {soname!r}, expected {name!r}")
        except ValidationError as error:
            errors.append(f"{name}: {error}")
        try:
            symbols = parse_nm(nm)
        except ValidationError as error:
            errors.append(f"{name}: {error}")
            continue
        for symbol in REQUIRED_TEXT_EXPORTS[name]:
            if symbols.get(symbol) != "T":
                errors.append(f"{name}: missing/non-text ABI export: {symbol}")
        for symbol in FORBIDDEN_EXPORTS.get(name, ()):
            if symbol in symbols:
                errors.append(f"{name}: must not export {symbol}")
    return errors


def verify_apk(apk, library_data):
    require(apk.is_file(), f"missing APK: {apk}")
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        lib_names = {entry.rsplit("/", 1)[-1] for entry in names
                     if entry.startswith("lib/") and not entry.endswith("/")}
        for name in LIBRARIES:
            require(name not in lib_names,
                    f"{name} must not enter APK lib/; ship it through {APK_RUNTIME_PACK}")
        require(names.count(APK_RUNTIME_PACK) == 1,
                f"expected exactly one {APK_RUNTIME_PACK} in the APK")
        member = archive.read(APK_RUNTIME_PACK)
    container = lzma.decompress(member)
    with zipfile.ZipFile(io.BytesIO(container)) as runtime:
        entries = runtime.namelist()
        require(len(entries) == len(set(entries)),
                f"duplicate entries inside {APK_RUNTIME_PACK}")
        require(set(entries) == set(LIBRARIES),
                f"unexpected entries inside {APK_RUNTIME_PACK}: {entries}")
        for name in LIBRARIES:
            packaged = runtime.read(name)
            require(packaged == library_data[name],
                    f"packaged {name} differs from the verified runtime bytes")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", help=f"NDK {NDK_VERSION} root for optional ELF checks")
    parser.add_argument("--host-tag", help="e.g. linux-x86_64, darwin-x86_64, windows-x86_64")
    parser.add_argument("--tool-bin", help="explicit NDK LLVM bin directory")
    parser.add_argument("--apk", type=Path,
                        help="also verify the exact bytes inside the APK mkxp runtime pack")
    args = parser.parse_args(argv)

    root = Path(__file__).resolve().parents[2]
    library_dir = root / LIBRARY_DIR
    provenance = root / PROVENANCE_FILE
    try:
        require(provenance.is_file(), f"missing provenance manifest: {provenance}")
        manifest = read_manifest(provenance)
        entries, manifest_needed = verify_manifest(manifest)
        library_data = verify_libraries(library_dir, entries)
        elf_checked = False
        if args.ndk or args.tool_bin:
            if args.ndk:
                require_pinned_ndk(args.ndk)
            tools = resolve_tools(args.ndk, args.host_tag, args.tool_bin)
            errors = verify_elf(library_dir, tools, manifest_needed)
            require(not errors, "; ".join(errors))
            elf_checked = True
        if args.apk is not None:
            verify_apk(args.apk, library_data)
    except (ValidationError, KeyError, TypeError, OSError, UnicodeError,
            subprocess.SubprocessError, zipfile.BadZipFile, lzma.LZMAError) as error:
        print(f"mkxp-z provenance gate failed: {error}", file=sys.stderr)
        return 1

    details = ", ".join(
        f"{name} size={entries[name]['size']} sha256={entries[name]['sha256']}"
        for name in LIBRARIES
    )
    extra = []
    if elf_checked:
        extra.append("elf")
    if args.apk is not None:
        extra.append("apk")
    suffix = f" ({'+'.join(extra)} verified)" if extra else ""
    print(f"ok {details}{suffix}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
