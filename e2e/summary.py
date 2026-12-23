"""Prints the results of `am instrument -r` and fails when a test failed."""
import re
import sys

text = open(sys.argv[1], errors="replace").read()
bad, total = 0, 0
fields = {}
for part in re.split(r"(?m)^INSTRUMENTATION_", text):
    m = re.match(r"STATUS: (\w+)=(.*)", part, re.S)
    if m:
        fields[m[1]] = m[2].strip()
        continue
    m = re.match(r"STATUS_CODE: (-?\d+)", part)
    if m and m[1] == "2":  # E2eBase.note()
        print("note   ", fields.pop("note", ""))
        continue
    if not m or m[1] == "1":
        continue
    total += 1
    name = fields.get("class", "?").rsplit(".", 1)[-1] + "." + fields.get("test", "?")
    word = {"0": "ok     ", "-3": "ignored", "-4": "skipped"}.get(m[1], "FAILED ")
    print(word, name)
    if word == "FAILED ":
        bad += 1
        print("        " + "\n        ".join(fields.get("stack", "").splitlines()[:32]))
    fields = {}
if "INSTRUMENTATION_CODE: -1" not in text or total == 0:
    bad += 1
    print("the test run itself broke:\n" + text[-2500:])
print(f"{total} tests, {bad} failed")
sys.exit(1 if bad else 0)
