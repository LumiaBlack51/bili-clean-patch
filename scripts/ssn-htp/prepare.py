"""Prepare and verify a SM8550/V73 or SM8750/V79 context on a connected test device (Windows).

Run scripts/build-ssn.ps1 -Abi arm64-v8a first. Use Python with numpy==2.3.4,
onnx==1.23.2 and onnxruntime==1.31.0. From the repository root run
python scripts/ssn-htp/prepare.py --serial SERIAL [--audio]
The optional test expects the four M4A files used by scripts/test-ssn.ps1.
Only the test environment uses libQnnHtpPrepare.so. No APK is installed.
"""
import argparse
import hashlib
import os
import re
from pathlib import Path
import shutil
import subprocess
from tempfile import mkdtemp
from urllib.request import Request, urlopen
from zipfile import ZipFile

from encoder import convert

ROOT = Path(__file__).resolve().parents[2]
CACHE = ROOT / "local/ssn"
BUILD = ROOT / "build/ssn/arm64-v8a"
OUT = ROOT / "local/phone-ssn"
QNN = OUT / "qnn"
AARS = {
    ("onnxruntime-android-qnn", "2.9.0"): (1856669,
        "a232f448629c0207532193d72d16640c6f46eb5712cc5cdcfb63681278b2133a",
        ["libonnxruntime_providers_qnn.so"]),
    ("qnn-runtime", "2.53.0"): (84395958,
        "19145be81c2a0d9d067a8b9570dbda29686946757f482337cff25fd8126bccb7",
        ["libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnHtpV{arch}Skel.so",
         "libQnnHtpV{arch}Stub.so", "libQnnSystem.so", "LICENSE.pdf"]),
}
# Generated binaries can vary across devices and SDK releases. Keep new results
# separate until reviewed if they differ from the original Xiaomi 13 Pro pair.
REFERENCE = {
    "hybrid.onnx": "eb99b9051bec1ff596c3eefe35de7d3e3a8c9228b46fca1b97bd6990d9bdf258",
    "hybrid_qnn.bin": "504e12093e25d27f61b3e6ad4c0a5cf4747ce0f2e37df45c908618e281f57b94",
}
SM8750_REFERENCE = {
    "hybrid.onnx": "9b7eca9af99b3e971fda6bf305ef0dfdf5d1d21691ac2d6fd91697e1f543b484",
    "hybrid_qnn.bin": "5dc2b8fd9142fb6544ddd1a6baa5e49fcc04e18cabd721a39b65ee6907cd6a55",
}
AUDIO = {"BV1CsgczHEXF.m4a": "162.563", "BV1UUXhBvEos.m4a": "150.628",
         "BV1DNQUYsEqU.m4a": "292.989", "BV19drWB4ELi.m4a": "663.417"}


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def libraries(arch):
    QNN.mkdir(parents=True, exist_ok=True)
    for (name, version), (size, digest, files) in AARS.items():
        aar = QNN / f"{name}-{version}.aar"
        if not aar.exists():
            url = f"https://repo.maven.apache.org/maven2/com/qualcomm/qti/{name}/{version}/{aar.name}"
            part = aar.with_suffix(".part")
            with part.open("wb") as output:
                for start in range(0, size, 2 << 20):
                    end = min(start + (2 << 20), size) - 1
                    req = Request(url, headers={"Range": f"bytes={start}-{end}"})
                    with urlopen(req, timeout=60) as response:
                        shutil.copyfileobj(response, output)
                        if response.status == 200:
                            break
            if sha(part) != digest:
                raise ValueError(f"Bad download: {part}")
            part.rename(aar)
        if sha(aar) != digest:
            raise ValueError(f"Bad cached archive: {aar}")
        with ZipFile(aar) as z:
            for entry in files:
                file = entry.format(arch=arch)
                path = QNN / file
                path.write_bytes(z.read("jni/arm64-v8a/" + file if file.endswith(".so") else file))
                if file.endswith(".so"):
                    yield path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--audio", action="store_true")
    args = parser.parse_args()
    sdk = Path(os.getenv("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    clang = sdk / "ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe"

    def adb(*params):
        return subprocess.check_output([sdk / "platform-tools/adb.exe", "-s", args.serial, *params],
                                       text=True, encoding="utf8", errors="replace").strip()

    soc = adb("shell", "getprop ro.soc.model").upper()
    arch = {"SM8550": 73, "SM8750": 79}.get(soc)
    if not arch:
        raise ValueError(f"No verified architecture for {soc}")
    target = OUT if soc == "SM8550" else OUT / soc
    target.mkdir(parents=True, exist_ok=True)
    reference = REFERENCE if soc == "SM8550" else SM8750_REFERENCE
    print(f"Preparing {soc}, HTP V{arch}")
    src = CACHE / "sensevoice_encoder.onnx"
    if sha(src) != "3c329d6578e1ca0da8bd7eea6858cb514076b930c4024954a8f848b20e7c34c2":
        raise ValueError("Expected the SSN v1.6 encoder")
    files = [src, BUILD / "libonnxruntime.so", *libraries(arch)]
    fixed = target / "enc567_hybrid.onnx"
    convert(src, fixed)
    files.append(fixed)
    probes = ["htp_probe"]
    if args.audio:
        probes.append("htp_audio")
        files.extend([CACHE / "sponsor_head.onnx", *(CACHE / f for f in AUDIO)])
    for name in probes:
        subprocess.run([clang, "--target=aarch64-linux-android29", "-std=c++17", "-O3",
                        "-static-libstdc++", f"-I{BUILD}", "-iquote", ROOT / "native/ssn",
                        ROOT / f"tests/ssn/{name}.cpp", f"-L{BUILD}", "-lonnxruntime",
                        "-lmediandk", "-landroid", "-llog", "-ldl", "-o", OUT / name], check=True)
        files.append(OUT / name)

    tmp = adb("shell", "mktemp -d /data/local/tmp/ssn-htp-XXXXXXXX")
    if not re.fullmatch(r"/data/local/tmp/ssn-htp-[a-zA-Z0-9]+", tmp):
        raise ValueError("Unexpected device temporary path")
    env = f'cd {tmp} && export LD_LIBRARY_PATH="$PWD" ADSP_LIBRARY_PATH="$PWD" && '
    try:
        adb("push", *files, tmp + "/")
        adb("shell", env + "chmod 700 " + " ".join(probes))
        run = adb("shell", env + "./htp_probe enc567_hybrid.onnx hybrid.onnx")
        print(run)
        if not re.search(r"^Load ms=\d+ QNNExecutionProvider=412$", run, re.MULTILINE):
            raise ValueError("Incomplete HTP assignment")
        adb("shell", env + "rm libQnnHtpPrepare.so")
        cached = adb("shell", env + "./htp_probe hybrid.onnx")
        print(cached)
        if not re.search(r"^Load ms=\d+ QNNExecutionProvider=1$", cached, re.MULTILINE):
            raise ValueError("Cached graph was not fully offloaded")
        if args.audio:
            pairs = " ".join(f"{name} {seconds}" for name, seconds in AUDIO.items())
            print(adb("shell", env + "timeout -k 5 240 ./htp_audio " + pairs))
        result = Path(mkdtemp(prefix="generated-", dir=target))
        for name in reference:
            adb("pull", f"{tmp}/{name}", result / name)
        actual = {name: sha(result / name) for name in reference}
        if actual != reference:
            raise ValueError(f"New context needs review in {result}: {actual}")
        for name in reference:
            (result / name).replace(target / name)
        result.rmdir()
        print(f"Verified HTP context in {target}")
    finally:
        names = [p.name for p in files] + list(REFERENCE)
        adb("shell", f"cd {tmp} && rm -f {' '.join(names)} && rmdir {tmp}")


if __name__ == "__main__":
    main()
