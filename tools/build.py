#!/usr/bin/env python3
"""Use the repo-local toolchain without modifying shell profiles or global SDK settings."""
from pathlib import Path
import json
import os
import subprocess
import sys

root=Path(__file__).resolve().parents[1]
config=root.parent/'.tools/ridesync/environment.json'
if not config.exists():
    raise SystemExit('Run python3 ridesync/tools/bootstrap.py first, or use android-app/gradlew with your own JDK/SDK.')
tool=json.loads(config.read_text())
env=dict(os.environ,JAVA_HOME=tool['java_home'],ANDROID_HOME=tool['sdk'])
tasks=sys.argv[1:] or [':core:testDebugUnitTest',':app:testDemoDebugUnitTest',':app:testOfflineDebugUnitTest',':app:testOnlineDebugUnitTest',':app:assembleDemoDebug',':app:assembleOnlineDebug',':app:lintDemoDebug',':app:lintOnlineDebug']
raise SystemExit(subprocess.call([tool['gradle'],'-p',str(root/'android-app'),'--console=plain',*tasks],env=env))
