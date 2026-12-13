"""cd benchmarks/search/cluster && python3 -m unittest"""
import contextlib
import csv
import gzip
import io
import json
import tempfile
import unittest
from pathlib import Path

import analyze_watch
import compare_phases
import run_watch
import runs


def row(t, outcome="ok", ms=1.0):
    return {"t": t, "outcome": outcome, "ms": ms, "backend": "pc1"}


class Metrics(unittest.TestCase):
    def test_percentiles_are_nearest_rank(self):
        values = list(range(1, 101))
        self.assertEqual([50, 95, 100], [runs.percentile(values, p) for p in (50, 95, 100)])
        self.assertEqual(7, runs.percentile([7], 95))

    def test_failures_do_not_count_as_throughput_nor_as_fast(self):
        m = {n: v for n, v, _ in runs.metrics([row(0, ms=10), row(1, "http_error", 0.1), row(2, "wrong", 0.1)], 2)}
        self.assertEqual((0.5, 10, 1, 1), (m["throughput"], m["latency_mean"], m["http_error"], m["wrong"]))

    def test_nothing_right_has_no_latency(self):
        m = {n: v for n, v, _ in runs.metrics([row(0, "timeout")], 1)}
        self.assertNotIn("latency_p95", m)
        self.assertEqual(0, m["throughput"])

    def test_the_times_of_java_are_read(self):
        self.assertEqual(123456, runs.when("2026-12-11T10:00:00.123456789Z").microsecond)
        self.assertEqual(0, runs.when("2026-12-11T10:00:00Z").utcoffset().total_seconds())


class Outages(unittest.TestCase):
    def test_from_the_first_failure_to_the_next_right_answer(self):
        rows = [row(0), row(1, "timeout"), row(2, "http_error"), row(3), row(4), row(5, "wrong")]
        first, last = analyze_watch.outages(rows)
        self.assertEqual((1, 3, 2), first[:3])
        self.assertEqual((5, None), last[:2])

    def test_phases_split_by_the_time_of_sending(self):
        p = analyze_watch.phases([row(t) for t in range(10)], [(0, "baseline"), (4, "fault"), (7, "restored")])
        self.assertEqual([4, 3, 3], [len(x[3]) for x in p])


class MarksFile(unittest.TestCase):
    def test_the_marks_of_an_earlier_run_do_not_count(self):
        with tempfile.TemporaryDirectory() as d:
            marks = Path(d) / "marks.txt"
            marks.write_text("2026-12-11T10:00:00Z fault b1\n")
            follower = run_watch.Follower(marks)
            self.assertEqual([], follower.new())
            with marks.open("a") as f:
                f.write("2026-12-11T11:00:00Z fault b2\n")
            self.assertEqual(["2026-12-11T11:00:00Z fault b2"], follower.new())
            self.assertEqual([], follower.new())

    def test_the_file_may_appear_later_or_not_be_given(self):
        with tempfile.TemporaryDirectory() as d:
            follower = run_watch.Follower(Path(d) / "marks.txt")
            (Path(d) / "marks.txt").write_text("fault b1\n")
            self.assertEqual(["fault b1"], follower.new())
        self.assertEqual([], run_watch.Follower(None).new())


class AWholeRun(unittest.TestCase):
    def test_summary(self):
        with tempfile.TemporaryDirectory() as d:
            raw = Path(d) / "raw"
            raw.mkdir()
            (Path(d) / "manifest.json").write_text(json.dumps(dict(
                run_id="x", experiment="fault", design="A", repetition=1, instances=["a", "b"])))
            (raw / "marks.csv").write_text("at,what\n2026-12-11T10:00:00+00:00,baseline\n2026-12-11T10:00:05+00:00,fault b\n")
            with gzip.open(raw / "requests.csv.gz", "wt") as f:
                f.write("sent_at,client,query,outcome,status,backend,version,digest,latency_ms\n")
                for s in range(10):
                    bad = s in (5, 6)
                    f.write(f"2026-12-11T10:00:0{s}Z,0,whale,{'timeout,,,,' if bad else 'ok,200,a,1,d'},5.0\n")
                f.write("2026-12-11T10:00:1")        # a line cut by a kill
            with contextlib.redirect_stdout(io.StringIO()):
                analyze_watch.analyze(d)
            summary = (Path(d) / "summary.md").read_text()
            self.assertIn("10 requests, 2 without a right answer. 1 interruptions, 2.00 s in all.", summary)
            self.assertIn("| fault b |", summary)
            with open(Path(d) / "results.csv") as f:
                found = {(x["scope"], x["metric"]): x["value"] for x in csv.DictReader(f)}
            self.assertEqual("2", found["fault b", "timeout"])
            self.assertEqual("5", found["baseline", "ok"])


class Phases(unittest.TestCase):
    def test_each_run_is_compared_with_its_own_baseline(self):
        with tempfile.TemporaryDirectory() as d:
            for run, base, indexing in (("r1", 10, 20), ("r2", 100, 110)):
                folder = Path(d) / run
                folder.mkdir()
                runs.save(folder, {}, [dict(experiment="interference-a", design="A", scope=s, run_id=run,
                                            metric="latency_p95", value=v) for s, v in (("baseline", base), ("indexing", indexing))])
            lines, sources = compare_phases.table(d, "interference")
        self.assertEqual(["r1", "r2"], sources)
        self.assertIn("55.0 ± 63.6 %", lines[-1])


if __name__ == "__main__":
    unittest.main()
