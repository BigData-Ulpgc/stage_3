#!/usr/bin/env python3
"""The books of the indexing and freshness benchmarks (DR-10), the same on every machine.

    benchmarks/indexing/cluster/make_corpus.py --out ~/dr10 --books 300 --batches 30 --singles 60

Run it, with the same arguments, on every machine with the role ingest (they read the books) and on
the machine that runs run_indexing.py (it reads corpus.json). It writes:

    <out>/base/       N synthetic books (scripts/dataset/generate_dataset.py, seed 42)
    <out>/books/      the folder for BOOK_SOURCE_DIR: every batch and every single, as hard links
    <out>/corpus.json the batches, the singles, the postings of each book and a digest to compare

A run can only index books the cluster does not know, and nothing empties the cluster between two
runs. So every batch is the SAME N texts under new ids: batch b is ids 2000000 + (b-1)*N + 1 ...
2000000 + b*N. Every run then does exactly the same work, and two runs differ only in what is
measured. The singles (freshness of one book) are the book of median postings, under ids 1900001...
The "[eBook #n]" line keeps the id of the base book: the worker takes the id from the task, and
MetadataParser drops that note.

The postings of a book are its distinct terms, counted with the indexer's own code (CountTerms.java),
so this needs the worker jar: mvn -B -DskipTests package.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
JAR = ROOT / "apps/worker/target/worker.jar"
BATCH_BASE = 2_000_000
SINGLE_BASE = 1_900_000
MAX_ID = 999_999_999


def fail(message):
    sys.exit(f"error: {message}")


def base_books(folder):
    return sorted(int(p.name[2:-4]) for p in folder.glob("pg*.txt") if p.name[2:-4].isdigit())


def generate(base, count, seed):
    if base_books(base) and len(base_books(base)) >= count:
        return
    subprocess.run([sys.executable, str(ROOT / "scripts/dataset/generate_dataset.py"), "--count", str(count),
                    "--seed", str(seed), "--out", str(base)], check=True)


def digest(folder, ids):
    h = hashlib.sha256()
    for book in ids:
        h.update(f"{book}\n".encode())
        h.update((folder / f"pg{book}.txt").read_bytes())
    return h.hexdigest()


def count_terms(folder):
    if not JAR.exists():
        fail(f"there is no {JAR}: run  mvn -B -DskipTests package")
    java = os.environ.get("JAVA", "java")
    out = subprocess.run([java, "-cp", str(JAR), str(Path(__file__).with_name("CountTerms.java")), str(folder)],
                         check=True, capture_output=True, text=True).stdout
    terms = {}
    for line in out.splitlines():
        book, count, chars = line.split("\t")
        terms[int(book)] = (int(count), int(chars))
    return terms


def link(source, target):
    if target.exists():
        if os.path.samefile(source, target):
            return
        target.unlink()
    try:
        os.link(source, target)
    except OSError:                       # another file system
        shutil.copyfile(source, target)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--books", type=int, default=300, help="books per batch, default 300")
    p.add_argument("--batches", type=int, default=30, help="default 30: 4 configurations x 3 repetitions x 2 "
                   "designs, and some to spare")
    p.add_argument("--singles", type=int, default=60, help="one-book updates for freshness, default 60")
    p.add_argument("--source", type=Path, help="a folder of pg<id>.txt to use instead of synthetic books")
    p.add_argument("--seed", type=int, default=42)
    a = p.parse_args()
    if a.books < 1 or a.batches < 1 or a.singles < 0:
        fail("--books and --batches must be at least 1")
    if BATCH_BASE + a.batches * a.books > MAX_ID or a.singles >= BATCH_BASE - SINGLE_BASE:
        fail("too many books for the id ranges")

    base = a.source or a.out / "base"
    if not a.source:
        generate(base, a.books, a.seed)
    ids = base_books(base)[:a.books]
    if len(ids) < a.books:
        fail(f"{base} has {len(ids)} books, not {a.books}")
    print(f"counting the postings of {len(ids)} books with the indexer's code...", flush=True)
    terms = count_terms(base)
    rejected = [b for b in ids if terms[b][0] <= 0]
    if rejected:
        fail(f"the indexer would reject these books (no START/END marker, or no terms): {rejected[:10]}")
    median = sorted(ids, key=lambda b: (terms[b][0], b))[len(ids) // 2]

    books = a.out / "books"
    books.mkdir(parents=True, exist_ok=True)
    batches = []
    for b in range(1, a.batches + 1):
        first = BATCH_BASE + (b - 1) * a.books + 1
        for i, book in enumerate(ids):
            link(base / f"pg{book}.txt", books / f"pg{first + i}.txt")
        batches.append([first, first + a.books - 1])
    singles = [SINGLE_BASE + s for s in range(1, a.singles + 1)]
    for single in singles:
        link(base / f"pg{median}.txt", books / f"pg{single}.txt")

    corpus = {
        "base": {"folder": str(base), "ids": ids, "digest": digest(base, ids), "synthetic_seed": None if a.source
                 else a.seed},
        "books_per_batch": a.books,
        "batches": batches,
        "batch_clone_of": "batch book first+i is base book ids[i]",
        "postings_per_batch": sum(terms[b][0] for b in ids),
        "body_chars_per_batch": sum(terms[b][1] for b in ids),
        "postings": {str(b): terms[b][0] for b in ids},
        "singles": singles,
        "single_clone_of": median,
        "postings_per_single": terms[median][0],
    }
    (a.out / "corpus.json").write_text(json.dumps(corpus, indent=1) + "\n", encoding="utf-8")
    print(f"{a.batches} batches of {a.books} books ({corpus['postings_per_batch']:,} postings each) and "
          f"{len(singles)} singles ({corpus['postings_per_single']:,} postings) in {books}")
    print(f"digest {corpus['base']['digest'][:16]}: it must be the same on every machine")
    print(f"ingest workers:  BOOK_SOURCE=local BOOK_SOURCE_DIR={books.resolve()} deploy/run-node.sh ...")


if __name__ == "__main__":
    main()
