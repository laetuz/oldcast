#!/usr/bin/env python3
"""Merge arm64 Pillow binaries into an x86_64 Pillow install to make it universal2."""

import argparse
import os
import pathlib
import subprocess
import sys
import tempfile
import zipfile

COMPILED_SUFFIXES = (".so", ".dylib")


def run(*args):
    subprocess.run(args, check=True)


def archs(path):
    result = subprocess.run(["lipo", "-archs", str(path)], capture_output=True, text=True)
    return set(result.stdout.split()) if result.returncode == 0 else set()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--arm64-wheel", required=True, type=pathlib.Path)
    parser.add_argument("--site-packages", required=True, type=pathlib.Path)
    args = parser.parse_args()

    installed = args.site_packages.resolve()
    if not (installed / "PIL").is_dir():
        sys.exit(f"Pillow install not found under: {installed}")

    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        with zipfile.ZipFile(args.arm64_wheel) as wheel:
            wheel.extractall(tmp)

        merged = 0
        for arm_file in sorted(tmp.rglob("*")):
            if not arm_file.is_file() or arm_file.suffix not in COMPILED_SUFFIXES:
                continue
            if archs(arm_file) != {"arm64"}:
                continue

            rel = arm_file.relative_to(tmp)
            target = installed / rel
            if not target.is_file():
                sys.exit(f"installed Pillow is missing {rel}")

            target_archs = archs(target)
            if target_archs == {"x86_64"}:
                fat = target.with_name(target.name + ".fat")
                run("lipo", "-create", str(target), str(arm_file), "-output", str(fat))
                os.replace(fat, target)
                merged += 1
            elif target_archs != {"x86_64", "arm64"}:
                sys.exit(f"unexpected architectures in {rel}: {sorted(target_archs)}")

            os.chmod(target, 0o755)
            run("codesign", "--force", "--sign", "-", str(target))

        if merged == 0:
            sys.exit("no arm64 Pillow binaries were merged")

        for binary in sorted(installed.rglob("*")):
            if binary.is_file() and binary.suffix in COMPILED_SUFFIXES:
                if archs(binary) != {"x86_64", "arm64"}:
                    sys.exit(f"Pillow binary is not universal: {binary.relative_to(installed)}")

    print(f"universalized {merged} Pillow binaries in {installed}")


if __name__ == "__main__":
    main()
