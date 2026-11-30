"""Remove redundant per-fork files from completed Measure-BenchmarkSnapshot runs."""

import argparse
import json
import os
import re
import stat
from decimal import Decimal
from pathlib import Path


def linked(path):
    info = path.lstat()
    return stat.S_ISLNK(info.st_mode) or bool(
        getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
    )


def fields(pairs):
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError("duplicate JSON field")
    return value


def parse(payload):
    return json.loads(payload, object_pairs_hook=fields, parse_float=Decimal)


def same_value(left, right):
    if isinstance(left, dict) and isinstance(right, dict):
        return left.keys() == right.keys() and all(same_value(left[k], right[k]) for k in left)
    if isinstance(left, list) and isinstance(right, list):
        return len(left) == len(right) and all(same_value(a, b) for a, b in zip(left, right))
    return isinstance(left, bool) == isinstance(right, bool) and left == right


def read_run(directory):
    manifest_path = directory / "run.json"
    stream_path = directory / "measurements.jsonl"
    if linked(manifest_path) or linked(stream_path):
        return {}
    manifest = parse(manifest_path.read_bytes())
    expected = {
        (runner, scenario, fork)
        for runner in manifest["runners"]
        for scenario in manifest["scenarios"]
        for fork in range(1, manifest["forks"] + 1)
    }
    if len(expected) != manifest["resultCount"]:
        return {}
    results = {}
    with stream_path.open(encoding="utf-8-sig") as stream:
        for line in stream:
            row = parse(line)
            key = (row["runner"], row["scenario"], row["fork"])
            if key not in expected or row["result"]["scenario"] != key[1]:
                return {}
            expected.remove(key)
            stem = "-".join(map(str, key))
            if not re.fullmatch(r"[A-Za-z0-9_.-]+", stem) or stem in results:
                return {}
            results[stem] = row
    return {} if expected else results


def redundant(path, expected, allow_empty):
    payload = path.read_bytes()
    if allow_empty and not payload.strip():
        return True
    if expected is None:
        return False
    try:
        return same_value(parse(payload), expected)
    except (UnicodeError, ValueError):
        return False


def compact(root, apply):
    count = size = runs = 0
    for current, dirs, files in os.walk(root):
        directory = Path(current)
        dirs[:] = [d for d in dirs if d not in {".git", ".gradle", ".kotlin"}
                   and not linked(directory / d)]
        if "run.json" not in files or "measurements.jsonl" not in files:
            continue
        names = set(files)
        if not any(n.endswith((".stdout.txt", ".stderr.txt", "-affinity.json"))
                   or n.endswith(".jsonl") and n != "measurements.jsonl" for n in names):
            continue
        try:
            results = read_run(directory)
        except (UnicodeError, KeyError, TypeError, ValueError):
            continue
        runs += bool(results)
        for stem, row in results.items():
            for suffix, expected, allow_empty in (
                (".jsonl", row["result"], False),
                (".stdout.txt", row["result"], True),
                (".stderr.txt", None, True),
                ("-affinity.json", row.get("affinity"), False),
            ):
                name = stem + suffix
                if name not in names:
                    continue
                path = directory / name
                if linked(path) or not redundant(path, expected, allow_empty):
                    continue
                size += path.stat().st_size
                if apply:
                    path.unlink()
                count += 1
    return {"applied": apply, "completeRuns": runs, "files": count, "logicalBytes": size}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--apply", action="store_true", help="remove verified duplicates")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    roots = (repo / "build", repo / ".agent_tmp", repo / "winrt-benchmarks" / "build")
    location = args.directory.absolute()
    if not location.is_dir() or location.resolve() != location or not any(
        location.is_relative_to(allowed) for allowed in roots
    ):
        parser.error("select a local benchmark results directory under build, .agent_tmp, or winrt-benchmarks/build")
    print(json.dumps(compact(location, args.apply)))
