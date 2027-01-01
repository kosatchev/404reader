"""Builds select installed tools and must never provision missing versions."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import sys
import json
import shlex
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_environment import build_environment, native_cmake_flags, native_environment


class AndroidEnvironmentTest(unittest.TestCase):
    def test_native_paths_with_spaces_are_single_compiler_arguments(self):
        option = native_cmake_flags(Path('/work/reader checkout'), Path('/sdk/Android NDK'))
        name, flags = option.split('=', 1)
        self.assertEqual('-DCMAKE_C_FLAGS:STRING', name)
        self.assertEqual(['-ffile-prefix-map=/work/reader checkout=.',
                          '-ffile-prefix-map=/sdk/Android NDK=ndk',
                          '-fdebug-compilation-dir=.'], shlex.split(flags))

    def installed_tools(self, root):
        home = root / 'dev-tools'
        files = [
            'toolchains.json', 'jdks/21/bin/javac',
            'sdk/platforms/android-37.1/android.jar',
            'sdk/build-tools/36.0.0/apksigner',
            'sdk/ndk/28.2.13676358/build/cmake/android.toolchain.cmake',
            'sdk/cmake/3.22.1/bin/cmake', 'sdk/cmake/3.22.1/bin/ninja',
        ]
        for name in files:
            path = home / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch()
        (home / 'sdk/ndk/28.2.13676358/source.properties').write_text('Pkg.Revision = 28.2.13676358\n')
        return home

    def test_shared_installation_works_without_project_private_tools(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = self.installed_tools(root)
            before = sorted(str(p.relative_to(root)) for p in root.rglob('*'))
            jdk, sdk, env = build_environment(root, {'DEV_TOOLS_HOME': str(home), 'PATH': '/usr/bin'})
            self.assertEqual(jdk, home / 'jdks/21')
            self.assertEqual(sdk, home / 'sdk')
            self.assertEqual(env['GRADLE_USER_HOME'], str(home / 'cache/gradle'))
            self.assertEqual(env['PATH'].split(':')[:2], [str(jdk / 'bin'), str(sdk / 'cmake/3.22.1/bin')])
            self.assertEqual(before, sorted(str(p.relative_to(root)) for p in root.rglob('*')))

    def test_missing_native_tools_fail_without_creating_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with self.assertRaisesRegex(SystemExit, 'NDK is not installed'):
                native_environment(root, {})
            self.assertEqual(list(root.iterdir()), [])

    def test_ci_environment_can_use_sdk_and_jdk_outside_shared_directory(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = self.installed_tools(root)
            jdk, sdk, env = build_environment(root, {
                'DEV_TOOLS_HOME': str(root / 'absent'),
                'JAVA_HOME': str(home / 'jdks/21'), 'ANDROID_HOME': str(home / 'sdk'),
                'GRADLE_USER_HOME': str(root / 'ci-cache'),
            })
            self.assertEqual(jdk, home / 'jdks/21')
            self.assertEqual(sdk, home / 'sdk')
            self.assertEqual(env['GRADLE_USER_HOME'], str(root / 'ci-cache'))

    def test_unapproved_wrapper_cannot_install_a_new_shared_version(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = self.installed_tools(root)
            (home / 'toolchains.json').write_text(json.dumps({'gradle': {'versions': {}}}))
            wrapper = root / 'gradle/wrapper/gradle-wrapper.properties'
            wrapper.parent.mkdir(parents=True)
            wrapper.write_text('distributionUrl=https://example.org/gradle-9.7.1-bin.zip\n')
            before = sorted(str(p.relative_to(root)) for p in root.rglob('*'))
            with self.assertRaisesRegex(SystemExit, 'not approved'):
                build_environment(root, {'DEV_TOOLS_HOME': str(home)})
            self.assertEqual(before, sorted(str(p.relative_to(root)) for p in root.rglob('*')))

    def test_missing_wrapper_cache_does_not_trigger_a_distribution_download(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = self.installed_tools(root)
            checksum = 'a' * 64
            (home / 'toolchains.json').write_text(json.dumps({'gradle': {'versions': {
                '9.9.3': {'path': 'tools/gradle/9.9.3/wrapper-dists', 'distribution_sha256': checksum}
            }}}))
            wrapper = root / 'gradle/wrapper/gradle-wrapper.properties'
            wrapper.parent.mkdir(parents=True)
            wrapper.write_text('distributionUrl=https://example.org/gradle-9.9.3-bin.zip\n'
                               'distributionSha256Sum=' + checksum + '\n')
            before = sorted(str(p.relative_to(root)) for p in root.rglob('*'))
            with self.assertRaisesRegex(SystemExit, 'will not download'):
                build_environment(root, {'DEV_TOOLS_HOME': str(home)})
            self.assertEqual(before, sorted(str(p.relative_to(root)) for p in root.rglob('*')))


class LocalSigningTest(unittest.TestCase):
    def test_external_project_inputs_respect_explicit_overrides(self):
        from local_signing import signing_environment
        env = signing_environment({'DEV_SECRETS_HOME': '/private',
            'READER_SIGNING_STOREFILE': '/runner/existing.p12'})
        self.assertEqual('/runner/existing.p12', env['READER_SIGNING_STOREFILE'])
        self.assertEqual('/private/404reader/signing.properties', env['READER_SIGNING_PROPERTIES'])
        self.assertNotIn('READER_SIGNING_STOREPASSWORD', env)


class DebugExportTest(unittest.TestCase):
    def test_primary_debug_is_never_labelled_as_isolated_qa(self):
        from build_workflow import export_qa
        import json
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary)
            folder=root/'app/build/outputs/apk/debug'
            folder.mkdir(parents=True)
            (folder/'app-debug.apk').write_bytes(b'fixture apk')
            (folder/'output-metadata.json').write_text(json.dumps({'applicationId':'app.reader404'}))
            destination=export_qa(root,'1.0')
            self.assertEqual(root/'artifacts/debug/1.0',destination)
            self.assertFalse((root/'artifacts/qa').exists())
            (folder/'output-metadata.json').write_text(json.dumps({'applicationId':'app.reader404.qa'}))
            self.assertEqual(root/'artifacts/qa/1.0',export_qa(root,'1.0'))
