#!/usr/bin/env python3
"""Download checksum-pinned catalog model files into a temporary directory."""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import re
import shutil
import tempfile
import threading
import urllib.request
from pathlib import Path


FILE_PATTERN = re.compile(
    r'file\(FileRole\.\w+,\s*"([^"]+)"\s*,\s*"([^"]+)"\s*,\s*"([^"]+)"\s*,'
    r'\s*"([0-9a-f]{64})"\s*,\s*([0-9_]+)L?\s*\)'
)
MODEL_PATTERN = re.compile(r'^\s*(whisper|model)\(\s*"([^"]+)"', re.MULTILINE)
CHUNK_SIZE = 8 * 1024 * 1024
MAX_PARALLEL_RANGES = 8


def catalog_models(catalog: Path) -> dict[str, list[dict]]:
    source = catalog.read_text(encoding="utf-8")
    starts = list(MODEL_PATTERN.finditer(source))
    models = {}
    for index, match in enumerate(starts):
        kind, model_id = match.groups()
        end = starts[index + 1].start() if index + 1 < len(starts) else source.find("\n    );", match.start())
        block = source[match.start():end]
        if kind == "whisper":
            strings = re.findall(r'"([^"]*)"', block)
            pairs = re.findall(r'"([0-9a-f]{64})"\s*,\s*([0-9_]+)L', block)
            if len(strings) < 10 or len(pairs) != 3:
                raise RuntimeError(f"Could not parse Whisper metadata for {model_id}")
            repo, revision, prefix = strings[4], strings[5], strings[6]
            names = [f"{prefix}-encoder.int8.onnx", f"{prefix}-decoder.int8.onnx", f"{prefix}-tokens.txt"]
            files = [
                {"name": name, "repo": repo, "revision": revision, "sha256": pair[0], "size": int(pair[1].replace("_", ""))}
                for name, pair in zip(names, pairs, strict=True)
            ]
        else:
            files = [
                {"name": name, "repo": repo, "revision": revision, "sha256": sha, "size": int(size.replace("_", ""))}
                for name, repo, revision, sha, size in FILE_PATTERN.findall(block)
            ]
            if not files:
                raise RuntimeError(f"Could not parse model files for {model_id}")
        models[model_id] = files
    return models


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        while chunk := source.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def fetch_file(file: dict, destination: Path) -> None:
    if destination.is_file() and sha256_file(destination) == file["sha256"]:
        return
    url = f"https://huggingface.co/{file['repo']}/resolve/{file['revision']}/{file['name']}"
    temporary = destination.with_suffix(destination.suffix + ".part")
    if temporary.is_file() and sha256_file(temporary) == file["sha256"]:
        temporary.replace(destination)
        return
    try:
        if file["size"] > 16 * 1024 * 1024:
            size = download_ranges(url, file["size"], temporary, file["name"])
        else:
            request = urllib.request.Request(url, headers={"User-Agent": "Chatglot-local-voice-bench/1.0"})
            with urllib.request.urlopen(request, timeout=180) as response, temporary.open("wb") as output:
                shutil.copyfileobj(response, output, length=1024 * 1024)
            size = temporary.stat().st_size
        actual_hash = sha256_file(temporary)
        if actual_hash != file["sha256"]:
            raise RuntimeError(f"SHA-256 mismatch for {file['name']}: expected {file['sha256']}, got {actual_hash}")
        if size != file["size"]:
            print(f"Catalog size mismatch for {file['name']}: catalog={file['size']} actual={size}; SHA-256 matches")
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)


def download_ranges(url: str, size: int, destination: Path, label: str) -> int:
    ranges = [
        (index, start, min(start + CHUNK_SIZE - 1, size - 1))
        for index, start in enumerate(range(0, size, CHUNK_SIZE))
    ]
    progress_lock = threading.Lock()
    completed = 0
    with tempfile.TemporaryDirectory(prefix="voice-model-ranges-") as temporary_directory:
        temporary_path = Path(temporary_directory)

        def download_one(index: int, start: int, end: int) -> Path:
            nonlocal completed
            request = urllib.request.Request(
                url,
                headers={
                    "User-Agent": "Chatglot-local-voice-bench/1.0",
                    "Range": f"bytes={start}-{end}",
                },
            )
            chunk_path = temporary_path / f"{index:05d}.part"
            written = 0
            with urllib.request.urlopen(request, timeout=180) as response, chunk_path.open("wb") as output:
                if response.status != 206:
                    raise RuntimeError(f"Range request failed for {label}: HTTP {response.status}")
                while chunk := response.read(1024 * 1024):
                    output.write(chunk)
                    written += len(chunk)
            if written != end - start + 1:
                raise RuntimeError(f"Incomplete range for {label}: {start}-{end}, received {written} bytes")
            with progress_lock:
                completed += written
                print(f"{label}: {completed / size:.0%} ({completed}/{size} bytes)", flush=True)
            return chunk_path

        with concurrent.futures.ThreadPoolExecutor(max_workers=MAX_PARALLEL_RANGES) as executor:
            chunk_paths = list(executor.map(lambda item: download_one(*item), ranges))
        with destination.open("wb") as output:
            for chunk_path in chunk_paths:
                with chunk_path.open("rb") as source:
                    shutil.copyfileobj(source, output, length=1024 * 1024)
    return destination.stat().st_size


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="temporary model directory outside the repository")
    parser.add_argument(
        "--catalog",
        type=Path,
        default=Path(__file__).resolve().parents[2] / "common/src/main/java/io/github/chatglot/voice/local/LocalSpeechModelCatalog.java",
    )
    args = parser.parse_args()
    output = args.output.expanduser().resolve()
    models = catalog_models(args.catalog)
    for model_id, files in models.items():
        directory = output / model_id
        directory.mkdir(parents=True, exist_ok=True)
        for file in files:
            destination = directory / file["name"]
            fetch_file(file, destination)
            print(f"{model_id}: ready {file['name']} ({destination.stat().st_size} bytes)", flush=True)
    print(f"Model directories: {output}", flush=True)


if __name__ == "__main__":
    main()
