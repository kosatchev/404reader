"""Resolve installed build tools without installing or changing toolchain versions."""
from pathlib import Path
import os
import json
import re
import shlex

NDK_VERSION = '28.2.13676358'
CMAKE_VERSION = '3.22.1'


def dev_tools_home(env=None):
    env = os.environ if env is None else env
    return Path(env.get('DEV_TOOLS_HOME', Path.home() / 'dev-tools')).expanduser().resolve()


def java_home(env=None):
    env = os.environ if env is None else env
    jdk = Path(env.get('JAVA_HOME', dev_tools_home(env) / 'jdks/21')).expanduser().resolve()
    if not (jdk / 'bin/javac').is_file():
        raise SystemExit('A full JDK 21 or newer must already exist: ' + str(jdk))
    return jdk


def sdk_home(root, env=None, explicit=None):
    env = os.environ if env is None else env
    value = explicit
    properties = Path(root) / 'local.properties'
    if value is None and properties.is_file():
        for line in properties.read_text().splitlines():
            if line.startswith('sdk.dir='):
                value = line.split('=', 1)[1].replace('\\:', ':').replace('\\\\', '\\')
                break
    if value is None:
        value = env.get('ANDROID_HOME') or env.get('ANDROID_SDK_ROOT') or dev_tools_home(env) / 'sdk'
    sdk = Path(value).expanduser().resolve()
    if not sdk.is_dir():
        raise SystemExit('An installed Android SDK is required: ' + str(sdk))
    return sdk


def native_environment(sdk, env=None):
    env = dict(os.environ if env is None else env)
    sdk = Path(sdk)
    ndk = Path(env.get('ANDROID_NDK_HOME', sdk / 'ndk' / NDK_VERSION)).resolve()
    properties = ndk / 'source.properties'
    if not (ndk / 'build/cmake/android.toolchain.cmake').is_file() or not properties.is_file():
        raise SystemExit('Required NDK is not installed: ' + str(ndk))
    versions = {key.strip(): value.strip() for key, value in (line.split('=', 1) for line in properties.read_text().splitlines() if '=' in line)}
    if versions.get('Pkg.Revision') != NDK_VERSION:
        raise SystemExit('Expected installed NDK ' + NDK_VERSION + ': ' + str(ndk))
    cmake_bin = sdk / 'cmake' / CMAKE_VERSION / 'bin'
    for name in ['cmake', 'ninja']:
        if not (cmake_bin / name).is_file():
            raise SystemExit('Required CMake/Ninja is not installed: ' + str(cmake_bin / name))
    env['ANDROID_NDK_HOME'] = str(ndk)
    env['PATH'] = str(cmake_bin) + os.pathsep + env.get('PATH', '')
    return ndk, env


def native_cmake_flags(root, ndk):
    """Keep checkout and NDK paths out of __FILE__, debug info and ELF build IDs."""
    flags = shlex.join([f'-ffile-prefix-map={root}=.', f'-ffile-prefix-map={ndk}=ndk',
                        '-fdebug-compilation-dir=.'])
    return f'-DCMAKE_C_FLAGS:STRING={flags}'


def check_shared_wrapper(root, home, env):
    registry = home / 'toolchains.json'
    properties = Path(root) / 'gradle/wrapper/gradle-wrapper.properties'
    if not registry.is_file() or not properties.is_file():
        return
    values = dict(line.split('=', 1) for line in properties.read_text().splitlines() if '=' in line)
    match = re.search(r'/gradle-(.+)-(bin|all)\.zip$', values.get('distributionUrl', ''))
    if match is None:
        raise SystemExit('A versioned Gradle distribution is required for the shared toolchain.')
    version, kind = match.groups()
    manifest = json.loads(registry.read_text())
    installed = manifest.get('gradle', {}).get('versions', {}).get(version)
    if not installed:
        raise SystemExit('Gradle ' + version + ' is not approved in ' + str(registry))
    if installed.get('distribution_sha256') != values.get('distributionSha256Sum'):
        raise SystemExit('Gradle checksum does not match the shared toolchain manifest.')
    name = 'gradle-' + version + '-' + kind
    cache = Path(env.get('GRADLE_USER_HOME', home / 'cache/gradle'))
    distribution = cache / 'wrapper/dists' / name
    ready = any((p.parent / ('gradle-' + version) / 'bin/gradle').is_file()
                for p in distribution.glob('*/' + name + '.zip.ok'))
    if not ready:
        raise SystemExit('Gradle ' + version + ' is not provisioned; the build will not download it.')


def build_environment(root, env=None):
    env = dict(os.environ if env is None else env)
    jdk = java_home(env)
    sdk = sdk_home(root, env)
    for relative in ['platforms/android-37.1/android.jar', 'build-tools/36.0.0/apksigner']:
        if not (sdk / relative).is_file():
            raise SystemExit('Required SDK component is not installed: ' + str(sdk / relative))
    _, env = native_environment(sdk, env)
    env['JAVA_HOME'] = str(jdk)
    env['ANDROID_HOME'] = env['ANDROID_SDK_ROOT'] = str(sdk)
    env['PATH'] = str(jdk / 'bin') + os.pathsep + env['PATH']
    home = dev_tools_home(env)
    check_shared_wrapper(root, home, env)
    if 'GRADLE_USER_HOME' not in env and (home / 'toolchains.json').is_file():
        env['GRADLE_USER_HOME'] = str(home / 'cache/gradle')
    return jdk, sdk, env
