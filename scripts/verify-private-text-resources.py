"""Compare AAPT2 private label name collapsing by compiled ID, configuration and typed value."""

import struct
from pathlib import Path
from xml.etree import ElementTree


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def chunks(data, start, end):
    while start < end:
        kind, header, size = struct.unpack_from("<HHI", data, start)
        require(8 <= header <= size and start + size <= end, "Malformed Android resource chunk")
        yield kind, header, data[start:start + size]
        start += size


def pool_strings(pool):
    count, _, flags, start = struct.unpack_from("<IIII", pool, 8)
    header = struct.unpack_from("<H", pool, 2)[0]
    utf8 = bool(flags & 0x100)

    def length(at):
        index_type, step, marker = ("<B", 1, 128) if utf8 else ("<H", 2, 32768)
        value = struct.unpack_from(index_type, pool, at)[0]
        at += step
        if value & marker:
            value = (value ^ marker) * (marker * 2) + struct.unpack_from(index_type, pool, at)[0]
            at += step
        return value, at

    result = []
    for index in range(count):
        offset = start + struct.unpack_from("<I", pool, header + 4 * index)[0]
        size, offset = length(offset)
        if utf8:
            size, offset = length(offset)
        encoding, unit = ("utf-8", 1) if utf8 else ("utf-16-le", 2)
        result.append(pool[offset:offset + size * unit].decode(encoding))
    return result


def manifest_ids(manifest):
    found = set()
    for kind, header, chunk in chunks(manifest, 8, len(manifest)):
        if kind != 0x102:  # RES_XML_START_ELEMENT_TYPE
            continue
        first, stride, count = struct.unpack_from("<HHH", chunk, header + 8)
        for index in range(count):
            attribute = header + first + stride * index
            value_type = chunk[attribute + 15]
            if value_type in (1, 2, 7, 8):  # Reference/attribute and their dynamic equivalents.
                found.add(struct.unpack_from("<I", chunk, attribute + 16)[0])
    return found


def parse_package(table):
    header = struct.unpack_from("<H", table, 2)[0]
    metadata = [table[:4] + table[8:header]]
    records = {}
    names = {}
    public = set()
    overlayable = False
    for kind, base, chunk in chunks(table, header, len(table)):
        if kind != 0x200:  # Exact global pool bytes include all UTF strings, markup and style spans.
            metadata.append(chunk)
            continue
        metadata.append(chunk[:4] + chunk[8:base])
        package_id = struct.unpack_from("<I", chunk, 8)[0]
        children = list(chunks(chunk, base, len(chunk)))
        require([item[0] for item in children[:2]] == [1, 1], "Missing resource type/key pools")
        metadata.append(children[0][2])
        types, keys = (pool_strings(entry[2]) for entry in children[:2])
        for kind, head, data in children[2:]:
            if kind != 0x201:
                metadata.append(data)  # Type specs, libraries, overlay policies and aliases must match.
                overlayable |= kind in (0x204, 0x205)
                if kind == 0x202:
                    prefix = (package_id << 24) | (data[8] << 16)
                    for index, (mask,) in enumerate(struct.iter_unpack("<I", data[head:])):
                        if mask & 0x40000000:
                            public.add(prefix | index)
                continue
            type_id, flags = data[8:10]
            count, entry_start = struct.unpack_from("<II", data, 12)
            require(flags == 0, "Unexpected index encoding for a minimum-API-28 table")
            metadata.append(data[:4] + data[8:head])
            configuration = data[20:head]
            for index, (offset,) in enumerate(struct.iter_unpack("<I", data[head:head + count * 4])):
                if offset == 0xFFFFFFFF:
                    continue
                begin = entry_start + offset
                size, entry_flags, key = struct.unpack_from("<HHI", data, begin)
                require(not entry_flags & 8, "Unexpected compact resource encoding")
                if entry_flags & 1:
                    maps = struct.unpack_from("<I", data, begin + 12)[0]
                    end = begin + size + maps * 12
                else:
                    end = begin + size + struct.unpack_from("<H", data, begin + size)[0]
                require(end <= len(data), "Truncated typed resource value")
                rid = package_id << 24 | type_id << 16 | index
                name = types[type_id - 1] + "/" + keys[key]
                require(names.setdefault(rid, name) == name, "Inconsistent name across configurations")
                if entry_flags & 2:
                    public.add(rid)
                # Mask only the physical key-pool index. Keep value types, flags, numeric references,
                # plural quantities, style parents and every byte of every complex map entry.
                records[rid, configuration] = data[begin:begin + 4] + data[begin + 8:end]
    return metadata, records, names, public, overlayable


def verify(original, optimized, manifest, app_values=None):
    if app_values is None:
        app = Path(__file__).resolve().parents[1] / "app"
        paths = [
            *(app / "src/main/res/values").glob("*.xml"),
            app / "build/generated/mail-native/bindings/res/values/mail_product_english.xml",
        ]
    else:
        paths = app_values.glob("*.xml")
    private = {
        f"{node.tag}/{node.attrib['name']}"
        for path in paths for node in ElementTree.parse(path).getroot()
        if node.tag in ("string", "plurals") and "name" in node.attrib and node.get("translatable") != "false"
    }
    before, values, names, public, overlay = parse_package(original)
    after, updated_values, updated_names, updated_public, updated_overlay = parse_package(optimized)
    require(before == after and public == updated_public and overlay == updated_overlay, "Resource package metadata changed")
    require(values == updated_values and names.keys() == updated_names.keys(), "Resource IDs, configurations or values changed")
    protected = manifest_ids(manifest) | public
    collapsed = 0
    for rid, old in names.items():
        new = updated_names[rid]
        if new == old:
            continue
        require(not overlay and old in private and rid not in protected and
                new == old.split("/")[0] + "/0_resource_name_obfuscated", f"Published resource name changed: {old}")
        collapsed += 1
    return {"verifiedIds": len(names), "configuredEntries": len(values), "privateNamesCollapsed": collapsed}
