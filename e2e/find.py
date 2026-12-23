"""Reads a uiautomator dump: prints "x y" of the first of the given texts that
is on the screen, or every text there is when none is given."""
import re
import sys
import xml.etree.ElementTree as ET

try:
    nodes = list(ET.fromstring(sys.stdin.read()).iter("node"))
except ET.ParseError:
    sys.exit(1)
if len(sys.argv) == 1:
    print(" | ".join(n.get("text") for n in nodes if n.get("text")))
    sys.exit()
for text in sys.argv[1:]:
    for n in nodes:
        if n.get("text") == text:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit()
sys.exit(1)
