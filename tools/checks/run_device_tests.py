#!/usr/bin/env python3
"""Run destructive-to-test-library acceptance checks on the dedicated emulator."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse, os, shutil, subprocess, time
root=Path(__file__).resolve().parents[2]
os.chdir(root)
p=argparse.ArgumentParser()
p.add_argument('--serial',default='emulator-5580')
p.add_argument('--adb',default=shutil.which('adb'))
p.add_argument('--timeout',type=int,default=900)
a=p.parse_args()
if not a.serial.startswith('emulator-'):
    raise SystemExit('This script is restricted to an emulator; use the documented adb commands for a physical test device.')
if not a.adb:
    raise SystemExit('Pass --adb /path/to/adb')
adb=[a.adb,'-s',a.serial]
checks=root/CHECKS
checks.mkdir(parents=True,exist_ok=True)
started=time.monotonic();last_message=0
while time.monotonic()-started<a.timeout:
    try:
        boot=subprocess.run(adb+['shell','getprop','sys.boot_completed'],capture_output=True,text=True,timeout=10)
        if boot.stdout.strip()=='1':break
    except subprocess.TimeoutExpired:pass
    if time.monotonic()-last_message>30:
        print('Waiting for test Android to finish booting…',flush=True);last_message=time.monotonic()
    time.sleep(5)
else:raise SystemExit('Android boot timed out; device scenarios were not run.')
print('Android booted; installing test APKs.',flush=True)
for apk in ['app/build/outputs/apk/debug/app-debug.apk','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
    subprocess.run(adb+['install','-r','--no-streaming',apk],check=True,timeout=180)
subprocess.run(adb+['shell','pm','clear','app.reader404'],check=True,timeout=90)
for setting in ['window_animation_scale','transition_animation_scale','animator_duration_scale']:
    subprocess.run(adb+['shell','settings','put','global',setting,'0'],check=True,timeout=30)
subprocess.run(adb+['shell','input','keyevent','82'],timeout=30)
with (checks/'instrumentation.log').open('w') as log:
    run=subprocess.Popen(adb+['shell','am','instrument','-w','app.reader404.test/app.reader404.AcceptanceRunner'],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    for line in run.stdout:
        print(line,end='',flush=True);log.write(line);log.flush()
    run.wait()
report=subprocess.run(adb+['exec-out','run-as','app.reader404','cat','files/acceptance.txt'],capture_output=True,timeout=30)
(checks/'device-acceptance.txt').write_bytes(report.stdout)
shot=subprocess.run(adb+['exec-out','screencap','-p'],capture_output=True,timeout=30)
if shot.returncode==0:(checks/'device-last-screen.png').write_bytes(shot.stdout)
archive=subprocess.run(adb+['exec-out','run-as','app.reader404','cat','files/webview-produced.mht'],capture_output=True,timeout=30)
if archive.returncode==0:(checks/'webview-produced.mht').write_bytes(archive.stdout)
if b'Completed ' not in report.stdout:raise SystemExit('Device acceptance failed; see releases/checks/device-acceptance.txt')
print('Device acceptance passed.',flush=True)
