#!/usr/bin/env python3
"""Fail-closed contract guard for the audio-mixing authority/BMF-first slice."""
from __future__ import annotations

import argparse
import re
import shutil
import tempfile
from pathlib import Path

REQUIRED_DECISIONS = {
    "OD-001", "OD-002", "OD-003", "OD-004", "OD-005", "OD-006",
    "OD-009", "OD-010", "OD-011",
}

FILES = {
    "decisions": "docs/governance/OWNER_DECISIONS.md",
    "definition": "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java",
    "planner": "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java",
    "materializer": "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/renderplan/DefaultRenderMaterializer.java",
    "bmf": "providers/bmf-provider-module/src/main/python/gbmf_v1/multitrack.py",
    "clip_editor": "frontend/src/product/timeline/ClipEditor.tsx",
}


def read(root: Path, key: str) -> str:
    path = root / FILES[key]
    if not path.is_file() or path.is_symlink():
        raise RuntimeError(f"required authority file missing: {FILES[key]}")
    return path.read_text(encoding="utf-8")


AUDIO_PACKAGE = Path("com/example/platform/audio/domain/mix")
TIMELINE = Path("modules/editing/timeline-module/src/main/java/com/example/platform/timeline")
DELEGATES = {
    "app/InternalTimelineCandidateAdapter.java": ("fromCanonicalJson",),
    "diff/application/TimelinePatchApplier.java": ("fromCanonicalJson",),
    "diff/calculation/CanonicalTimelineDiffCalculator.java": ("canonicalJson", "semanticFingerprint"),
}


def mix_sources(root: Path) -> dict[Path, str]:
    sources = {}
    for pattern in ("*/src/*/java", "platform-algorithms/*/src/*/java", "applications/*/src/*/java",
                    "modules/*/*/src/*/java", "providers/*/src/*/java",
                    "foundation/*/src/*/java", "foundation/*/*/src/*/java"):
        for folder in root.glob(pattern):
            if folder.parent.name in {"test", "testFixtures"}:
                continue
            for path in folder.rglob("*.java"):
                if path.is_symlink():
                    raise RuntimeError(f"linked Java source: {path.relative_to(root)}")
                text = path.read_text(encoding="utf-8")
                if "audiomix" in text.lower():
                    sources[path.relative_to(root)] = re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)
    return sources


def check_mix(sources: dict[Path, str]) -> list[str]:
    """H11. Check the component codec separately from whole-document serialization."""
    failures = []
    owners = [path for path, code in sources.items() if re.search(r"\bclass\s+AudioMixCanonicalSemantics\b", code)]
    if len(owners) != 1:
        return ["expected exactly one AudioMix codec and fingerprint owner"]
    owner = owners[0]
    roots = ("modules/editing/audio-module/src/main/java", "modules/editing/timeline-module/src/main/java", "modules/editing/timeline-module/src/audio/java")
    if owner.parent not in {Path(folder) / AUDIO_PACKAGE for folder in roots}:
        failures.append("AudioMix authority outside the Audio package")
    code = sources[owner]
    package = "package com.example.platform.audio.domain.mix;"
    model = sources.get(owner.with_name("AudioMix.java"), "")
    if package not in code or package not in model or not re.search(r"\brecord\s+AudioMix\b", model):
        failures.append("AudioMix and its authority must have the same package owner")
    for name in ("canonicalValue", "canonicalJson", "fromCanonicalJson", "semanticFingerprint"):
        if not re.search(r"\bpublic\s+static\s+\w+\s+" + name + r"\s*\(", code):
            failures.append("missing AudioMix authority method: " + name)
    for file, methods in DELEGATES.items():
        delegate = sources.get(TIMELINE / file, "")
        for name in methods:
            if not re.search(r"\bAudioMixCanonicalSemantics\s*\.\s*" + name + r"\s*\(", delegate):
                failures.append(f"missing AudioMix delegation: {file} {name}")
    for path, text in sources.items():
        if path == owner:
            continue
        # Track AudioMix parameters and local values, including an accessor used inline.
        names = re.findall(r"\bAudioMix\s+(\w+)\s*(?=[,)=;])", text)
        names.extend(re.findall(
            r"\bvar\s+(\w+)\s*=\s*(?:[\w.]+\.)?(?:getAudioMix|audioMix)\s*\(\s*\)\s*;", text))
        mix = r"\b(?:" + "|".join(["audioMix", "getAudioMix", "AudioMix", *names]) + r")\b"
        if re.search(r"(?:audioMixFingerprint|fingerprintAudioMix|audioMixDigest|hashAudioMix)", text, re.I) or re.search(
                r"\b(?:digest|fingerprint|sha256|hashBytes|hashString)\s*\([^;{}]*?" + mix, text):
            failures.append(f"second AudioMix fingerprint: {path}")
        if re.search(r"\b(?:encodeAudioMix|decodeAudioMix|serializeAudioMix|deserializeAudioMix|AudioMixCodec)\b", text) or re.search(
                r"\b(?:treeToValue|readValue|convertValue|valueToTree|writeValueAsBytes|writeValueAsString)"
                r"\s*\([^;{}]*?" + mix, text):
            failures.append(f"second AudioMix codec: {path}")
    return failures


def check(root: Path) -> list[str]:
    failures: list[str] = []
    try:
        decisions = read(root, "decisions")
        ids = re.findall(r"\|\s*(OD-\d{3})\s*\|", decisions)
        if len(ids) != len(set(ids)):
            failures.append("duplicate Owner decision id")
        missing = REQUIRED_DECISIONS - set(ids)
        if missing:
            failures.append("missing Owner decisions: " + ",".join(sorted(missing)))
        for text in ("Canonical Timeline", "Operation", "CAS", "BMF", "formal path",
                     "no compatibility layer", "explicit Canonical AudioRoute"):
            if text.lower() not in decisions.lower():
                failures.append("Owner decision text missing: " + text)

        definition = read(root, "definition")
        for op in ("audio.gain.set", "audio.mute.set", "audio.balance.set"):
            if op not in definition:
                failures.append("canonical audio operation missing: " + op)

        planner = read(root, "planner")
        if "AudioRoute.of" not in planner or "AudioMixReplaced" not in planner:
            failures.append("canonical AudioRoute lifecycle is not wired through planning")

        materializer = read(root, "materializer")
        if "TimedTrackInput" not in materializer or "routeFor(" not in materializer:
            failures.append("materializer does not carry canonical audio routing")
        if "AUDIO_MIX node" in materializer and "No separate AUDIO_MIX" not in materializer:
            failures.append("parallel AUDIO_MIX authority remains")

        bmf = read(root, "bmf")
        if "amix" not in bmf or "'pan'" not in bmf or "'volume'" not in bmf:
            failures.append("BMF graph does not execute gain/pan/mix")
        if "FFMPEG_ARGV" in bmf:
            failures.append("BMF graph must not become an FFmpeg provider argv path")

        editor = read(root, "clip_editor")
        for label in ("Audio gain", "Mute clip", "Audio pan", "Apply audio mix"):
            if label not in editor:
                failures.append("browser audio control missing: " + label)
    except RuntimeError as error:
        failures.append(str(error))
    return failures


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--h11", action="store_true", help="Run just the Gradle AudioMix ownership check")
    args = parser.parse_args()
    root = args.root.resolve()
    sources = mix_sources(root)
    failures = check_mix(sources)
    if not args.h11:
        failures.extend(check(root))
    if args.self_test:
        test_path = TIMELINE / "app/CompetingMix.java"
        aggregate = "var doc = new TimelineDocument(source.getAudioMix()); return digester.digest(doc);"
        if check_mix({**sources, test_path: aggregate}):
            failures.append("whole-document digest confused with AudioMix fingerprint")
        for issue, declaration in (
            ("codec", "String encode(AudioMix mix) { return mapper.writeValueAsString(mix); }"),
            ("fingerprint", "byte[] stamp(AudioMix mix) { return digest(mix.toString()); }"),
            ("fingerprint", "var mix = source.getAudioMix(); return digest(mix);"),
        ):
            negative = check_mix({**sources, test_path: declaration})
            if negative != [f"second AudioMix {issue}: {test_path}"]:
                failures.append(f"second {issue} negative control failed")
        if not args.h11:
            with tempfile.TemporaryDirectory() as tmp:
                copy = Path(tmp)
                for rel in FILES.values():
                    src = root / rel
                    dst = copy / rel
                    dst.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copyfile(src, dst)
                mutated = copy / FILES["definition"]
                mutated.write_text(mutated.read_text(encoding="utf-8").replace("audio.gain.set", "audio.gain.removed"),
                                   encoding="utf-8")
                if "canonical audio operation missing: audio.gain.set" not in check(copy):
                    failures.append("negative control was not rejected")
        print("AUDIO_AUTHORITY_GUARD_SELFTEST=" + ("PASS" if not failures else "FAIL"))
    for failure in failures:
        print("AUDIO_AUTHORITY_GUARD_FAILURE=" + failure)
    print("AUDIO_AUTHORITY_GUARD=" + ("PASS" if not failures else "FAIL"))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
