#!/usr/bin/env python3
"""Builds the node-by-task matrix (CF-06) from the worker logs of one run.

Every worker writes one line per finished task, with the node that did it and the ID that proves it:

    transition stage=INGESTION book=1342 task=<uuid> node=lab-pc07 attempt=1 status=COMPLETED error=-
    index book=1342 task=<uuid> node=lab-pc08 attempt=1 status=COMPLETED
    request id=<X-Request-Id> node=lab-pc09 method=GET path=/search status=200 version=7 ms=3
    publish version=7 books=120 new=20 digest=sha256:... token=3 node=lab-pc08
    coordinator: elected token=COORDINATOR#2@lab-pc07 seeded=500

The matrix has one row per node: how many books it ingested and indexed and how many searches it
answered, each with one ID to look up in its log, and whether it published a version or was the
coordinator. A node that did not ingest, index AND search is marked, because the statement asks
that any worker can do any task.

    evidence/build-matrix.py runs/<run_id>/logs > evidence/node-task-matrix.md
    evidence/build-matrix.py --run-id <run_id> --require-all lab-pc07.log lab-pc08.log

Only the standard library: it runs as it is on the lab machines.
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable, Iterator

FIELD = re.compile(r"(\w+)=(\S+)")

INGEST, INDEX, SEARCH = "ingest", "index", "search"
REQUIRED = (INGEST, INDEX, SEARCH)
# Only the search itself: /search/filters and the other routes under it do not count.
SEARCH_PATH = "/search"


@dataclass(frozen=True)
class Event:
    """One finished task of one node, with the ID that proves it."""

    node: str
    kind: str
    proof: str


@dataclass
class Tasks:
    """What one node did during the run."""

    count: int = 0
    example: str | None = None

    def add(self, proof: str) -> None:
        self.count += 1
        if self.example is None:
            self.example = proof


@dataclass
class Node:
    name: str
    tasks: dict[str, Tasks] = field(default_factory=lambda: {kind: Tasks() for kind in REQUIRED})
    versions: list[str] = field(default_factory=list)
    leaderships: list[str] = field(default_factory=list)

    def missing(self) -> list[str]:
        return [kind for kind in REQUIRED if self.tasks[kind].count == 0]


def fields_after(line: str, marker: str) -> dict[str, str] | None:
    """The key=value pairs of the message that starts with marker, or None if it is not there."""
    start = line.find(marker)
    if start < 0:
        return None
    return dict(FIELD.findall(line[start:]))


def parse(line: str) -> Event | None:
    """The finished task a log line reports, or None if it reports none."""
    if (f := fields_after(line, "transition stage=")) is not None:
        if f.get("stage") == "INGESTION" and f.get("status") == "COMPLETED":
            return Event(f["node"], INGEST, f"book {f['book']}, task `{f['task']}`")
    elif (f := fields_after(line, "index book=")) is not None:
        if f.get("status") == "COMPLETED":
            return Event(f["node"], INDEX, f"book {f['book']}, task `{f['task']}`")
    elif (f := fields_after(line, "request id=")) is not None:
        if f.get("path") == SEARCH_PATH and f.get("status") == "200":
            return Event(f["node"], SEARCH, f"request `{f['id']}`")
    elif (f := fields_after(line, "publish version=")) is not None:
        return Event(f["node"], "publish", f"v{f['version']} (token {f['token']})")
    elif (f := fields_after(line, "coordinator: elected token=")) is not None:
        token = f["token"]
        return Event(token.rsplit("@", 1)[-1], "coordinator", f"`{token}`")
    return None


def log_files(paths: Iterable[Path]) -> Iterator[Path]:
    """The files given, and every *.log under the folders given, in a stable order."""
    for path in paths:
        if path.is_dir():
            yield from sorted(p for p in path.rglob("*.log") if p.is_file())
        else:
            yield path


def collect(lines: Iterable[str]) -> dict[str, Node]:
    nodes: dict[str, Node] = {}
    for line in lines:
        event = parse(line)
        if event is None:
            continue
        node = nodes.setdefault(event.node, Node(event.node))
        if event.kind in REQUIRED:
            node.tasks[event.kind].add(event.proof)
        elif event.kind == "publish":
            node.versions.append(event.proof)
        else:
            node.leaderships.append(event.proof)
    return nodes


def cell(tasks: Tasks) -> str:
    return "—" if tasks.count == 0 else f"{tasks.count} · {tasks.example}"


def listed(items: list[str], limit: int = 3) -> str:
    if not items:
        return "—"
    shown = ", ".join(items[:limit])
    return shown if len(items) <= limit else f"{shown} … ({len(items)} in all)"


def render(nodes: dict[str, Node], run_id: str, sources: int) -> str:
    complete = [n for n in nodes.values() if not n.missing()]
    out = [
        "# Node × task matrix",
        "",
        f"Run `{run_id}`. Built by `evidence/build-matrix.py` from {sources} log file(s).",
        "",
        "Each cell gives how many tasks of that kind the node finished, and the first one: look its ID up",
        "in that node's log. Ingest and index count `COMPLETED` books; search counts answers 200 to",
        "`/search`.",
        "",
        "| Node | Ingest | Index | Search | Published | Coordinator | All three |",
        "|---|---|---|---|---|---|---|",
    ]
    for node in sorted(nodes.values(), key=lambda n: n.name):
        missing = node.missing()
        verdict = "✅" if not missing else "❌ no " + ", ".join(missing)
        out.append(f"| `{node.name}` | {cell(node.tasks[INGEST])} | {cell(node.tasks[INDEX])} | "
                   f"{cell(node.tasks[SEARCH])} | {listed(node.versions)} | {listed(node.leaderships)} | {verdict} |")
    out += ["", f"**{len(complete)} of {len(nodes)} nodes ingested, indexed and searched.**", ""]
    return "\n".join(out)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Node-by-task matrix (CF-06) from the worker logs of a run.")
    parser.add_argument("paths", nargs="+", type=Path, help="log files, or folders with *.log files")
    parser.add_argument("--run-id", default="-", help="the run the logs come from (shown in the matrix)")
    parser.add_argument("--require-all", action="store_true",
                        help="exit 1 if a node did not ingest, index and search")
    args = parser.parse_args(argv)

    files = list(log_files(args.paths))
    missing = [str(f) for f in files if not f.is_file()]
    if missing:
        parser.error("no such file: " + ", ".join(missing))

    def lines() -> Iterator[str]:
        for f in files:
            with f.open(encoding="utf-8", errors="replace") as log:
                yield from log

    nodes = collect(lines())
    sys.stdout.write(render(nodes, args.run_id, len(files)))
    incomplete = not nodes or any(n.missing() for n in nodes.values())
    return 1 if args.require_all and incomplete else 0


if __name__ == "__main__":
    sys.exit(main())
