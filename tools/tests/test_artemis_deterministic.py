import ast
import copy
import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from test_artemis_flash import WORKFLOW, runner_source

PKG = "com.aistudio.agentickeyboard.vqkymt"
FIXTURE = Path(__file__).parent / "fixtures/artemis-keyboard.json"


class DeterministicKeyboardTest(unittest.TestCase):
    def setUp(self):
        tree = ast.parse(runner_source())
        ns = {"re": __import__("re"), "pkg": PKG, "time": type("T", (), {"sleep": staticmethod(lambda _: None)})}
        names = {"bounds", "center", "keyboard_nodes", "keyboard_grid", "suggestions", "protected",
                 "editor", "field_text", "run_deterministic", "wait_for_dictionary", "poll", "ui"}
        body = [n for n in tree.body if
                (isinstance(n, ast.FunctionDef) and n.name in names) or
                (isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "LETTER_ROWS" for t in n.targets))]
        ns["ET"] = ET
        self.time = 0

        def now():
            self.time += 1
            return self.time

        ns["time"] = type("T", (), {"sleep": staticmethod(lambda _: None), "time": staticmethod(now)})
        exec(compile(ast.Module(body=body, type_ignores=[]), str(WORKFLOW), "exec"), ns)
        self.ns = ns
        self.nodes = json.loads(FIXTURE.read_text())

    def with_suggestion(self):
        nodes = copy.deepcopy(self.nodes)
        nodes.append({"package": PKG, "text": "Help", "class": "android.widget.TextView",
                      "bounds": "[344,978][410,1003]"})
        return nodes

    def test_keys_are_derived_even_when_letter_labels_are_pruned(self):
        points = self.ns["keyboard_grid"](self.nodes)["points"]
        self.assertEqual(points["t"], (324, 1214))
        self.assertEqual(points["e"], (180, 1214))
        self.assertEqual(points["h"], (432, 1318))
        self.assertEqual(points[" "], (438, 1506))
        self.assertEqual(points["⌫"], (650, 1424))

    def test_unknown_layout_fails_closed(self):
        nodes = [dict(n, text="Z") if n.get("text") == "w" else n for n in self.nodes]
        with self.assertRaises(AssertionError):
            self.ns["keyboard_grid"](nodes)
        with self.assertRaises(AssertionError):
            self.ns["keyboard_grid"]([])

    def test_suggestions_come_from_keyboard_toolbar(self):
        nodes = self.with_suggestion()
        nodes.append({"package": "com.android.settings", "text": "Help topics",
                      "bounds": "[344,978][410,1003]"})
        self.assertEqual([n["text"] for n in self.ns["suggestions"](nodes)], ["Help"])
        self.assertFalse(self.ns["protected"](nodes))
        nodes.append({"package": PKG, "text": "🔒 You take over · AI and learning are off"})
        self.assertTrue(self.ns["protected"](nodes))

    def test_readiness_requires_markers_from_current_process(self):
        files = {"files/qa-dictionary-ready": "41", "files/qa-corrections-ready": "42"}

        def adb(*args, **kwargs):
            if "pidof" in args:
                return "42"
            return files.get(args[-1], "")

        self.ns["adb"] = adb
        with self.assertRaisesRegex(AssertionError, "Timed out"):
            self.ns["wait_for_dictionary"]()
        files["files/qa-dictionary-ready"] = "42"
        self.ns["wait_for_dictionary"]()

    def simulate(self, correct=True):
        state = {"text": ""}
        points = {v: k for k, v in self.ns["keyboard_grid"](self.nodes)["points"].items()}
        suggestion_point = (377, 990)

        def tap(x, y):
            if (x, y) == suggestion_point:
                state["text"] = "Help "
                return
            key = points[(x, y)]
            if key == " ":
                if correct and state["text"].lower() == "teh":
                    state["text"] = "The "
                else:
                    state["text"] += " "
            elif key == "⌫":
                state["text"] = state["text"][:-1] if state["text"] != "The " else "Teh "
            else:
                state["text"] += key

        def ui():
            nodes = self.with_suggestion() if state["text"] == "hel" else copy.deepcopy(self.nodes)
            nodes.append({"package": "com.google.android.settings.intelligence",
                          "class": "android.widget.EditText", "text": state["text"]})
            return nodes

        def wait_text(expected, timeout=10):
            self.assertEqual(state["text"].lower(), expected.lower())

        self.ns.update(ui=ui, tap=tap, tap_node=lambda n: tap(*self.ns["center"](n)),
                       wait_text=wait_text, wait_for_dictionary=lambda: None)
        self.ns["type_keys"] = lambda text: [tap(*self.ns["keyboard_grid"](ui())["points"][ch]) for ch in text]
        return state

    def test_all_deterministic_scenarios(self):
        for name in ("keyboard-2-type-text", "keyboard-3-autocorrect",
                     "keyboard-4-undo", "keyboard-5-suggestions"):
            with self.subTest(name=name):
                self.simulate()
                self.assertTrue(self.ns["run_deterministic"](name))

    def test_uncorrected_word_fails(self):
        self.simulate(correct=False)
        with self.assertRaises(AssertionError):
            self.ns["run_deterministic"]("keyboard-3-autocorrect")

    def test_multiwindow_xml(self):
        xml = '<displays><display><window><hierarchy><node text="Space" package="' + PKG + '"/></hierarchy></window></display></displays>'
        self.ns["adb"] = lambda *args, **kwargs: xml if args[0] == "exec-out" else ""
        self.assertEqual(self.ns["ui"](), [{"text": "Space", "package": PKG}])


if __name__ == "__main__":
    unittest.main()
