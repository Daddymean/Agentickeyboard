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
        out="INSTRUMENTATION_RESULT: qa_stage=ime_ready\nINSTRUMENTATION_RESULT: qa_failure=AssertionError\nINSTRUMENTATION_RESULT: qa_detail=ime_window_missing\nINSTRUMENTATION_CODE: 0\n"
        with self.assertRaisesRegex(q.GateError,'stage=ime_ready type=AssertionError detail=ime_window_missing'):
            q.parse_instrumentation(out)
        with self.assertRaisesRegex(q.GateError,'detail=unknown'):
            q.parse_instrumentation(out.replace("ime_window_missing","private editor content"))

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
