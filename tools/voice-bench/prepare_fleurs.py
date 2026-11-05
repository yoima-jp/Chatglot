#!/usr/bin/env python3
"""Fetch a deterministic, Opus-channel FLEURS test set outside the repository."""

from __future__ import annotations

import argparse
import csv
import io
import json
import shutil
import subprocess
import tarfile
import tempfile
import unicodedata
import urllib.request
from pathlib import Path, PurePosixPath


DATASET_REVISION = "70bb2e84b976b7e960aa89f1c648e09c59f894dd"
BASE_URL = f"https://huggingface.co/datasets/google/fleurs/resolve/{DATASET_REVISION}/data"
LANGUAGES = {
    "ja": "ja_jp",
    "en": "en_us",
    "zh": "cmn_hans_cn",
    "ko": "ko_kr",
    "es": "es_419",
    "de": "de_de",
    "fr": "fr_fr",
    "ru": "ru_ru",
    "pt": "pt_br",
}


class ProgressReader:
    def __init__(self, stream, total: int, label: str) -> None:
        self.stream = stream
        self.total = total
        self.label = label
        self.read_bytes = 0
        self.next_report = 64 * 1024 * 1024

    def read(self, size: int = -1) -> bytes:
        chunk = self.stream.read(size)
        self.read_bytes += len(chunk)
        if self.read_bytes >= self.next_report:
            print(f"{self.label}: {self.read_bytes / 1024**2:.0f}/{self.total / 1024**2:.0f} MiB", flush=True)
            self.next_report = self.read_bytes + 64 * 1024 * 1024
        return chunk

    def __getattr__(self, name):
        return getattr(self.stream, name)


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "Chatglot-local-voice-bench/1.0"})
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.read()


def normalized_reference(text: str) -> str:
    text = unicodedata.normalize("NFKC", text).casefold()
    return "".join(character for character in text if character.isalnum())


def choose_samples(tsv: bytes, count: int) -> list[dict]:
    rows = csv.reader(io.StringIO(tsv.decode("utf-8")), delimiter="\t")
    candidates = []
    seen = set()
    for row in rows:
        if len(row) < 6:
            continue
        try:
            duration = int(row[5]) / 16000
        except ValueError:
            continue
        reference = row[2]
        identity = normalized_reference(reference)
        if not 2 <= duration <= 8 or not identity or identity in seen:
            continue
        seen.add(identity)
        candidates.append({
            "id": int(row[0]),
            "filename": row[1],
            "reference": reference,
            "seconds": duration,
        })

    candidates.sort(key=lambda sample: sample["id"])
    if len(candidates) < count:
        raise RuntimeError(f"Only {len(candidates)} unique FLEURS samples are 2–8 seconds; need {count}")
    if count == 1:
        return [candidates[len(candidates) // 2]]
    indices = [round(index * (len(candidates) - 1) / (count - 1)) for index in range(count)]
    return [candidates[index] for index in indices]


def extract_selected(config: str, samples: list[dict], raw_dir: Path) -> None:
    selected = {sample["filename"] for sample in samples}
    archive_url = f"{BASE_URL}/{config}/audio/test.tar.gz"
    request = urllib.request.Request(archive_url, headers={"User-Agent": "Chatglot-local-voice-bench/1.0"})
    with urllib.request.urlopen(request, timeout=120) as response:
        total = int(response.headers.get("Content-Length", "0"))
        progress = ProgressReader(response, total, f"{config} test archive")
        found = set()
        with tarfile.open(fileobj=progress, mode="r|gz") as archive:
            for member in archive:
                basename = PurePosixPath(member.name).name
                if not member.isfile() or basename not in selected:
                    continue
                source = archive.extractfile(member)
                if source is None:
                    continue
                destination = raw_dir / basename
                with source, destination.open("wb") as output:
                    shutil.copyfileobj(source, output)
                found.add(basename)
                if found == selected:
                    break
        missing = selected - found
        if missing:
            raise RuntimeError(f"FLEURS archive omitted selected clips: {sorted(missing)}")
        print(f"{config}: extracted {len(found)} clips ({progress.read_bytes / 1024**2:.1f} MiB streamed)", flush=True)


def convert_with_opus(ffmpeg: str, source: Path, destination: Path, work_dir: Path) -> None:
    encoded = work_dir / "roundtrip.ogg"
    encode = [
        ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
        "-ac", "1", "-ar", "48000", "-c:a", "libopus", "-b:a", "28k",
        "-application", "voip", "-vbr", "constrained", "-f", "ogg", str(encoded),
    ]
    decode = [
        ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(encoded),
        "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", str(destination),
    ]
    subprocess.run(encode, check=True)
    subprocess.run(decode, check=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "output",
        nargs="?",
        type=Path,
        default=Path(tempfile.gettempdir()) / "chatglot-voice-bench-fleurs",
        help="temporary output directory (default: system temp/chatglot-voice-bench-fleurs)",
    )
    parser.add_argument("--samples", type=int, default=8, help="unique utterances per language (default: 8)")
    parser.add_argument("--ffmpeg", default="ffmpeg", help="ffmpeg executable with libopus support")
    args = parser.parse_args()
    if args.samples < 1:
        parser.error("--samples must be positive")
    output = args.output.expanduser().resolve()
    output.mkdir(parents=True, exist_ok=True)

    metadata = {
        "dataset": "google/fleurs",
        "revision": DATASET_REVISION,
        "split": "test",
        "license": "CC-BY-4.0",
        "opus": {"sample_rate": 48000, "channels": 1, "bitrate": 28000, "application": "voip"},
        "output": {"sample_rate": 16000, "channels": 1, "sample_format": "PCM signed 16-bit little-endian WAV"},
        "languages": {},
    }
    manifest = ["language\tpath\treference"]
    for language, config in LANGUAGES.items():
        tsv = fetch(f"{BASE_URL}/{config}/test.tsv")
        samples = choose_samples(tsv, args.samples)
        audio_dir = output / "audio" / language
        audio_dir.mkdir(parents=True, exist_ok=True)
        for index, sample in enumerate(samples, 1):
            sample["wav"] = (audio_dir / f"{index:02d}.wav").resolve()

        missing_audio = [sample for sample in samples if not sample["wav"].is_file()]
        if missing_audio:
            with tempfile.TemporaryDirectory(prefix=f"fleurs-{language}-", dir=output) as temporary:
                temporary_path = Path(temporary)
                extract_selected(config, missing_audio, temporary_path)
                for sample in missing_audio:
                    source = temporary_path / sample["filename"]
                    convert_with_opus(args.ffmpeg, source, sample["wav"], temporary_path)

        for sample in samples:
            manifest.append(f"{language}\t{sample['wav']}\t{sample['reference'].replace(chr(9), ' ').replace(chr(10), ' ')}")
        metadata["languages"][language] = {
            "config": config,
            "sample_count": len(samples),
            "items": [
                {
                    "id": sample["id"],
                    "filename": sample["filename"],
                    "seconds": sample["seconds"],
                    "reference": sample["reference"],
                    "wav": str(sample["wav"]),
                }
                for sample in samples
            ],
        }
        print(f"{language}: {len(samples)} selected", flush=True)

    (output / "manifest.tsv").write_text("\n".join(manifest) + "\n", encoding="utf-8", newline="\n")
    (output / "source.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(f"Manifest: {output / 'manifest.tsv'}", flush=True)
    print(f"Source metadata: {output / 'source.json'}", flush=True)


if __name__ == "__main__":
    main()
