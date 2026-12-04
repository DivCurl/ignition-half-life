# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Checks which build a gateway.jar is: a release jar must hold none of the demo build's code or
# files (the classes from ignition-module/gateway/src/demo/java, the files from src/demo/resources);
# a demo jar must hold them. The packaging scripts run it on every jar they package.
#
#   python -I check-jar-demo.py GATEWAY_JAR release|demo
import os
import sys
import zipfile

jar, kind = sys.argv[1], sys.argv[2]
here = os.path.dirname(os.path.abspath(__file__))
demo_root = os.path.join(here, "..", "..", "ignition-module", "gateway", "src", "demo")


def demo_entries():
    """What the demo build adds to the jar: its classes (by source file name) and its resources."""
    classes, files = set(), set()
    java = os.path.join(demo_root, "java")
    for d, _, names in os.walk(java):
        for n in names:
            if n.endswith(".java"):
                rel = os.path.relpath(os.path.join(d, n), java).replace(os.sep, "/")
                classes.add(rel[:-5])
    res = os.path.join(demo_root, "resources")
    for d, _, names in os.walk(res):
        for n in names:
            files.add(os.path.relpath(os.path.join(d, n), res).replace(os.sep, "/"))
    return classes, files


classes, files = demo_entries()
if not classes:
    print("no demo sources in " + demo_root)
    sys.exit(1)
with zipfile.ZipFile(jar) as z:
    names = z.namelist()
found = []
for n in names:
    if n.endswith(".class"):
        base = n[:-6].split("$")[0]
        if base in classes:
            found.append(n)
    elif n in files or n.startswith("demo/"):
        found.append(n)

if kind == "release":
    if found:
        print("ERROR: the release jar holds the demo build's code or files (build it with mvn clean package, without -Pdemo):")
        for n in found[:20]:
            print("  " + n)
        sys.exit(1)
    print("gateway.jar is a release build: none of the demo's %d classes or %d files in it" % (len(classes), len(files)))
elif kind == "demo":
    missing = [c + ".class" for c in sorted(classes) if c + ".class" not in names] + [f for f in sorted(files) if f not in names]
    if missing:
        print("ERROR: the demo jar lacks the demo build's code or files (build it with mvn -Pdemo clean package):")
        for n in missing[:20]:
            print("  " + n)
        sys.exit(1)
    print("gateway.jar is a demo build: %d demo classes and %d files in it" % (len(classes), len(files)))
else:
    print("usage: check-jar-demo.py GATEWAY_JAR release|demo")
    sys.exit(2)
