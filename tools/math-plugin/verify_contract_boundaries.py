# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Verify compute-only contracts and host-owned persistence in built sibling artifacts."""
import argparse
import hashlib
import io
import json
import re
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
    "api": ["com/lavacrafter/plugin/api/ILavaPlugin.aidl"],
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
                assert not any("/math/" in name or "/poc/" in name or "/document/" in name for name in names)
            else:
                assert not any(name.startswith("com/lavacrafter/plugin/api/") for name in names)
                assert not any("MathEditorDraft" in name or "Document" in name for name in names)
                assert "com/lavacrafter/plugin/math/MathResult.class" in names
                assert "com/lavacrafter/plugin/math/MathValue.class" in names
                assert "com/lavacrafter/plugin/math/ScalarBatch.class" in names
                assert "com/lavacrafter/plugin/math/GraphAnalysis.class" in names
                assert "com/lavacrafter/plugin/math/CurveResult.class" in names
                assert "com/lavacrafter/plugin/math/DerivativeEval.class" in names
                assert "com/lavacrafter/plugin/math/SolveEval.class" in names
    report[module] = {"publicAidl": exported, "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest()}

def release_apk(project):
    """P8: a release APK is signed when the local release signing files exist, unsigned otherwise."""
    signed = project / "app/build/outputs/apk/release/app-release.apk"
    return signed if signed.exists() else project / "app/build/outputs/apk/release/app-release-unsigned.apk"

for label, artifact in {
    "hostDebug": host / "app/build/outputs/apk/debug/app-debug.apk",
    "hostProfile": host / "app/build/outputs/apk/profile/app-profile.apk",
    "hostRelease": release_apk(host),
    "pluginDebug": plugin / "app/build/outputs/apk/debug/app-debug.apk",
    "pluginProfile": plugin / "app/build/outputs/apk/profile/app-profile.apk",
    "pluginRelease": release_apk(plugin),
}.items():
    with zipfile.ZipFile(artifact) as archive:
        dex = b"".join(archive.read(name) for name in archive.namelist() if name.startswith("classes") and name.endswith(".dex"))
    for obsolete in (b"Lcom/lavacrafter/plugin/api/document/DocumentEnvelope;", b"IDocumentHost;", b"MathEditorDraft;", b"PluginMathDocument;"):
        if obsolete == b"MathEditorDraft;":
            assert b"Lcom/lavacrafter/plugin/math/MathEditorDraft;" not in dex, label
        else:
            assert obsolete not in dex, (label, obsolete)
    has_base = b"Lcom/lavacrafter/plugin/api/ILavaPlugin;" in dex
    assert has_base, label
    host_storage = b"Lcom/lavacrafter/notes/data/plugins/DocumentEnvelope;" in dex
    assert host_storage == label.startswith("host"), label
    owned_math_state = b"Lcom/lavacrafter/notes/math/MathObjectMetadata;" in dex
    assert owned_math_state == label.startswith("host"), label
    has_math = b"Lcom/lavacrafter/plugin/math/IMathPlugin;" in dex
    has_core = b"Lorg/matheclipse/core/eval/EvalEngine;" in dex
    assert has_core == label.startswith("plugin"), label
    assert has_math, label
    if label.startswith("host") and label != "hostDebug":
        assert b"MathPluginPocActivity" not in dex, label
        assert b"Lcom/lavacrafter/notes/data/plugins/PluginDocumentStore;" in dex, label
    # R2 removed the host's legacy evaluator: no APK may carry exp4j.
    assert b"net/objecthunter/exp4j" not in dex, label
    report[label] = {"bytes": artifact.stat().st_size, "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest(),
                     "genericApi": has_base, "mathCapability": has_math, "core": has_core,
                     "legacyExp4jStillPresent": b"net/objecthunter/exp4j" in dex}

for source in (plugin / "app/src/main/java").rglob("*.kt"):
    text = source.read_text(encoding="utf-8")
    assert not any(token in text for token in ("java.io.File", "cacheDir", "filesDir", "createTempFile", "requestSave", "IDocumentHost", "PluginMathDocument")), source
for name in ("IMathPlugin", "IMathEvents"):
    text = (api / "math/src/main/aidl/com/lavacrafter/plugin/math" / (name + ".aidl")).read_text(encoding="utf-8")
    assert not any(token in text for token in ("requestSave", "onSaveResult", "IDocumentHost", "editorDraft", "documentId")), name
for name, expected in {
    "IMathPlugin": ["openSession", "evaluate", "cancel", "closeSession", "evaluateExact", "cancelExact", "evaluateInputs", "evaluateGraph", "solveGraphs", "evaluateGeometry", "analyzeGraph", "evaluateCurve", "differentiate", "solveExact"],
    "IMathEvents": ["onOpened", "onEvaluated", "onError", "onExactEvaluated"],
}.items():
    aidl = (api / "math/src/main/aidl/com/lavacrafter/plugin/math" / (name + ".aidl")).read_text(encoding="utf-8")
    assert re.findall(r"void\s+(\w+)\(", aidl) == expected, "Do not renumber existing math transactions"
host_models = list((host / "app/src/main/java/com/lavacrafter/notes/data/math").glob("*.kt")) + [
    host / "app/src/main/java/com/lavacrafter/notes/data/MathSourceSnapshotStore.kt",
    host / "app/src/main/java/com/lavacrafter/notes/math/MathObjectMetadata.kt",
    host / "app/src/main/java/com/lavacrafter/notes/math/MathScalarInput.kt",
    host / "app/src/main/java/com/lavacrafter/notes/math/PreparedGraphInput.kt",
    host / "app/src/main/java/com/lavacrafter/notes/math/MathPreparedFunctions.kt",
    host / "app/src/main/java/com/lavacrafter/notes/math/MathSerializationModels.kt",
]
for source in host_models:
    assert "com.lavacrafter.plugin" not in source.read_text(encoding="utf-8"), "Host persistence must not depend on transport codecs"
report["mathExtension"] = {"baseWire": "3/0", "mathCapability": "2/9", "graphResultFormat": 1, "graphAnalysisFormat": 1, "curveResultFormat": 1, "derivativeEvalFormat": 1, "solveEvalFormat": 1, "graphSolveFormat": 1, "geometryEvalFormat": 1, "scalarBatchFormat": 1, "exactFormat": 1,
                           "existingTransactionOrderPreserved": True, "hostStorageIndependent": True, "hostWorkspaceSourceFormat": 9}
report["sourceOwnership"] = {"pluginFileCreation": False, "pluginSaveProtocol": False, "apiPersistenceTypes": False}

for name in ("MathRendering.kt", "MathOverlayView.kt", "MathModels.kt", "MathTouchRouter.kt"):
    source = (host / "app/src/main/java/com/lavacrafter/notes/math" / name).read_text(encoding="utf-8")
    assert not any(token in source for token in ("buildExpression(", "evaluateExpression(", "normalizeMathExpression(", "sampleFunctionGraph(", "sampleFunctionGraphPolyline(", "IMathPlugin")), "Draw/hit/labels must consume prepared geometry: " + name
# P7-D/P8-3: the native formula model, field, keypad and preview only edit and typeset raw text; they never compute.
for source in [*(host / "app/src/main/java/com/lavacrafter/notes/math/input").glob("*.kt"), host / "app/src/main/java/com/lavacrafter/notes/math/MathLatexPreview.kt"]:
    text = source.read_text(encoding="utf-8")
    assert not any(token in text for token in ("com.lavacrafter.plugin", "IMathPlugin", "MathInputClient", "suspend fun", "runBlocking")), "Formula input/typesetting must not compute: " + source.name
# Constructions read finished solve outcomes; neither they nor the geometry may evaluate or call IPC.
for name in ("MathConstruction.kt", "MathGeometry.kt", "MathIntersections.kt", "MathWidgetUtils.kt", "MathGraphSolving.kt", "MathExactGeometry.kt", "MathExactText.kt", "MathFunctionTangent.kt", "MathSolutionSets.kt"):
    source = (host / "app/src/main/java/com/lavacrafter/notes/math" / name).read_text(encoding="utf-8")
    assert not any(token in source for token in ("exp4j", "ExpressionBuilder", "IMathPlugin", "MathInputClient", "suspend fun")), "Constructions must stay synchronous lookups: " + name
for source in (host / "app/src/main/java").rglob("*.kt"):
    assert "net.objecthunter" not in source.read_text(encoding="utf-8"), source
report["functionConsumers"] = {"drawHitLabelsHaveNoEvaluatorOrIpc": True, "constructionsUsePluginSolving": True, "hostExp4j": False}

args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print("AAR exports and base/math/application boundaries verified")
