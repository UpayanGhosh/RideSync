#!/usr/bin/env python3
"""Install a local, pinned build toolchain; never modify system Java/SDK settings."""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
REPO = ROOT.parent
TOOLS = REPO / '.tools' / 'ridesync'
SDK = TOOLS / 'sdk'

def download(url, target, digest):
    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        temporary = target.with_suffix('.part')
        urllib.request.urlretrieve(url, temporary)
        temporary.rename(target)
    actual = hashlib.sha256(target.read_bytes()).hexdigest()
    if actual != digest:
        raise RuntimeError(f'Checksum mismatch for {target.name}: {actual}')

def main():
    provider_file = REPO / '.tools/android/provider.json'
    if os.environ.get('JAVA_HOME'):
        java = os.environ['JAVA_HOME']
    elif provider_file.exists():
        java = json.loads(provider_file.read_text())['java_home']
    elif shutil.which('java'):
        java = str(Path(shutil.which('java')).resolve().parents[1])
    else:
        raise SystemExit('Install JDK 21 and set JAVA_HOME, then run this script again.')
    env = dict(os.environ, JAVA_HOME=java, ANDROID_HOME=str(SDK))
    archive = TOOLS / 'commandlinetools.zip'
    download('https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip', archive,
             '4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583')
    cli = SDK / 'cmdline-tools/latest'
    if not cli.exists():
        with zipfile.ZipFile(archive) as z:
            z.extractall(TOOLS / 'unpack')
        cli.parent.mkdir(parents=True, exist_ok=True)
        (TOOLS / 'unpack/cmdline-tools').rename(cli)
        for p in (cli / 'bin').iterdir():
            p.chmod(0o755)
    manager = str(cli / 'bin/sdkmanager')
    subprocess.run([manager, '--licenses'], input='y\n' * 100, text=True, env=env, check=True)
    subprocess.run([manager, 'platforms;android-37.0', 'build-tools;36.0.0', 'platform-tools'], env=env, check=True)
    version = '9.6.0'
    url = f'https://services.gradle.org/distributions/gradle-{version}-bin.zip'
    digest = 'bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01'
    archive = TOOLS / f'gradle-{version}-bin.zip'
    download(url, archive, digest)
    if not (TOOLS / f'gradle-{version}').exists():
        with zipfile.ZipFile(archive) as z:
            z.extractall(TOOLS)
        (TOOLS / f'gradle-{version}/bin/gradle').chmod(0o755)
    (ROOT / 'android-app/local.properties').write_text(f'sdk.dir={SDK}\n')
    (TOOLS / 'environment.json').write_text(json.dumps({'java_home':java, 'sdk':str(SDK), 'gradle':str(TOOLS/f'gradle-{version}/bin/gradle'), 'gradle_sha256':digest}, indent=2)+'\n')
    print('Toolchain ready:', TOOLS)

if __name__ == '__main__':
    main()
