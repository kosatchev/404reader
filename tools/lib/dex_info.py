"""Collect both defined classes and referenced types from all DEX files in an APK."""
import re
import struct


def dex_types(archive):
    defined = set()
    referenced = set()
    for name in archive.namelist():
        if not re.fullmatch(r'classes(?:\d+)?\.dex', name):
            continue
        dex = archive.read(name)
        if dex[:4] != b'dex\n':
            raise ValueError('Invalid DEX header in ' + name)
        strings_offset = struct.unpack_from('<I', dex, 60)[0]
        type_count, types_offset = struct.unpack_from('<II', dex, 64)
        class_count, classes_offset = struct.unpack_from('<II', dex, 96)
        # Type IDs are local to a single DEX. A reference alone is not a definition.
        types = []
        for index in range(type_count):
            string_index = struct.unpack_from('<I', dex, types_offset + 4 * index)[0]
            offset = struct.unpack_from('<I', dex, strings_offset + 4 * string_index)[0]
            while dex[offset] & 128:  # Skip the ULEB128 length.
                offset += 1
            offset += 1
            end = dex.index(b'\0', offset)
            types.append(dex[offset:end].decode('utf-8', errors='replace'))
        referenced.update(types)
        for index in range(class_count):
            class_index = struct.unpack_from('<I', dex, classes_offset + 32 * index)[0]
            defined.add(types[class_index])
    return defined, referenced
