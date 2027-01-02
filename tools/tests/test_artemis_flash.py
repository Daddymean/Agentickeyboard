import ast
import contextlib
import io
import json
import os
import re
import sqlite3
import tempfile
import textwrap
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1] if HERE.parent.name == "tools" else HERE.parents[0]
WORKFLOW = ROOT / ".github/workflows/artemis-ui-tests.yml"


def runner_source():
    s = WORKFLOW.read_text()
    body = s.split("<<'RUNNER_EOF'\n", 1)[1].split("\n          RUNNER_EOF", 1)[0]
    return textwrap.dedent(body)


class FlashVerdictTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.out = Path(self.tmp.name)
        self.log = self.out / "artemis.log"
        self.tree = ast.parse(runner_source())
        self.ns = {
            "json": json, "os": os, "re": re, "sqlite3": sqlite3, "Path": Path,
            "out": self.out, "tasks": [{"id": "task"}],
            "adb": lambda *a, **k: "test.package/ime", "usage": lambda: {},
        }
        selected = [n for n in self.tree.body if isinstance(n, ast.FunctionDef)
                    and n.name in ("flash_final_report", "summarize")]
        exec(compile(ast.Module(body=selected, type_ignores=[]), str(WORKFLOW), "exec"), self.ns)

    def report(self, status, explanation):
        args = {"status": status, "explanation": explanation}
        self.log.write_text("goal: VERDICT: PASS - prompt\nℹ Executing Flash tool: report_task_status(" + repr(args) + ")\n")
        return self.ns["flash_final_report"](self.log)

    def test_explicit_reports(self):
        for status, explanation in [
            ("completed", "VERDICT: PASS - The user's screen works."),
            ("failed", "VERDICT: FAIL - No response."),
            ("completed", "VERDICT: SKIP - Gemini Nano is unavailable."),
        ]:
            self.assertEqual(self.report(status, explanation), explanation)

    def test_missing_and_conflicting_reports(self):
        self.log.write_text("VERDICT: PASS - prompt only\n✅ Automation 'task' is success ✅\n")
        self.assertEqual(self.ns["flash_final_report"](self.log), "")
        self.assertEqual(self.report("completed", "Finished without a verdict."), "")
        self.assertTrue(self.report("failed", "VERDICT: PASS - inconsistent").startswith("VERDICT: FAIL"))
        self.assertTrue(self.report("failed", "Could not finish.").startswith("VERDICT: FAIL"))
        with self.log.open("a") as f:
            f.write("ℹ Executing Flash tool: report_task_status({'broken': )\n")
        self.assertEqual(self.ns["flash_final_report"](self.log), "")

    def test_multiline_and_ansi(self):
        self.assertEqual(self.report("completed", "Observed.\nVERDICT: FAIL - wrong screen"),
                         "VERDICT: FAIL - wrong screen")
        content = self.log.read_text().splitlines()[-1]
        self.log.write_text("\x1b[32m" + content + "\x1b[0m\n")
        self.assertEqual(self.ns["flash_final_report"](self.log), "VERDICT: FAIL - wrong screen")

    def test_runner_and_summary(self):
        fn = next(n for n in self.tree.body if isinstance(n, ast.FunctionDef) and n.name == "run_tasks")
        loop = next(n for n in ast.walk(fn) if isinstance(n, ast.For))
        start = next(i for i, n in enumerate(loop.body)
                     if isinstance(n, ast.Assign) and ast.unparse(n.targets[0]) == "text")
        end = next(i for i, n in enumerate(loop.body)
                   if isinstance(n, ast.Expr) and ast.unparse(n).startswith("results.append"))
        block = compile(ast.Module(body=loop.body[start:end], type_ignores=[]), str(WORKFLOW), "exec")
        cases = [
            ("", "completed", "VERDICT: PASS - works", "flash", 0, "PASS"),
            ("", "failed", "VERDICT: FAIL - broken", "flash", 0, "FAIL"),
            ("", "completed", "No verdict", "flash", 0, "MISSING"),
            ("", "completed", "VERDICT: PASS - works", "flash", 124, "FAIL"),
            ("VERDICT: FAIL - verified failure", "completed", "VERDICT: PASS - works", "flash", 0, "FAIL"),
            ("VERDICT: PASS - works", "failed", "VERDICT: FAIL - broken", "flash", 0, "FAIL"),
            ("VERDICT: PASS - works", "completed", "VERDICT: PASS - works", "pro", 0, "PASS"),
            ("", "completed", "VERDICT: PASS - works", "pro", 0, "MISSING"),
        ]
        d = self.out / "task"
        d.mkdir()
        for final_text, status, explanation, profile, rc, expected in cases:
            with self.subTest(final=final_text, explanation=explanation, profile=profile, rc=rc):
                self.report(status, explanation)
                final = d / "final-output.txt"
                final.write_text(final_text)
                ns = dict(self.ns)
                ns.update(final=final, log=self.log, t={}, name="task", pkg="test.package", rc=rc)
                with patch.dict(os.environ, {"ARTEMIS_PROFILE": profile, "KEYBOARD_TEST": "0"}):
                    exec(block, ns)
                self.assertEqual(ns["verdict"], expected)
                (self.out / "results.json").write_text(json.dumps([
                    {"id": "task", "verdict": ns["verdict"], "detail": ns["detail"], "seconds": 1}]))
                with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": "", "GEMINI_API_KEY": ""}), \
                        contextlib.redirect_stdout(io.StringIO()):
                    result = self.ns["summarize"]()
                self.assertIn("| task | " + expected + " |", (self.out / "summary.md").read_text())
                self.assertEqual(result, 0 if expected == "PASS" else 1)


if __name__ == "__main__":
    unittest.main()
