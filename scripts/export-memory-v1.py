#!/usr/bin/env python3
"""Export a stopped V2 memory scope to a new, independent V1 directory."""
import argparse
import json
from pathlib import Path
import shutil
import tempfile


def export(source, destination):
    source = source.resolve(strict=True)
    destination = destination.resolve()
    if destination.exists() or source in destination.parents:
        raise ValueError("Choose a new directory outside the source scope")
    if any((source / item).exists() for item in (".memory-update.properties", ".memory-batch.properties")):
        raise ValueError("Finish pending V2 recovery first")
    raw = (source / "MEMORY_INDEX.json").read_bytes()
    index = json.loads(raw)
    if index.get("version") != 2:
        raise ValueError("Expected V2 index")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        output = Path(tmp) / "scope"
        details = output / "memories"
        details.mkdir(parents=True)
        used = set()
        for row in index["memories"]:
            path = Path(row["file"])
            if path.is_symlink() or path.resolve().parent != source / "memories" or path.name in used:
                raise ValueError("Ambiguous or out-of-scope detail")
            used.add(path.name)
            shutil.copy2(path, details / path.name)
            row["file"] = str(destination / "memories" / path.name)
            for key in ("retention", "status", "sourceType", "revision", "importance"):
                row.pop(key, None)
        index.pop("committedBatches", None)
        index["version"] = 1
        (output / "MEMORY_INDEX.json").write_text(json.dumps(index, ensure_ascii=False, indent=2), encoding="utf-8")
        if (source / "DREAM_STATE.json").is_file():
            shutil.copy2(source / "DREAM_STATE.json", output)
        if (source / "MEMORY_INDEX.json").read_bytes() != raw:
            raise ValueError("Source changed during export")
        output.rename(destination)
    return len(used)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    print("Exported", export(args.source, args.destination), "records. V1 has no pin protection.")
