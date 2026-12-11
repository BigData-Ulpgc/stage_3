"""Tests of the fault kit: python3 -m unittest discover -s experiments/faults"""
import csv
import importlib.util
import json
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent


def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


integrity = load("integrity")
add_marks = load("add_marks")

BROKEN = {"verdict": "BROKEN", "unreachable": None, "current_version": 1, "current_books": 40,
          "problems": [{"kind": "LOST", "count": 40}]}
UNREACHABLE = {"verdict": "UNREACHABLE", "unreachable": "coordination (Hazelcast)", "current_version": None,
               "problems": []}


class Worker(BaseHTTPRequestHandler):
    """Answers /ops/integrity with the report and status the test sets."""
    answer = (200, {"verdict": "OK", "current_version": 1, "current_books": 40, "problems": []})
    asked = []

    def do_GET(self):
        Worker.asked.append(self.path)
        status, body = Worker.answer
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(body).encode())

    def log_message(self, *args):
        pass


class AskTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.server = HTTPServer(("127.0.0.1", 0), Worker)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.url = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def test_the_report_and_its_query(self):
        Worker.answer = (200, {"verdict": "OK", "problems": []})
        self.assertEqual((200, {"verdict": "OK", "problems": []}), integrity.ask(self.url, "1-40", 10))
        self.assertEqual("/ops/integrity?books=1-40&sample=10", Worker.asked[-1])

    def test_an_unreachable_store_is_a_503_with_its_report(self):
        Worker.answer = (503, UNREACHABLE)
        self.assertEqual((503, UNREACHABLE), integrity.ask(self.url))

    def test_a_worker_that_is_down_is_no_answer(self):
        status, report = integrity.ask("http://127.0.0.1:9")
        self.assertEqual((0, "NO_ANSWER"), (status, report["verdict"]))


class ReadingTest(unittest.TestCase):

    def entry(self, second, report):
        return {"at": f"2026-12-11T15:00:{second:02d}+00:00", "label": "during", "status": 200, **report}

    def test_a_line_shows_the_verdict_the_version_and_the_problems(self):
        self.assertEqual("15:00:05 during   BROKEN v1 (40 books) LOST=40", integrity.line(self.entry(5, BROKEN)))
        self.assertIn("UNREACHABLE [coordination (Hazelcast)]", integrity.line(self.entry(5, UNREACHABLE)))

    def test_the_summary_measures_the_time_not_ok(self):
        ok = {"verdict": "OK", "current_version": 1}
        entries = [self.entry(0, ok), self.entry(3, UNREACHABLE), self.entry(6, BROKEN), self.entry(9, ok)]
        self.assertEqual("4 checks; longest time not OK: 6 s; last: OK version 1", integrity.summary(entries))

    def test_the_summary_says_when_it_did_not_come_back(self):
        self.assertIn("still not OK", integrity.summary([self.entry(0, BROKEN)]))


class AddMarksTest(unittest.TestCase):

    def test_the_marks_of_the_injector_join_the_run_in_time_order(self):
        with tempfile.TemporaryDirectory() as tmp:
            run = Path(tmp)
            (run / "raw").mkdir()
            with open(run / "raw/marks.csv", "w", newline="") as f:
                csv.writer(f).writerows([["at", "what"], ["2026-12-11T15:00:00+00:00", "baseline"],
                                         ["2026-12-11T15:02:00+00:00", "end of load"]])
            (run / "manifest.json").write_text(json.dumps({"run_id": "r1"}))
            marks = run / "pc12.marks"
            marks.write_text("2026-12-11T15:01:00.250Z fault lab-pc12 worker kill for 30s\n"
                             "inject.sh: a message\n"
                             "2026-12-11T15:01:30.300Z restored lab-pc12 worker after kill\n")

            merged = add_marks.merge(run, add_marks.read_marks(marks))
            add_marks.merge(run, add_marks.read_marks(marks))      # twice: nothing repeated

            self.assertEqual(["baseline", "fault lab-pc12 worker kill for 30s", "restored lab-pc12 worker after kill",
                              "end of load"], [what for _, what in merged])
            with open(run / "raw/marks.csv", newline="") as f:
                self.assertEqual(4, len(list(csv.DictReader(f))))
            self.assertEqual(4, len(json.loads((run / "manifest.json").read_text())["marks"]))


if __name__ == "__main__":
    unittest.main()
