#!/usr/bin/env python3
"""Deterministic Android IME baseline, independent of ARTEMIS agent or model."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import time
import zipfile

REVISION="9a5056fb5517d21227cf03635083866f69a5800d"
ARTIFACT=18001402531
URL="https://github.com/Daddymean/Agentickeyboard/actions/runs/52171571967"
ZIP_SHA="127aba35150cbd491a1a51fdf9ec3c20acd39d98bbd926c9cd10bea9e9d16b42"
APK_SHA="9b1fc91bac17499c2cb69c72a5cabd4c0df2e8ed1f5bdc1b7ef161b20ea8a257"
APK_SIZE=120415122
KEYBOARD="com.aistudio.agentickeyboard.vqkymt"
FIXTURE="com.ghost.keyboardlab.synthetic"
IME=KEYBOARD+"/io.github.daddymean.agentickeyboard.service.AgenticKeyboardService"
SERIAL="emulator-5554"
AVD="keyboard-lab"
ASSERTIONS=("editor_ready","exact_typing","not_corrected_early","space_autocorrect","not_undone_early","backspace_undo")
STAGES={"start","launch","editor_ready","ime_ready","type","before_space","space","before_undo","undo","complete"}
DETAILS={"unknown","editor_focus_missing","editor_buffer_mismatch","ime_window_missing","ime_root_missing",
         "ime_tree_empty","key_text_unclickable","key_desc_only","key_not_accessible","key_uppercase","key_ambiguous","space_corrected_without_focus","space_buffer_unchanged","space_buffer_not_corrected"}

class GateError(RuntimeError):
    pass

def require_loopback(names,routes):
    if names!=["lo"] or any(row.split()[0]!="lo" for row in routes.splitlines()[1:] if row.strip()):
        raise GateError("host is not loopback-only")

def require_devices(output):
    devices=[line.split() for line in output.splitlines() if line.strip() and not line.startswith("List of devices attached")]
    if devices!=[[SERIAL,"device"]]:
        raise GateError("expected one isolated emulator")

def require_packages(output,expected):
    rows=output.split()
    if len(rows)!=len(expected) or set(rows)!={"package:"+p for p in expected}:
        raise GateError("unexpected installed package set")

def require_install(output):
    lines=output.strip().splitlines()
    if lines not in (["Success"],["Performing Streamed Install","Success"],["Performing Push Install","Success"]):
        known={"Success":"success","Performing Streamed Install":"streamed","Performing Push Install":"push","Performing Incremental Install":"incremental"}
        # Fixed categories only: no raw paths, package-manager logs or output.
        categories=",".join(known.get(line,"failure" if line.startswith("Failure") else "other") for line in lines[:10])
        raise GateError(f"unexpected install result: count={len(lines)} categories={categories}")

def require_manifest(d):
    expected={"schema_version":1,"repository":"Daddymean/Agentickeyboard","commit":REVISION,"built_sha":REVISION,
              "head_sha":REVISION,"event":"push","run_url":URL,"variant":"debug","apk":"app-debug.apk",
              "sha256":APK_SHA,"bytes":APK_SIZE}
    if not isinstance(d,dict) or any(d.get(k)!=v for k,v in expected.items()):
        raise GateError("seed build manifest mismatch")

def sha(path):
    with path.open("rb") as f: return hashlib.file_digest(f,"sha256").hexdigest()

def extract(archive,apk):
    if sha(archive)!=ZIP_SHA: raise GateError("seed archive digest mismatch")
    with zipfile.ZipFile(archive) as z:
        if sorted(z.namelist())!=["app-debug.apk","build-manifest.json"] or z.getinfo("app-debug.apk").file_size!=APK_SIZE or z.getinfo("build-manifest.json").file_size>4096:
            raise GateError("seed archive layout mismatch")
        require_manifest(json.loads(z.read("build-manifest.json")))
        with z.open("app-debug.apk") as src, apk.open("xb") as out:
            while chunk:=src.read(1024*1024): out.write(chunk)
    if sha(apk)!=APK_SHA: raise GateError("seed APK digest mismatch")

def parse_instrumentation(output):
    stages=re.findall(r"^INSTRUMENTATION_RESULT: qa_stage=([^\r\n]*)$",output,re.M)
    assertions=re.findall(r"^INSTRUMENTATION_RESULT: qa_assertions=([^\r\n]*)$",output,re.M)
    codes=re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$",output,re.M)
    failures=re.findall(r"^INSTRUMENTATION_RESULT: qa_failure=([^\r\n]*)$",output,re.M)
    details=re.findall(r"^INSTRUMENTATION_RESULT: qa_detail=([^\r\n]*)$",output,re.M)
    if stages!=["complete"] or assertions!=[",".join(ASSERTIONS)] or codes!=["-1"] or failures or details:
        stage=stages[0] if len(stages)==1 and stages[0] in STAGES else "unknown"
        failure=failures[0] if len(failures)==1 and re.fullmatch(r"[A-Za-z_]{1,60}",failures[0]) else "unknown"
        # Only fixed stage and a bounded exception type, never editor or raw stdout.
        detail=details[0] if len(details)==1 and details[0] in DETAILS else "unknown"
        raise GateError("instrumentation failed: stage="+stage+" type="+failure+" detail="+detail)
    return list(ASSERTIONS)

class Lab:
    def __init__(self,adb): self.adb=str(adb)
    def call(self,args,timeout=15):
        r=subprocess.run([self.adb,*args],capture_output=True,text=True,timeout=timeout,check=False)
        if r.returncode: raise GateError("ADB command failed: "+args[0])
        return r.stdout.replace("\r\n","\n")
    def guard(self):
        require_loopback([name for _,name in socket.if_nameindex()],Path("/proc/net/route").read_text())
        require_devices(self.call(["devices"]))
    def device(self,*args,timeout=15):
        self.guard()
        return self.call(["-s",SERIAL,*args],timeout=timeout)
    def packages(self,expected):
        require_packages(self.device("shell","pm","list","packages","-3"),expected)
    def preflight(self):
        for prop,expected in (("ro.kernel.qemu","1"),("ro.boot.qemu.avd_name",AVD),("ro.build.version.sdk","35")):
            if self.device("shell","getprop",prop).strip()!=expected:
                raise GateError("unexpected emulator properties")
        self.packages(set())
    def install(self,apk,pkg,digest):
        if sha(apk)!=digest: raise GateError("APK digest mismatch before install")
        # Fixture signing may produce a v4 .idsig next to the APK. Do not allow
        # adb to choose incremental loading; verify fully installed bytes.
        require_install(self.device("install","--no-incremental",str(apk),timeout=120))
        path=self.device("shell","pm","path",pkg).strip()
        if not re.fullmatch(r"package:/data/app/[a-zA-Z0-9_~=./-]+/base\.apk",path):
            raise GateError("unexpected installed APK path")
        got=self.device("shell","sha256sum",path.removeprefix("package:")).split()
        if not got or got[0]!=digest: raise GateError("installed APK digest mismatch")
    def choose_ime(self):
        if IME not in self.device("shell","ime","list","-s","-a").splitlines():
            raise GateError("exact IME not found")
        self.device("shell","ime","enable",IME)
        self.device("shell","ime","set",IME)
        actual=self.device("shell","settings","get","secure","default_input_method").strip()
        if actual!=IME: raise GateError("exact IME is not selected")
        # The emulator may advertise a hardware keyboard; require the soft IME
        # to be allowed to show in this disposable device only.
        self.device("shell","settings","put","secure","show_ime_with_hard_keyboard","1")
        if self.device("shell","settings","get","secure","show_ime_with_hard_keyboard").strip()!="1":
            raise GateError("emulator soft keyboard preference not set")
    def use_gesture_navigation(self):
        # The pinned keyboard's Space key overlaps the bottom navigation controls.
        # Gesture navigation removes the three-button Home control from beneath it.
        overlay="com.android.internal.systemui.navbar.gestural"
        self.device("shell","cmd","overlay","enable-exclusive","--category",overlay)
        deadline=time.monotonic()+15
        while True:
            overlays=self.device("shell","cmd","overlay","list")
            if any(line.strip()=="[x] "+overlay for line in overlays.splitlines()):
                break
            if time.monotonic()>=deadline:
                raise GateError("gesture navigation not enabled")
            time.sleep(0.5)
        time.sleep(2)

    def run_test(self):
        return parse_instrumentation(self.device("shell","am","instrument","-w","-r",FIXTURE+"/.KeyboardCheck",timeout=180))

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--archive",type=Path,required=True)
    p.add_argument("--apk",type=Path,required=True)
    p.add_argument("--fixture",type=Path,required=True)
    p.add_argument("--adb",type=Path,required=True)
    a=p.parse_args(); stage="preflight"; passed=[]; assertions=[]; fixture_digest=None
    try:
        require_loopback([name for _,name in socket.if_nameindex()],Path("/proc/net/route").read_text())
        if any(os.environ.get(k) for k in ("ADB_SERVER_SOCKET","ANDROID_ADB_SERVER_ADDRESS","ANDROID_ADB_SERVER_PORT","GH_TOKEN","GITHUB_TOKEN","GOOGLE_API_KEY","OPENAI_API_KEY")):
            raise GateError("unexpected ADB routing or credentials")
        lab=Lab(a.adb); lab.preflight(); passed.append("isolated_emulator")
        stage="seed"; extract(a.archive,a.apk); lab.install(a.apk,KEYBOARD,APK_SHA); lab.packages({KEYBOARD}); passed.append("verified_keyboard_apk")
        stage="fixture"; fixture_digest=sha(a.fixture); lab.install(a.fixture,FIXTURE,fixture_digest); lab.packages({KEYBOARD,FIXTURE}); passed.append("verified_fixture_apk")
        stage="ime"; lab.use_gesture_navigation(); lab.choose_ime(); passed.append("exact_ime_selected")
        stage="instrumentation"; assertions=lab.run_test()
        lab.packages({KEYBOARD,FIXTURE}); passed.append("only_expected_packages")
        status="pass"
    except (GateError,OSError,ValueError,subprocess.TimeoutExpired,zipfile.BadZipFile) as e:
        status="fail" if passed else "not_run"
        print("QA stopped: "+stage+"; "+(str(e) if isinstance(e,GateError) else type(e).__name__))
    print(json.dumps({"schema":1,"mode":"deterministic_ime_emulator","revision":REVISION,"artifact_id":ARTIFACT,"apk_sha256":APK_SHA,
                      "fixture_apk_sha256":fixture_digest,"serial":SERIAL,"host_checks":passed,"live_assertions":assertions,
                      "device_status":status,"artemis_engine":"not_run","release_eligible":False},sort_keys=True))
    return 0 if status=="pass" else 1

if __name__=="__main__": raise SystemExit(main())
