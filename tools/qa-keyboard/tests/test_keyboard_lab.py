import sys
from pathlib import Path
import unittest
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import keyboard_lab as q

class Gates(unittest.TestCase):
    def test_exact_device(self):
        q.require_devices("List of devices attached\nemulator-5554\tdevice\n")
        for bad in ["", "List of devices attached\nemulator-5554 offline", "List of devices attached\nemulator-5554 device\nphone device"]:
            with self.assertRaises(q.GateError): q.require_devices(bad)
    def test_packages(self):
        q.require_packages("",set())
        q.require_packages("package:"+q.KEYBOARD+"\npackage:"+q.FIXTURE,{q.KEYBOARD,q.FIXTURE})
        for bad in ["package:"+q.KEYBOARD, "package:"+q.KEYBOARD+"\npackage:other"]:
            with self.assertRaises(q.GateError): q.require_packages(bad,{q.KEYBOARD,q.FIXTURE})
    def test_install_result(self):
        for good in ["Success", "Performing Streamed Install\nSuccess", "Performing Push Install\nSuccess"]: q.require_install(good)
        for bad in ["Failure", "Success\nFailure", "not Success"]:
            with self.assertRaises(q.GateError): q.require_install(bad)
    def test_install_is_nonincremental_and_diagnostics_bounded(self):
        lab=q.Lab('/unused')
        with patch.object(q,'sha',return_value='a'*64), patch.object(lab,'device',side_effect=['Performing Streamed Install\nSuccess','package:/data/app/example/base.apk','a'*64+' /data/app/example/base.apk']) as call:
            lab.install(Path('/tmp/fixture.apk'),q.FIXTURE,'a'*64)
        self.assertEqual(call.call_args_list[0].args,('install','--no-incremental','/tmp/fixture.apk'))
        with self.assertRaisesRegex(q.GateError,'incremental,other,success'):
            q.require_install('Performing Incremental Install\nprivate path output\nSuccess')

    def test_prepare_soft_ime_only_with_selected_identity(self):
        lab=q.Lab('/unused')
        with patch.object(lab,'device',side_effect=[q.IME,'enabled','selected',q.IME,'','1']) as call:
            lab.choose_ime()
        self.assertIn(('shell','settings','put','secure','show_ime_with_hard_keyboard','1'),[c.args for c in call.call_args_list])
        with patch.object(lab,'device',side_effect=[q.IME,'enabled','selected',q.IME,'','0']):
            with self.assertRaises(q.GateError): lab.choose_ime()
        with patch.object(lab,'device',side_effect=[q.IME,'enabled','selected','other']) as call:
            with self.assertRaises(q.GateError): lab.choose_ime()
            self.assertEqual(call.call_count,4)

    def test_fixture_start_failure_reports_only_fixed_detail(self):
        for allowed in ("ime_window_missing","ime_root_missing","ime_tree_empty","key_text_unclickable","key_desc_only","key_not_accessible","key_ambiguous"):
            out=f"INSTRUMENTATION_RESULT: qa_stage=ime_ready\nINSTRUMENTATION_RESULT: qa_failure=AssertionError\nINSTRUMENTATION_RESULT: qa_detail={allowed}\nINSTRUMENTATION_CODE: 0\n"
            with self.assertRaisesRegex(q.GateError,f"stage=ime_ready type=AssertionError detail={allowed}"):
                q.parse_instrumentation(out)
        leaked="INSTRUMENTATION_RESULT: qa_stage=ime_ready\nINSTRUMENTATION_RESULT: qa_failure=AssertionError\nINSTRUMENTATION_RESULT: qa_detail=private editor content\nINSTRUMENTATION_CODE: 0\n"
        with self.assertRaisesRegex(q.GateError,'detail=unknown'):
            q.parse_instrumentation(leaked)

    def test_compose_key_tree_selector_and_structural_diagnostics(self):
        import subprocess, tempfile
        fixture_dir=Path(__file__).resolve().parents[1]/"fixture"
        key_tree=fixture_dir/"KeyTree.java"
        self.assertTrue(key_tree.is_file(),"KeyTree.java must exist in fixture/")
        harness="""package com.ghost.keyboardlab.synthetic;
import java.util.*;
public final class KeyTreeHarness {
    static final class FakeNode implements KeyTree.Node {
        boolean visible = true, enabled = true, clickable = false;
        String pkg = KeyTree.KEYBOARD, cls = "android.view.View", text = null, desc = null;
        int l = 0, t = 500, r = 320, b = 800;
        final List<FakeNode> kids = new ArrayList<>();
        FakeNode add(FakeNode c) { kids.add(c); return this; }
        public boolean visible() { return visible; }
        public boolean enabled() { return enabled; }
        public boolean clickable() { return clickable; }
        public CharSequence pkg() { return pkg; }
        public CharSequence cls() { return cls; }
        public CharSequence text() { return text; }
        public CharSequence desc() { return desc; }
        public int left() { return l; }
        public int top() { return t; }
        public int right() { return r; }
        public int bottom() { return b; }
        public int childCount() { return kids.size(); }
        public KeyTree.Node child(int i) { return kids.get(i); }
    }
    static FakeNode composeKey(String label, int l, int t, int r, int b) {
        FakeNode box = new FakeNode();
        box.clickable = true; box.cls = "android.widget.Button";
        box.l = l; box.t = t; box.r = r; box.b = b;
        FakeNode txt = new FakeNode();
        txt.cls = "android.widget.TextView"; txt.text = label;
        txt.l = l + 6; txt.t = t + 10; txt.r = r - 6; txt.b = b - 10;
        return box.add(txt);
    }
    static FakeNode suggestionChip(String label, int l, int t, int r, int b) {
        FakeNode chip = new FakeNode();
        chip.clickable = true; chip.cls = "android.view.View";
        chip.l = l; chip.t = t; chip.r = r; chip.b = b;
        FakeNode txt = new FakeNode();
        txt.cls = "android.widget.TextView"; txt.text = label;
        return chip.add(txt);
    }
    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
    public static void main(String[] args) {
        // 1. Compose KeyButton: clickable Button parent + unclickable child Text -> parent bounds.
        FakeNode root = new FakeNode();
        root.add(composeKey("e", 64, 600, 92, 644));
        root.add(composeKey("Space", 110, 700, 210, 744));
        root.add(composeKey("\\u232b", 280, 650, 318, 694));
        KeyTree.Lookup gotE = KeyTree.find(Collections.singletonList(root), "e");
        check(gotE.hits.size() == 1, "expected 1 hit for e, got " + gotE.hits.size());
        KeyTree.Bounds be = gotE.hits.get(0);
        check(be.left == 64 && be.top == 600 && be.right == 92 && be.bottom == 644, "expected parent bounds");
        check(be.centerX() == 78.0f && be.centerY() == 622.0f, "unexpected center");
        check("unknown".equals(gotE.detail(1, 1, true)), "expected unknown detail on success");
        check("editor_focus_missing".equals(gotE.detail(1, 1, false)), "expected editor_focus_missing");

        // 2. Predictive suggestion chip ("android.view.View") with same text "a" must not collide.
        FakeNode withChip = new FakeNode();
        withChip.add(suggestionChip("a", 120, 520, 156, 548));
        withChip.add(composeKey("a", 18, 650, 46, 694));
        KeyTree.Lookup gotA = KeyTree.find(Collections.singletonList(withChip), "a");
        check(gotA.hits.size() == 1, "chip caused ambiguity: " + gotA.hits.size());
        check(gotA.hits.get(0).left == 18 && gotA.hits.get(0).top == 650, "picked chip instead of key");

        // 3. Direct-text Button remains supported without double counting.
        FakeNode directRoot = new FakeNode();
        FakeNode directBtn = new FakeNode();
        directBtn.clickable = true; directBtn.cls = "android.widget.Button"; directBtn.text = "Space";
        directBtn.l = 110; directBtn.t = 700; directBtn.r = 210; directBtn.b = 744;
        directRoot.add(directBtn);
        KeyTree.Lookup gotDirect = KeyTree.find(Collections.singletonList(directRoot), "Space");
        check(gotDirect.hits.size() == 1, "direct button mismatch");

        // 4. Multi-child Button, wrong package, and invalid bounds are rejected.
        FakeNode rejected = new FakeNode();
        FakeNode multi = composeKey("e", 10, 600, 40, 644);
        FakeNode icon = new FakeNode(); icon.text = "*"; multi.add(icon);
        rejected.add(multi);
        FakeNode otherPkg = composeKey("e", 50, 600, 80, 644);
        otherPkg.pkg = "com.other.ime"; otherPkg.kids.get(0).pkg = "com.other.ime";
        rejected.add(otherPkg);
        FakeNode offscreen = composeKey("e", 64, 600, 4097, 644);
        rejected.add(offscreen);
        KeyTree.Lookup gotRej = KeyTree.find(Collections.singletonList(rejected), "e");
        check(gotRej.hits.isEmpty(), "invalid candidates must not match");

        // 5. Allowlisted structural diagnostics distinguish failure modes.
        FakeNode emptyDecor = new FakeNode();
        emptyDecor.pkg = "android";
        check("ime_tree_empty".equals(KeyTree.find(Collections.singletonList(emptyDecor), "e").detail(1, 1, true)), "expected ime_tree_empty");
        check("key_text_unclickable".equals(KeyTree.find(Collections.singletonList(withChip), "a").detail(1, 1, true)) == false, "a matched key");
        FakeNode chipOnly = new FakeNode().add(suggestionChip("e", 120, 520, 156, 548));
        check("key_text_unclickable".equals(KeyTree.find(Collections.singletonList(chipOnly), "e").detail(1, 1, true)), "expected key_text_unclickable");
        FakeNode descOnly = new FakeNode();
        FakeNode iconBtn = new FakeNode();
        iconBtn.clickable = true; iconBtn.cls = "android.widget.Button"; iconBtn.desc = "e";
        descOnly.add(iconBtn);
        check("key_desc_only".equals(KeyTree.find(Collections.singletonList(descOnly), "e").detail(1, 1, true)), "expected key_desc_only");
        check("key_not_accessible".equals(KeyTree.find(Collections.singletonList(root), "z").detail(1, 1, true)), "expected key_not_accessible");
        FakeNode dup = new FakeNode().add(composeKey("e", 10, 600, 38, 644)).add(composeKey("e", 64, 600, 92, 644));
        check("key_ambiguous".equals(KeyTree.find(Collections.singletonList(dup), "e").detail(1, 1, true)), "expected key_ambiguous");
    }
}
"""
        with tempfile.TemporaryDirectory() as tmp:
            t=Path(tmp); src=t/"KeyTreeHarness.java"; src.write_text(harness)
            subprocess.run(["javac","-Xlint:-options","-source","8","-target","8","-d",str(t),str(key_tree),str(src)],check=True)
            subprocess.run(["java","-cp",str(t),"com.ghost.keyboardlab.synthetic.KeyTreeHarness"],check=True)

    def test_receipt_fail_closed(self):
        exact="INSTRUMENTATION_RESULT: qa_stage=complete\nINSTRUMENTATION_RESULT: qa_assertions="+",".join(q.ASSERTIONS)+"\nINSTRUMENTATION_CODE: -1\n"
        self.assertEqual(q.parse_instrumentation(exact),list(q.ASSERTIONS))
        for bad in [exact.replace("backspace_undo",""),exact.replace("-1","0"),exact.replace("complete","undo"),exact+"INSTRUMENTATION_RESULT: qa_failure=AssertionError\n", exact+exact]:
            with self.assertRaises(q.GateError): q.parse_instrumentation(bad)
    def test_loopback(self):
        q.require_loopback(["lo"],"Iface Destination Gateway Flags\n")
        with self.assertRaises(q.GateError): q.require_loopback(["lo","eth0"],"Iface Destination Gateway Flags\n")
    def test_manifest(self):
        m={"schema_version":1,"repository":"Daddymean/Agentickeyboard","commit":q.REVISION,"built_sha":q.REVISION,"head_sha":q.REVISION,"event":"push","run_url":q.URL,"variant":"debug","apk":"app-debug.apk","sha256":q.APK_SHA,"bytes":q.APK_SIZE}
        q.require_manifest(m)
        for bad in [dict(m,built_sha="bad"),dict(m,sha256="bad"),dict(m,bytes=1),dict(m,variant="release")]:
            with self.assertRaises(q.GateError): q.require_manifest(bad)
