"""Update the feature DEX and resources of the existing BiliClean app."""
import re
import struct
import sys
from pathlib import Path
from zipfile import ZipFile

local = Path(__file__).resolve().parents[1] / 'local'
base = local / 'BiliClean-0.5.3-bilibili-9.22.0-arm64.apk'
stage = local / 'ssn-app-stage.apk'
intermediate = local / 'phone-ssn/intermediate.apk'
legacy = "--host912" in sys.argv
if legacy:
    sys.argv.remove("--host912")
    base = local / "release-0.4.7/BiliClean-0.4.7-bilibili-9.12.0-arm64.apk"
    stage = local.parent / "build/host912/local/ssn-app-stage.apk"
    intermediate = stage.with_name("intermediate.apk")


def update_code(data):
    """Keep 9.12.0 as the host name, with the installed 9.22 track's update code."""
    offset = 8  # compiled Android XML header
    while offset + 8 <= len(data):
        kind, header, size = struct.unpack_from("<HHI", data, offset)
        if header < 8 or size < header or offset + size > len(data):
            raise ValueError("Malformed manifest")
        if kind == 0x0180:  # resource map indexed by string ID
            ids = struct.unpack_from(f"<{(size-header)//4}I", data, offset+header)
            code_name = ids.index(0x0101021b)  # android:versionCode
        if kind == 0x0102:  # the first element is manifest
            ext = offset + header
            start, stride, count = struct.unpack_from("<HHH", data, ext+8)
            for i in range(count):
                attr = ext + start + i*stride
                if struct.unpack_from("<I", data, attr+4)[0] == code_name:
                    if data[attr+15] != 0x10 or struct.unpack_from("<I", data, attr+16)[0] != 9120300:
                        raise ValueError("Expected 9.12 versionCode")
                    return data[:attr+16]+struct.pack("<I",9220300)+data[attr+20:]
            break
        offset += size
    raise ValueError("Missing versionCode")


feature = re.compile(r'classes[0-9]*\.dex|AndroidManifest\.xml|resources\.arsc|res/.*')
signing = re.compile(r'META-INF/(MANIFEST\.MF|REVANCED\.(RSA|SF))')

with ZipFile(base) as original, ZipFile(stage) as changes:
    if len(sys.argv) == 1:
        with ZipFile(intermediate, 'w', compresslevel=2) as app:
            for archive, use_feature in ((original, False), (changes, True)):
                for entry in archive.infolist():
                    path = entry.filename
                    if signing.fullmatch(path) or bool(feature.fullmatch(path)) != use_feature:
                        continue
                    data = archive.read(entry)
                    if legacy and path == "AndroidManifest.xml":
                        data = update_code(data)
                    app.writestr(path, data, compress_type=entry.compress_type)
    else:
        with ZipFile(sys.argv[1]) as app:
            assert len(app.namelist()) == len(set(app.namelist()))
            for entry in original.infolist():
                if entry.filename.startswith('lib/'):
                    assert entry.CRC == app.getinfo(entry.filename).CRC, entry.filename
            for entry in changes.infolist():
                if legacy and entry.filename == "AndroidManifest.xml":
                    assert app.read(entry.filename) == update_code(changes.read(entry))
                elif feature.fullmatch(entry.filename):
                    assert entry.CRC == app.getinfo(entry.filename).CRC, entry.filename
            assert app.testzip() is None
