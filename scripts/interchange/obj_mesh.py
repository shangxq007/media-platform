#!/usr/bin/env python3
"""Import a single ASCII OBJ mesh into the platform indexed triangle representation."""
import argparse
import json
import math
import re
from pathlib import Path


def read_mesh(data, name):
    if len(data) > 256 * 1024 or not 1 <= len(name.strip()) <= 80:
        raise ValueError("Specify a bounded mesh and name")
    vertices, triangles = [], []
    for number, line in enumerate(data.decode("ascii").splitlines(), 1):
        fields = line.partition("#")[0].split()
        if not fields:
            continue
        if fields[0] == "v" and len(fields) == 4:
            xyz = list(map(float, fields[1:]))
            if not all(math.isfinite(v) and abs(v) <= 100000 for v in xyz):
                raise ValueError(f"Invalid position on line {number}")
            vertices.append(dict(zip("xyz", xyz)))
        elif fields[0] == "f" and len(fields) == 4 and all(re.fullmatch("[1-9][0-9]{0,3}", v) for v in fields[1:]):
            indices = [int(v)-1 for v in fields[1:]]
            if max(indices) >= len(vertices) or len(set(indices)) != 3:
                raise ValueError(f"Unresolved or degenerate face on line {number}")
            triangles.append(dict(zip("abc", indices)))
        elif fields[0] == "o" and len(fields) == 2:
            continue
        else:
            raise ValueError(f"Unsupported OBJ statement on line {number}")
        if max(len(vertices), len(triangles)) > 2048:
            raise ValueError("Mesh exceeds import limits")
    if not triangles:
        raise ValueError("Expected triangular mesh surfaces")
    return {"name":name.strip(),"vertices":vertices,"triangles":triangles}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("obj", type=Path)
    parser.add_argument("--name", required=True)
    args = parser.parse_args()
    with args.obj.open("rb") as f:
        print(json.dumps(read_mesh(f.read(256 * 1024 + 1), args.name)))
