"""Read ELF ABI, LOAD alignment, dependencies and build IDs without executing cores.

Usage: python tools/audit_native_libraries.py app/src/main/jniLibs --output audit.json
       python tools/audit_native_libraries.py app/build/outputs/apk/debug/app-debug.apk
Compressed APK libraries are extracted by Android; ZIP page alignment applies to
uncompressed entries only. ELF alignment never proves runtime/JIT compatibility.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zipfile


def inspect(data):
    if len(data) < 52 or data[:4] != b"\x7fELF" or data[5] != 1:
        raise ValueError("Invalid/truncated little-endian ELF")
    wide = data[4] == 2
    if data[4] not in (1, 2):
        raise ValueError("Invalid ELF class")
    machine = struct.unpack_from("<H", data, 18)[0]
    if wide:
        offset = struct.unpack_from("<Q", data, 32)[0]
        size, count = struct.unpack_from("<HH", data, 54)
    else:
        offset = struct.unpack_from("<I", data, 28)[0]
        size, count = struct.unpack_from("<HH", data, 42)
    if not 0 < count <= 512 or size < (56 if wide else 32) or offset + size * count > len(data):
        raise ValueError("Invalid ELF program headers")
    segments, dynamic, notes = [], [], []
    for i in range(count):
        if wide:
            kind, flags, off, address, _, file_size, memory_size, alignment = struct.unpack_from("<IIQQQQQQ", data, offset + i * size)
        else:
            kind, off, address, _, file_size, memory_size, flags, alignment = struct.unpack_from("<IIIIIIII", data, offset + i * size)
        if off + file_size > len(data):
            raise ValueError("ELF segment exceeds file")
        if kind == 1:
            segments.append(dict(offset=off, address=address, size=file_size, alignment=alignment))
        if kind == 2:
            dynamic.append((off, file_size))
        if kind == 4:
            notes.append((off, file_size))
    build_ids = []
    for off, length in notes:
        end = off + length
        while off + 12 <= end:
            namesize, descsize, kind = struct.unpack_from("<III", data, off)
            name_start = off + 12
            desc_start = name_start + (namesize + 3) // 4 * 4
            next_note = desc_start + (descsize + 3) // 4 * 4
            if next_note > end:
                break
            if data[name_start:name_start + namesize].rstrip(b"\0") == b"GNU" and kind == 3:
                build_ids.append(data[desc_start:desc_start + descsize].hex())
            off = next_note
    needed, string_address = [], None
    for off, length in dynamic:
        for at in range(off, off + length - (15 if wide else 7), 16 if wide else 8):
            tag, value = struct.unpack_from("<QQ" if wide else "<II", data, at)
            if tag == 0:
                break
            if tag == 1:
                needed.append(value)
            if tag == 5:
                string_address = value
    dependencies = []
    if string_address is not None:
        for segment in segments:
            if segment["address"] <= string_address < segment["address"] + segment["size"]:
                base = segment["offset"] + string_address - segment["address"]
                for value in needed:
                    at = base + value
                    end = data.find(b"\0", at)
                    if 0 <= at < len(data) and end >= at:
                        dependencies.append(data[at:end].decode("utf-8", "replace"))
                break
    return dict(abi={183: "ARM64", 62: "x86-64", 40: "ARM", 3: "x86"}.get(machine, str(machine)),
                bits=64 if wide else 32, load_segments=segments,
                aligned_16k=bool(segments) and all(s["alignment"] >= 16384 and s["offset"] % 16384 == s["address"] % 16384 for s in segments),
                build_ids=build_ids, dependencies=dependencies, sha256=hashlib.sha256(data).hexdigest())


def audit(target):
    rows = []
    if target.suffix == ".apk":
        with zipfile.ZipFile(target) as apk:
            for item in apk.infolist():
                if not item.filename.startswith("lib/") or not item.filename.endswith(".so"):
                    continue
                result = inspect(apk.read(item))
                with target.open("rb") as stream:
                    stream.seek(item.header_offset + 26)
                    name, extra = struct.unpack("<HH", stream.read(4))
                start = item.header_offset + 30 + name + extra
                result.update(file=item.filename, compressed=item.compress_type != zipfile.ZIP_STORED,
                              zip_data_offset=start, zip_aligned_16k=start % 16384 == 0 if item.compress_type == 0 else None)
                rows.append(result)
    else:
        for file in sorted(target.rglob("*.so")) if target.is_dir() else [target]:
            try:
                rows.append(dict(file=str(file), **inspect(file.read_bytes())))
            except (ValueError, struct.error) as error:
                rows.append(dict(file=str(file), error=str(error)))
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    output = json.dumps(audit(args.target), indent=2)
    if args.output:
        args.output.write_text(output, encoding="utf-8")
    else:
        print(output)
