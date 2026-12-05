#!/usr/bin/env python3
r"""Create standalone signed ARM APKs from one signed Android release APK.

Needs Python 3.9+, Info-ZIP `zip`, a JDK, and Android SDK Build Tools 35+.
Set KBOARD_RELEASE_STORE_PASSWORD and KBOARD_RELEASE_KEY_PASSWORD for unattended
signing. Otherwise apksigner prompts for the credentials. Example:

  python3 scripts/package-arm-apks.py app-release.apk dist --output-prefix MyApp \
    --build-tools "$ANDROID_HOME/build-tools/35.0.0" --keystore "$KEYSTORE"
"""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile


ABIS = ("arm64-v8a", "armeabi-v7a")
JAR_SIGNATURE = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", re.I)


def signing_certificate(apksigner, apk):
    result = subprocess.run(
        [apksigner, "verify", "--verbose", "--print-certs", apk],
        check=True, stdout=subprocess.PIPE, text=True,
    ).stdout
    for line in ("Verified using v1 scheme (JAR signing): true",
                 "Verified using v2 scheme (APK Signature Scheme v2): true",
                 "Number of signers: 1"):
        if line not in result.splitlines():
            raise ValueError(f"{apk.name} requires {line}")
    digest = re.search(r"^Signer #1 certificate SHA-256 digest: ([a-f0-9]{64})$", result, re.M)
    if not digest:
        raise ValueError(f"Unable to identify the signing certificate for {apk.name}")
    return digest.group(1)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("universal", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--output-prefix", help="Filename prefix (default: input stem with any -android suffix removed)")
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--keystore", type=Path, required=True)
    parser.add_argument("--key-alias", help="Optional for a keystore with a single key")
    args = parser.parse_args()
    signer = args.build_tools.resolve() / "apksigner"
    aligner = args.build_tools.resolve() / "zipalign"
    original = args.universal.resolve()
    certificate = signing_certificate(signer, original)
    with ZipFile(original) as archive:
        names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError("Duplicate entries in source APK")
    for abi in ABIS:
        if not any(name.startswith(f"lib/{abi}/") and name.endswith(".so") for name in names):
            raise ValueError(f"Input has no native library for {abi}")

    credentials = []
    if args.key_alias:
        credentials += ["--ks-key-alias", args.key_alias]
    for flag, variable in (("--ks-pass", "KBOARD_RELEASE_STORE_PASSWORD"),
                           ("--key-pass", "KBOARD_RELEASE_KEY_PASSWORD")):
        if variable in os.environ:
            credentials += [flag, f"env:{variable}"]

    args.destination.mkdir(parents=True, exist_ok=True)
    prefix = args.output_prefix or original.stem.removesuffix("-android")
    if prefix in (".", "..") or Path(prefix).name != prefix:
        parser.error("--output-prefix must be a filename prefix")
    if any((args.destination / f"{prefix}-{abi}.apk").resolve() == original for abi in ABIS):
        parser.error("An output path would replace the universal input APK")
    with tempfile.TemporaryDirectory(dir=args.destination) as workspace:
        scratch = Path(workspace)
        results = []
        for abi in ABIS:
            filtered = scratch / f"{abi}.zip"
            aligned = scratch / f"{abi}-aligned.apk"
            output = scratch / f"{prefix}-{abi}.apk"
            remove = [name for name in names if JAR_SIGNATURE.fullmatch(name) or
                      (name.startswith("lib/") and not name.startswith(f"lib/{abi}/"))]
            shutil.copyfile(original, filtered)
            # Info-ZIP copies the retained compressed streams verbatim. Strip only
            # top-level JAR signatures, preserving all other META-INF resources.
            subprocess.run(["zip", "-q", "-d", "-nw", filtered, *remove], check=True)
            subprocess.run([aligner, "-P", "16", "4", filtered, aligned], check=True)
            subprocess.run([
                signer, "sign", "--ks", args.keystore, *credentials, "--v1-signer-name", "CERT",
                "--v1-signing-enabled", "true", "--v2-signing-enabled", "true",
                "--v3-signing-enabled", "false", "--v4-signing-enabled", "false",
                "--out", output, aligned,
            ], check=True)
            subprocess.run([aligner, "-c", "-P", "16", "4", output], check=True)
            if signing_certificate(signer, output) != certificate:
                raise ValueError("The supplied keystore does not match the certificate of the input APK")
            results.append(output)
        for output in results:
            destination = args.destination / output.name
            os.replace(output, destination)
            print(destination)


if __name__ == "__main__":
    main()
