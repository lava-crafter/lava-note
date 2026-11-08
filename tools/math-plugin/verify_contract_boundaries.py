"""Verify built sibling AAR/APK boundaries; intentionally permits generic API in production."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
host = Path(__file__).resolve().parents[2]
api = host.parent / "lava_plugin_api"
plugin = host.parent / "lava_math_plugin"
report = {}

for module, exported in {
    "api": ["com/lavacrafter/plugin/api/ILavaPlugin.aidl", "com/lavacrafter/plugin/api/document/IDocumentHost.aidl"],
    "math": ["com/lavacrafter/plugin/math/IMathPlugin.aidl", "com/lavacrafter/plugin/math/IMathEvents.aidl"],
}.items():
    artifact = api / module / "build/outputs/aar" / f"{module}-release.aar"
    with zipfile.ZipFile(artifact) as archive:
        for name in exported:
            assert "aidl/" + name in archive.namelist(), f"Missing public AIDL: {name}"
        with zipfile.ZipFile(io.BytesIO(archive.read("classes.jar"))) as classes:
            names = classes.namelist()
            assert not any(name.startswith(("com/lavacrafter/notes/", "org/matheclipse/")) for name in names)
            if module == "api":
                assert not any("/math/" in name or "/poc/" in name for name in names)
            else:
                assert not any(name.startswith("com/lavacrafter/plugin/api/") for name in names)
    report[module] = {"publicAidl": exported, "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest()}

for label, artifact in {
    "hostDebug": host / "app/build/outputs/apk/debug/app-debug.apk",
    "hostProfile": host / "app/build/outputs/apk/profile/app-profile.apk",
    "hostRelease": host / "app/build/outputs/apk/release/app-release.apk",
    "pluginDebug": plugin / "app/build/outputs/apk/debug/app-debug.apk",
}.items():
    with zipfile.ZipFile(artifact) as archive:
        dex = b"".join(archive.read(name) for name in archive.namelist() if name.startswith("classes") and name.endswith(".dex"))
    assert b"Lcom/lavacrafter/plugin/api/document/DocumentEnvelope;" in dex, label
    has_math = b"Lcom/lavacrafter/plugin/math/IMathPlugin;" in dex
    has_core = b"Lorg/matheclipse/core/eval/EvalEngine;" in dex
    assert has_core == (label == "pluginDebug"), label
    assert has_math == (label in ("pluginDebug", "hostDebug")), label
    if label.startswith("host") and label != "hostDebug":
        assert b"MathPluginPocActivity" not in dex, label
        assert b"Lcom/lavacrafter/notes/data/plugins/PluginDocumentStore;" in dex, label
    if label == "pluginDebug":
        assert b"net/objecthunter/exp4j" not in dex
    report[label] = {"bytes": artifact.stat().st_size, "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest(),
                     "genericApi": True, "mathCapability": has_math, "core": has_core}

args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print("AAR exports and base/math/application boundaries verified")
