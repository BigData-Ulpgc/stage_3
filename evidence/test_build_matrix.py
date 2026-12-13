"""Tests of build-matrix.py:  python3 -m unittest discover -s evidence"""

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("build_matrix", Path(__file__).with_name("build-matrix.py"))
matrix = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = matrix  # dataclasses look the module up
SPEC.loader.exec_module(matrix)

# The lines as the worker writes them (slf4j-simple prefix included).
INGESTED = ("[ingest-0] INFO es.ulpgc.bigdata.adapters.inqueue.IngestionLoop - transition stage=INGESTION "
            "book=1342 task=6f1c node=lab-pc07 attempt=1 status=COMPLETED error=-")
INGEST_FAILED = ("[ingest-1] WARN es.ulpgc.bigdata.adapters.inqueue.IngestionLoop - transition stage=INGESTION "
                 "book=9 task=aa01 node=lab-pc07 attempt=1 status=FAILED error=INVALID_BOOK")
INDEXED = ("[indexer-0] INFO es.ulpgc.bigdata.worker.index.IndexRole - index book=1342 task=b7e2 node=lab-pc08 "
           "attempt=1 status=COMPLETED")
SEARCHED = ("[worker-http-31] INFO es.ulpgc.bigdata.adapters.http.WorkerHttpServer - request id=run-A-000042 "
            "node=lab-pc09 method=GET path=/search status=200 version=7 ms=3")
BOOK_SHOWN = ("[worker-http-32] INFO es.ulpgc.bigdata.adapters.http.WorkerHttpServer - request id=r2 "
              "node=lab-pc09 method=GET path=/books/1342 status=200 version=7 ms=1")
SEARCH_FAILED = ("[worker-http-33] INFO es.ulpgc.bigdata.adapters.http.WorkerHttpServer - request id=r3 "
                 "node=lab-pc09 method=GET path=/search status=503 version=- ms=1")
FILTERS_SHOWN = ("[worker-http-34] INFO es.ulpgc.bigdata.adapters.http.WorkerHttpServer - request id=r4 "
                 "node=lab-pc09 method=GET path=/search/filters status=200 version=7 ms=1")
PUBLISHED = ("[publisher] INFO es.ulpgc.bigdata.worker.index.IndexRole - publish version=7 books=120 new=20 "
             "digest=sha256:ab token=3 node=lab-pc08")
ELECTED = ("[coordinator] INFO es.ulpgc.bigdata.worker.coordinator.CoordinatorRole - coordinator: elected "
           "token=COORDINATOR#2@lab-pc07 seeded=500")


def line(kind, node, n):
    return {
        "ingest": f"transition stage=INGESTION book={n} task=i{n} node={node} attempt=1 status=COMPLETED error=-",
        "index": f"index book={n} task=x{n} node={node} attempt=1 status=COMPLETED",
        "search": f"request id=q{n} node={node} method=GET path=/search status=200 version=1 ms=2",
    }[kind]


class ParseTest(unittest.TestCase):

    def test_each_finished_task_gives_its_node_and_its_id(self):
        self.assertEqual(matrix.Event("lab-pc07", "ingest", "book 1342, task `6f1c`"), matrix.parse(INGESTED))
        self.assertEqual(matrix.Event("lab-pc08", "index", "book 1342, task `b7e2`"), matrix.parse(INDEXED))
        self.assertEqual(matrix.Event("lab-pc09", "search", "request `run-A-000042`"), matrix.parse(SEARCHED))
        self.assertEqual(matrix.Event("lab-pc08", "publish", "v7 (token 3)"), matrix.parse(PUBLISHED))
        self.assertEqual(matrix.Event("lab-pc07", "coordinator", "`COORDINATOR#2@lab-pc07`"), matrix.parse(ELECTED))

    def test_what_is_not_a_finished_task_is_ignored(self):
        for other in (INGEST_FAILED, BOOK_SHOWN, SEARCH_FAILED, FILTERS_SHOWN, "",
                      "worker node_id=lab-pc07 roles=ingest"):
            self.assertIsNone(matrix.parse(other), other)


class MatrixTest(unittest.TestCase):

    def test_a_node_that_did_the_three_tasks_is_complete(self):
        lines = [line(kind, "lab-pc07", n) for n in range(3) for kind in ("ingest", "index", "search")]
        nodes = matrix.collect(lines)
        self.assertEqual([], nodes["lab-pc07"].missing())
        self.assertEqual(3, nodes["lab-pc07"].tasks["search"].count)
        self.assertEqual("request `q0`", nodes["lab-pc07"].tasks["search"].example)

    def test_the_matrix_marks_the_node_that_missed_a_task(self):
        nodes = matrix.collect([INGESTED, INDEXED, SEARCHED, PUBLISHED, ELECTED,
                                line("index", "lab-pc07", 5), line("search", "lab-pc07", 6)])
        text = matrix.render(nodes, "run-A-000042", 3)

        self.assertIn("Run `run-A-000042`. Built by `evidence/build-matrix.py` from 3 log file(s).", text)
        self.assertIn("| `lab-pc07` | 1 · book 1342, task `6f1c` | 1 · book 5, task `x5` | 1 · request `q6` | — | "
                      "`COORDINATOR#2@lab-pc07` | ✅ |", text)
        self.assertIn("| `lab-pc08` | — | 1 · book 1342, task `b7e2` | — | v7 (token 3) | — | ❌ no ingest, search |",
                      text)
        self.assertIn("**1 of 3 nodes ingested, indexed and searched.**", text)

    def test_long_lists_are_cut(self):
        self.assertEqual("a, b, c … (5 in all)", matrix.listed(list("abcde")))


class MainTest(unittest.TestCase):

    def run_main(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = matrix.main(list(args))
        return code, out.getvalue()

    def test_it_reads_every_log_of_a_folder_and_require_all_fails_on_an_incomplete_node(self):
        with tempfile.TemporaryDirectory() as tmp:
            logs = Path(tmp, "logs")
            logs.mkdir()
            Path(logs, "lab-pc07.log").write_text("\n".join([INGESTED, INDEXED]), encoding="utf-8")
            Path(logs, "lab-pc09.log").write_text(SEARCHED + "\n", encoding="utf-8")
            Path(logs, "notes.txt").write_text(line("search", "lab-pc99", 1), encoding="utf-8")

            code, text = self.run_main("--run-id", "r1", str(logs))
            self.assertEqual(0, code)
            self.assertIn("from 2 log file(s)", text)
            self.assertNotIn("lab-pc99", text, "only *.log files are read")

            code, _ = self.run_main("--require-all", str(logs))
            self.assertEqual(1, code)

    def test_require_all_passes_when_every_node_did_everything(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp, "all.log")
            log.write_text("\n".join(line(k, node, 1) for node in ("a", "b") for k in ("ingest", "index", "search")),
                           encoding="utf-8")
            code, text = self.run_main("--require-all", str(log))
        self.assertEqual(0, code)
        self.assertIn("**2 of 2 nodes ingested, indexed and searched.**", text)


if __name__ == "__main__":
    unittest.main()
