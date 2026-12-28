#!/usr/bin/env python3
"""Embeds oldcast-server.jar into oldcast.py as base64, so the module installs as a single file.
Run it after rebuilding the jar (build.sh calls it). Safe to re-run."""
import base64
import pathlib
import re
import sys
import textwrap

here = pathlib.Path(__file__).resolve().parent
jar = (here / "oldcast-server.jar").read_bytes()
b64 = base64.b64encode(jar).decode()
block = 'SERVER_B64 = """\n' + "\n".join(textwrap.wrap(b64, 116)) + '\n"""  # @@JAR@@'

src = here / "oldcast.py"
text = src.read_text(encoding="utf-8")
new, n = re.subn(r"SERVER_B64 = .*?# @@JAR@@", block, text, count=1, flags=re.DOTALL)
if n != 1:
    sys.exit("could not find the 'SERVER_B64 = ... # @@JAR@@' marker in oldcast.py")
src.write_text(new, encoding="utf-8")
print(f"embedded {len(jar)} jar bytes as {len(b64)} base64 chars into oldcast.py")
