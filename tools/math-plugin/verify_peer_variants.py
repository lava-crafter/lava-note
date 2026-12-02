# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Check paired package visibility and signature permissions in actual APK manifests."""
import argparse
import json
import re
from pathlib import Path
import subprocess
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--aapt", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
host = Path(__file__).resolve().parents[2]
plugin = host.parent / "lava_math_plugin"
report = {}
for variant, suffix in (("debug", ".debug"), ("profile", ".profile"), ("release", "")):
    host_package = "com.lavacrafter.notes" + suffix
    plugin_package = "com.lavacrafter.math.plugin" + suffix
    permission = host_package + ".permission.BIND_LAVA_PLUGIN"
    pair = {}
    for label, root, package, peer in (("host", host, host_package, plugin_package), ("plugin", plugin, plugin_package, host_package)):
        name = f"app-{variant}" + ("-unsigned" if label == "plugin" and variant == "release" else "") + ".apk"
        apk = root / "app/build/outputs/apk" / variant / name
        tree = subprocess.check_output([str(args.aapt), "dump", "xmltree", str(apk), "AndroidManifest.xml"], text=True, encoding="utf-8")
        blocks = re.split(r"(?m)^\s*E: ", tree)
        assert f'package="{package}"' in tree, (label, variant, "package")
        assert any(b.startswith("package (") and f'="{peer}"' in b for b in blocks), (label, variant, "peer visibility")
        if variant != "debug":
            assert "com.lavacrafter.notes.debug" not in tree
        if label == "host":
            assert any(b.startswith("permission (") and f'="{permission}"' in b and "android:protectionLevel" in b and "0x2" in b
                       for b in blocks), (label, variant, "signature permission")
        else:
            assert any(b.startswith("service (") and "MathPluginService" in b and "android:permission" in b and f'="{permission}"' in b
                       for b in blocks), (label, variant, "service guard")
        with zipfile.ZipFile(apk) as archive:
            dex = b"".join(archive.read(n) for n in archive.namelist() if n.startswith("classes") and n.endswith(".dex"))
        assert peer.encode() in dex, (label, variant, "peer constant")
        if variant != "debug":
            debug_peer = "com.lavacrafter.math.plugin.debug" if label == "host" else "com.lavacrafter.notes.debug"
            assert debug_peer.encode() not in dex, (label, variant, "debug peer leaked")
        pair[label] = {"package": package, "peer": peer, "permission": permission, "manifestChecked": True, "peerConstantChecked": True}
    report[variant] = pair
args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print("Debug/Profile/Release peer manifests verified")
