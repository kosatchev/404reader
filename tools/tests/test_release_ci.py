import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
import base64
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
import zipfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('release_ci', Path(__file__).resolve().parents[1] / 'release_ci.py')
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)


class ReleaseCiTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name) / 'repo'
        self.root.mkdir()
        self.enterContext(patch.dict(os.environ, ANDROID_BUILD_VARIANT='all'))
        self.enterContext(patch.dict(os.environ, READER_ARTIFACTS_DIR=str(self.root / 'artifacts')))
        (self.root / 'app').mkdir()
        self.der = b'public test certificate bytes'
        self.cert = hashlib.sha256(self.der).hexdigest()
        override = patch.object(ci, 'EXPECTED_CERT', self.cert)
        override.start()
        self.addCleanup(override.stop)
        self.version = '1.2.3-rc.1'
        self.tag = 'v' + self.version
        build = 'versionName = "' + self.version + '"\nversionCode = 123\n'
        (self.root / ('app/build.gradle' if ci.PROJECT == 'reader404' else 'app/build.gradle.kts')).write_text(build)
        if ci.PROJECT == 'reader404':
            (self.root / 'tools/lib').mkdir(parents=True)
            (self.root / 'tools/lib/release_config.py').write_text(
                f"VERSION = {self.version!r}\nVERSION_CODE = 123\nAPPLICATION_ID = 'app.reader404'\nEXPECTED_SIGNER_SHA256 = {self.cert!r}\n")
        self.runner = Path(self.temporary.name) / 'runner'
        self.runner.mkdir()
        self.env = {name: 'test-password-value' for name in ci.secret_names()}
        self.env[ci.secret_names()[2]] = 'test-alias'
        self.env[ci.secret_names()[0]] = base64.b64encode(b'not a real private keystore').decode()
        self.env.update(RUNNER_TEMP=str(self.runner), JAVA_HOME='/fake/jdk', GOLOS_RELEASE_CERT_SHA256=self.cert)
        self.commit = 'a' * 40

    def test_rejects_wrong_version_before_git(self):
        with patch.object(ci, 'git') as git, self.assertRaisesRegex(ValueError, 'tag'):
            ci.validate_tag('v9.9', self.root)
        git.assert_not_called()

    def test_manual_run_accepts_new_tag(self):
        missing = subprocess.CalledProcessError(1, ['git'])
        with patch.object(ci, 'git', side_effect=[self.commit, missing]):
            self.assertEqual(self.commit, ci.validate_tag(self.tag, self.root, allow_new=True)['source_commit'])
        with patch.object(ci, 'git', side_effect=[self.commit, missing]), self.assertRaisesRegex(ValueError, 'does not exist'):
            ci.validate_tag(self.tag, self.root)

    def test_existing_tag_must_match_checkout(self):
        with patch.object(ci, 'git', side_effect=[self.commit, 'b' * 40]), self.assertRaisesRegex(ValueError, 'Checkout'):
            ci.validate_tag(self.tag, self.root)

    def test_accepts_matching_tag_and_version(self):
        with patch.object(ci, 'git', return_value=self.commit) as git:
            result = ci.validate_tag(self.tag, self.root)
        self.assertEqual(self.commit, result['source_commit'])
        self.assertEqual(('rev-parse', '--verify', 'refs/tags/' + self.tag + '^{commit}'), git.call_args.args[1:])

    def test_missing_credentials_report_names_only(self):
        with self.assertRaises(ValueError) as failure:
            ci.preflight({}, self.root)
        self.assertIn(ci.secret_names()[0], str(failure.exception))
        self.assertNotIn('test-password-value', str(failure.exception))

    def export_certificate(self, command, **kwargs):
        self.assertNotIn('test-password-value', command)
        self.assertIn('-storepass:env', command)
        Path(command[command.index('-file') + 1]).write_bytes(self.der)
        return subprocess.CompletedProcess(command, 0)

    def test_signing_material_is_private_and_removed(self):
        with patch.object(ci.subprocess, 'run', side_effect=self.export_certificate):
            directory, key = ci.prepare_signing(self.env, self.root)
        self.assertEqual(0o700, directory.stat().st_mode & 0o777)
        self.assertEqual(0o600, key.stat().st_mode & 0o777)
        self.assertEqual(b'not a real private keystore', key.read_bytes())
        ci.cleanup(directory, self.env)
        self.assertFalse(directory.exists())

    def test_wrong_certificate_cleans_up_on_failure(self):
        def wrong(command, **kwargs):
            Path(command[command.index('-file') + 1]).write_bytes(b'wrong certificate')
            return subprocess.CompletedProcess(command, 0)
        with patch.object(ci.subprocess, 'run', side_effect=wrong), self.assertRaisesRegex(ValueError, 'certificate mismatch'):
            ci.prepare_signing(self.env, self.root)
        self.assertEqual([], list(self.runner.iterdir()))

    def test_malformed_base64_cleans_up(self):
        self.env[ci.secret_names()[2]] = 'test-alias'
        self.env[ci.secret_names()[0]] = '!!not-base64!!'
        with self.assertRaises(ValueError):
            ci.prepare_signing(self.env, self.root)
        self.assertEqual([], list(self.runner.iterdir()))

    def test_cleanup_rejects_unowned_directory(self):
        other = self.runner / 'unrelated'
        other.mkdir()
        with self.assertRaisesRegex(ValueError, 'unowned'):
            ci.cleanup(other, self.env)
        self.assertTrue(other.is_dir())

    def test_known_private_and_agent_paths_rejected(self):
        for path in ['signing/release.p12', '.signing/404reader.p12', 'other/key.jks', 'docs/AGENTS.md', '.claude/settings.json', '.aws/credentials', 'tools/__pycache__/test.pyc', 'local.properties']:
            self.assertTrue(ci.private_source_path(path), path)
        self.assertFalse(ci.private_source_path('third_party/library/LICENSE'))
        self.assertFalse(ci.private_source_path('app/src/main/cpp/native.c'))

    @staticmethod
    def elf(alignment):
        data = bytearray(120)
        data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<Q', data, 32, 64)
        struct.pack_into('<HH', data, 54, 56, 1)
        struct.pack_into('<I', data, 64, 1)
        struct.pack_into('<Q', data, 112, alignment)
        return io.BytesIO(data)

    def test_native_16k_alignment(self):
        ci.check_elf(self.elf(16384))
        with self.assertRaisesRegex(ValueError, '16 KiB'):
            ci.check_elf(self.elf(4096))

    def publish_fixture(self, existing, remote=None, missing=False):
        output = ci.release_directory(self.root)
        output.mkdir(parents=True)
        info = dict(ci.identity(self.root), tag=self.tag, source_commit=self.commit, controller_commit=self.commit)
        (output / 'build.json').write_text(json.dumps(info))
        (output / 'application.apk').write_bytes(b'release artifact fixture')
        (output / 'SHA256SUMS').write_text(''.join(ci.checksum(p) + '  ' + p.name + '\n' for p in sorted(output.iterdir())))
        self.enterContext(patch.object(ci, 'validate_tag', return_value=info))
        self.enterContext(patch.object(ci, 'verify_published_release', return_value='https://github.com/owner/project/releases/tag/' + self.tag))
        self.enterContext(patch.object(ci, 'release_notes', return_value='Release notes'))
        self.enterContext(patch.object(ci, 'git', return_value=self.commit))
        self.enterContext(patch.dict(os.environ, GH_REPO='owner/project'))
        self.enterContext(patch.object(ci.subprocess, 'check_output', return_value=json.dumps({'object': {'type': 'commit', 'sha': remote or self.commit}})))
        def response(command, **kwargs):
            if command[:2] == ['gh', 'api']:
                if missing:
                    return subprocess.CompletedProcess(command, 1, '', 'HTTP 404')
                return subprocess.CompletedProcess(command, 0, json.dumps({'object': {'type': 'commit', 'sha': remote or self.commit}}), '')
            return existing
        self.enterContext(patch.object(ci.subprocess, 'run', side_effect=response))
        calls = self.enterContext(patch.object(ci, 'run'))
        return output, calls

    def test_manual_publication_creates_tag_at_built_commit(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), missing=True)
        ci.publish(self.tag, self.root, allow_new=True)
        command = ci.subprocess.check_output.call_args.args[0]
        self.assertIn('POST', command)
        self.assertIn('ref=refs/tags/' + self.tag, command)
        self.assertIn('sha=' + self.commit, command)
        self.assertEqual(3, calls.call_count)

    def test_push_run_does_not_recreate_deleted_remote_tag(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), missing=True)
        with self.assertRaisesRegex(ValueError, 'unavailable'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_published_release_cannot_be_overwritten(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': False, 'body': ''}), ''))
        with self.assertRaisesRegex(ValueError, 'published'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_unrelated_draft_cannot_be_overwritten(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': True, 'body': 'human draft'}), ''))
        with self.assertRaisesRegex(ValueError, 'unrelated'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_remote_tag_change_blocks_publication(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'), remote='b' * 40)
        with self.assertRaisesRegex(ValueError, 'Remote tag changed'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_downloaded_artifact_tampering_blocks_publication(self):
        output, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        (output / 'application.apk').write_bytes(b'tampered')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()

    def test_new_prerelease_is_published_after_upload(self):
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        ci.publish(self.tag, self.root)
        commands = [x.args[0] for x in calls.call_args_list]
        self.assertIn('--verify-tag', commands[0])
        self.assertIn('--draft', commands[0])
        self.assertIn('--prerelease', commands[0])
        self.assertEqual(['gh', 'release', 'upload'], commands[1][:3])
        self.assertEqual(['gh', 'release', 'edit', self.tag, '--draft=false'], commands[2])

    def test_owned_draft_retry_resumes_upload(self):
        marker = '<!-- ci-release-source:' + self.commit + ' -->'
        _, calls = self.publish_fixture(subprocess.CompletedProcess([], 0, json.dumps({'isDraft': True, 'body': marker}), ''))
        ci.publish(self.tag, self.root)
        commands = [x.args[0] for x in calls.call_args_list]
        self.assertEqual(2, len(commands))
        self.assertEqual(['gh', 'release', 'upload'], commands[0][:3])
        self.assertIn('--clobber', commands[0])


    def initialize_history(self):
        self.build_path = self.root / ('app/build.gradle' if ci.PROJECT == 'reader404' else 'app/build.gradle.kts')
        def write_build(version, modern):
            content = 'versionName = "' + version + '"\nversionCode = 123\ncompileSdk = 37\n'
            if ci.PROJECT == 'reader404':
                content = content.replace('compileSdk = 37', 'compileSdk 37')
                if modern:
                    content = content.replace('compileSdk 37', 'compileSdk { version = release(37) { minorApiLevel = 1 } }')
                (self.root / 'tools/lib/release_config.py').write_text(
                    f"VERSION = {version!r}\nVERSION_CODE = 123\nAPPLICATION_ID = 'app.reader404'\n")
            elif modern:
                content += 'compileSdkMinor = 1\nval selectedSpeechModel = "gigaam"\n'
            self.build_path.write_text(content)
        def git(*args):
            return subprocess.check_output(['git', '-C', str(self.root), *args], stderr=subprocess.PIPE, text=True).strip()
        self.local_git = git
        git('init', '-q')
        git('config', 'user.name', 'Release fixture')
        git('config', 'user.email', 'fixture@example.invalid')
        write_build('1.0', False)
        (self.root / 'README.md').write_text('Early release\n')
        git('add', '.')
        git('commit', '-qm', 'Early')
        self.early = git('rev-parse', 'HEAD')
        git('tag', 'v1.0', self.early)
        write_build(self.version, True)
        git('add', '.')
        git('commit', '-qm', 'Current')
        self.current = git('rev-parse', 'HEAD')

    def test_historical_snapshot_does_not_require_a_workflow(self):
        self.initialize_history()
        destination = Path(self.temporary.name) / 'historical-source'
        with patch.dict(os.environ, {}, clear=False):
            result = ci.prepare_source('1.0', destination, self.root, allow_new=True)
        self.assertEqual(self.early, result['source_commit'])
        self.assertEqual('37.0', result['sdk'])
        self.assertFalse((destination / '.github/workflows/release.yml').exists())
        self.assertEqual(self.current, self.local_git('rev-parse', 'HEAD'))
        self.assertFalse(result['new_tag'])

    def test_release_clone_exposes_exact_head_to_android_gradle_plugin(self):
        self.initialize_history()
        destination = self.root / 'release-source'
        ci.checkout_source(self.early, destination, self.root)
        self.assertEqual(self.early, (destination / '.git/HEAD').read_text().strip())
        self.assertEqual(self.early, ci.git(destination, 'rev-parse', 'v1.0'))
        self.assertEqual(self.current, self.local_git('rev-parse', 'HEAD'))

    def test_release_source_zip_is_independent_of_time_zone(self):
        self.initialize_history()
        output = Path(self.temporary.name) / 'output'
        output.mkdir()
        def package(zone):
            with patch.dict(os.environ, TZ=zone):
                return ci.package_sources(output, self.root).read_bytes()
        self.assertEqual(package('UTC'), package('UTC-5'))

    def test_apk_revision_must_identify_the_selected_commit(self):
        sha = 'a' * 40
        name = 'META-INF/version-control-info.textproto'
        with zipfile.ZipFile(io.BytesIO(), 'w') as archive:
            with self.assertRaisesRegex(ValueError, 'Missing APK revision'):
                ci.verify_apk_revision(archive, sha)
            archive.writestr(name, 'generate_error_reason: NO_VALID_GIT_FOUND')
            with self.assertRaisesRegex(ValueError, 'APK revision does not match'):
                ci.verify_apk_revision(archive, sha)
        with zipfile.ZipFile(io.BytesIO(), 'w') as archive:
            archive.writestr(name, f'repositories {{\n  system: GIT\n  revision: "{sha}"\n}}\n')
            ci.verify_apk_revision(archive, sha)
            with self.assertRaisesRegex(ValueError, 'APK revision does not match'):
                ci.verify_apk_revision(archive, 'b' * 40)

    def test_current_version_uses_current_controller_commit(self):
        self.initialize_history()
        result = ci.resolve_source(self.tag, self.root, allow_new=True)
        self.assertEqual(self.current, result['source_commit'])

    def test_existing_tag_selects_exact_source(self):
        self.initialize_history()
        result = ci.resolve_source('v1.0', self.root, allow_new=True)
        self.assertEqual(self.early, result['source_commit'])
        self.assertFalse(result['new_tag'])

    def test_unknown_version_has_no_invented_snapshot(self):
        self.initialize_history()
        with self.assertRaisesRegex(ValueError, 'Release tag does not exist'):
            ci.resolve_source('v0.99', self.root, allow_new=True)

    def test_profile_distinguishes_sdk_and_speech_stages(self):
        self.initialize_history()
        current = ci.profile(self.root)
        self.assertEqual('37.1', current['sdk'])
        self.assertEqual(['gigaam', 'parakeet'] if ci.PROJECT == 'golos' else [], current['models'])
        destination = Path(self.temporary.name) / 'early'
        ci.checkout_source(self.early, destination, self.root)
        self.assertEqual({'sdk': '37.0', 'models': [], 'native': False}, ci.profile(destination))

    def test_native_tooling_is_selected_from_snapshot(self):
        self.initialize_history()
        self.assertFalse(ci.profile(self.root)['native'])
        with self.build_path.open('a') as output:
            output.write("ndkVersion '28.2.13676358'\n")
        self.assertTrue(ci.profile(self.root)['native'])

    def test_source_asset_corruption_is_detected(self):
        assets = self.root / 'app/src/main/assets/licenses'
        assets.mkdir(parents=True)
        (assets / 'NOTICE.txt').write_bytes(b'The actual license')
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, 'w') as archive:
            archive.writestr('assets/licenses/NOTICE.txt', b'An incorrect license')
        with zipfile.ZipFile(payload) as archive, self.assertRaisesRegex(ValueError, 'source asset mismatch'):
            ci.verify_source_assets(archive, self.root)

    def test_sources_contain_only_selected_tracked_snapshot(self):
        self.initialize_history()
        (self.root / 'private.p12').write_bytes(b'Untracked fixture')
        output = Path(self.temporary.name) / 'output'
        output.mkdir()
        archive = ci.package_sources(output, self.root)
        with zipfile.ZipFile(archive) as source:
            self.assertNotIn('private.p12', source.namelist())
            self.assertEqual(self.build_path.read_bytes(), source.read(self.build_path.relative_to(self.root).as_posix()))

    def test_controller_provenance_mismatch_blocks_publication(self):
        output, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        receipt = json.loads((output / 'build.json').read_text())
        receipt['controller_commit'] = 'b' * 40
        (output / 'build.json').write_text(json.dumps(receipt))
        with self.assertRaisesRegex(ValueError, 'controller provenance'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()


    def test_tagged_version_mismatch_rejects_selected_source(self):
        self.initialize_history()
        self.local_git('tag', 'v1.1', self.early)
        destination = Path(self.temporary.name) / 'wrong-version'
        with self.assertRaisesRegex(ValueError, 'Release tag must be v1.0'):
            ci.prepare_source('v1.1', destination, self.root)


    def test_release_notes_come_from_selected_source(self):
        path = self.root / 'docs/releases' / (self.version + '.md')
        path.parent.mkdir(parents=True)
        path.write_text('Notes for the selected historical source.\n')
        self.assertEqual('Notes for the selected historical source.', ci.release_notes(self.version, self.root))


    def test_release_note_links_reference_the_source_tag(self):
        content = '[Build](BUILD_RU.md) [License](../LICENSE) [Web](https://example.org/) [Here](#section)'
        rendered = ci.format_release_notes(content, '0.1', 'owner/project')
        self.assertIn('[Build](https://github.com/owner/project/blob/v0.1/docs/BUILD_RU.md)', rendered)
        self.assertIn('[License](https://github.com/owner/project/blob/v0.1/LICENSE)', rendered)
        self.assertIn('[Web](https://example.org/)', rendered)
        self.assertIn('[Here](#section)', rendered)


    def test_historical_source_keeps_its_original_note_path(self):
        (self.root / 'tools/lib/release_config.py').unlink()
        path = self.root / 'docs' / ('RELEASE_' + self.version + '_RU.md')
        path.parent.mkdir()
        path.write_text('Historical release notes.')
        self.assertEqual('Historical release notes.', ci.release_notes(self.version, self.root))

    def test_versioned_bundles_do_not_share_an_output_directory(self):
        first = ci.release_directory(self.root)
        self.assertEqual(self.root / 'artifacts' / self.version, first)
        (self.root / 'app/build.gradle').write_text('versionName "2.0.0"\nversionCode 124')
        (self.root / 'tools/lib/release_config.py').unlink()
        second = ci.release_directory(self.root)
        self.assertNotEqual(first, second)

    def test_nested_release_note_links_use_the_document_directory(self):
        rendered = ci.format_release_notes('[Build](../BUILDING.md)', '0.19.0',
                                           'owner/project', 'docs/releases')
        self.assertIn('/blob/v0.19.0/docs/BUILDING.md', rendered)

    def test_working_tree_bundle_cannot_be_published(self):
        output, calls = self.publish_fixture(subprocess.CompletedProcess([], 1, '', 'release not found'))
        path = output / 'build.json'
        receipt = json.loads(path.read_text())
        receipt['source_kind'] = 'working-tree'
        path.write_text(json.dumps(receipt))
        with self.assertRaisesRegex(ValueError, 'Working-tree'):
            ci.publish(self.tag, self.root)
        calls.assert_not_called()


    def published_fixture(self):
        output = self.root / 'release-files'
        output.mkdir()
        (output / 'application.apk').write_bytes(b'verified APK')
        release = {'draft': False, 'prerelease': True, 'tag_name': self.tag,
                   'html_url': 'https://github.com/owner/project/releases/tag/' + self.tag,
                   'assets': [{'name': 'application.apk', 'digest': 'sha256:' + ci.checksum(output / 'application.apk')}]}
        return output, release

    def test_server_digest_mismatch_rejects_published_files(self):
        output, release = self.published_fixture()
        release['assets'][0]['digest'] = 'sha256:' + '0' * 64
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_remote_asset_set_must_match_verified_files(self):
        output, release = self.published_fixture()
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'asset set mismatch'):
            ci.verify_published_release(self.tag, {'application.apk', 'missing.apk'}, output, 'owner/project')

    def test_draft_does_not_count_as_published(self):
        output, release = self.published_fixture()
        release['draft'] = True
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), self.assertRaisesRegex(ValueError, 'identity/status'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_missing_server_digest_downloads_and_checks_bytes(self):
        output, release = self.published_fixture()
        release['assets'][0]['digest'] = None
        def download(args):
            (Path(args[args.index('--dir') + 1]) / 'application.apk').write_bytes(b'wrong bytes')
        with patch.object(ci.subprocess, 'check_output', return_value=json.dumps(release)), patch.object(ci, 'run', side_effect=download), self.assertRaisesRegex(ValueError, 'Downloaded published asset'):
            ci.verify_published_release(self.tag, {'application.apk'}, output, 'owner/project')

    def test_source_selection_failure_still_produces_a_safe_summary(self):
        destination = self.root / 'failed-selection-summary.md'
        env = {'GITHUB_STEP_SUMMARY': str(destination), 'SUMMARY_SOURCE': 'failure',
               'SUMMARY_JOB': 'failure', 'RELEASE_PUBLISH': 'false',
               'SIGNING_PASSWORD': 'never-copy-this-secret'}
        ci.write_summary('build', self.root / 'checkout-not-created', env)
        content = destination.read_text()
        self.assertIn('failure', content)
        self.assertIn('Publication requested: `false`', content)
        self.assertNotIn('never-copy-this-secret', content)
        self.assertNotIn('[Published release]', content)

    def test_failed_summary_does_not_claim_qa_or_publication(self):
        destination = self.root / 'summary.md'
        env = {'GITHUB_STEP_SUMMARY': str(destination), 'SUMMARY_BUILD': 'failure',
               'SUMMARY_PUBLISH': 'skipped', 'RELEASE_URL': 'https://example.invalid/not-confirmed',
               'READER_SIGNING_STOREPASSWORD': 'never-copy-this-secret'}
        ci.write_summary('publish', self.root, env)
        content = destination.read_text()
        self.assertIn('failure', content)
        self.assertIn('Publication has not been confirmed', content)
        self.assertNotIn('[Published release]', content)
        self.assertNotIn('never-copy-this-secret', content)


class GradleRepositoryPolicyTest(unittest.TestCase):
    """Exercise the real init script without compiling or running application tests."""
    def report(self, override=None):
        controller = Path(__file__).resolve().parents[2]
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'settings.gradle').write_text("""
pluginManagement {
    repositories { mavenCentral(); google(); gradlePluginPortal(); maven { url = uri('https://jitpack.io') } }
}
dependencyResolutionManagement {
    repositories { mavenCentral(); google(); maven { url = uri('https://jitpack.io') } }
}
rootProject.name = 'repository-policy-fixture'
gradle.settingsEvaluated { settings ->
    gradle.ext.policySettings = [
        plugins: settings.pluginManagement.repositories.collect { it.url.toString() },
        dependencies: settings.dependencyResolutionManagement.repositories.collect { it.url.toString() }
    ]
}
""")
            (root / 'build.gradle').write_text("""
plugins { id 'java' }
repositories { mavenCentral(); google(); maven { url = uri('https://jitpack.io') } }
tasks.withType(Test).configureEach {
    systemProperty 'robolectric.dependency.repo.url', 'https://repo.maven.apache.org/maven2'
}
tasks.register('repositoryPolicyReport') {
    doLast {
        def result = gradle.ext.policySettings + [
            project: repositories.collect { it.url.toString() },
            robolectric: tasks.named('test').get().systemProperties['robolectric.dependency.repo.url']
        ]
        println('REPOSITORY_POLICY=' + groovy.json.JsonOutput.toJson(result))
    }
}
""")
            command = [str(controller / 'gradlew'), '--project-dir', str(root),
                       '--no-daemon', '--max-workers=1', '--offline', '--quiet',
                       '-Dorg.gradle.jvmargs=-Xmx384m -XX:+UseSerialGC -XX:ActiveProcessorCount=1',
                       '--init-script', str(controller / 'tools/gradle/repositories.init.gradle')]
            if override:
                command.append('-PandroidMavenCentralUrl=' + override)
            result = subprocess.run(command + ['repositoryPolicyReport'], cwd=root,
                                    capture_output=True, text=True, check=True)
            line = next(line for line in result.stdout.splitlines() if line.startswith('REPOSITORY_POLICY='))
            return json.loads(line.split('=', 1)[1])

    def assert_policy(self, result, expected):
        for scope in ['plugins', 'dependencies', 'project']:
            urls = [url.rstrip('/') for url in result[scope]]
            self.assertIn(expected, urls)
            self.assertIn('https://jitpack.io', urls)
            self.assertTrue(any('dl.google.com' in url for url in urls))
            self.assertNotIn('https://repo.maven.apache.org/maven2', urls)
            self.assertNotIn('https://repo1.maven.org/maven2', urls)
        self.assertEqual(expected, result['robolectric'])

    def test_mirror_applies_to_all_dependency_loaders(self):
        self.assert_policy(self.report(), 'https://maven-central.storage-download.googleapis.com/maven2')

    def test_explicit_mirror_override_is_shared_by_all_loaders(self):
        endpoint = 'https://mirror.example.invalid/maven2'
        self.assert_policy(self.report(endpoint), endpoint)


if __name__ == '__main__':
    unittest.main()


class SelectedBuildTest(unittest.TestCase):
    """The controller must not invoke or export an unrequested variant."""
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.enterContext(patch.dict(os.environ, ANDROID_BUILD_VARIANT='parakeet'))
        rows = []
        for flavor in ['gigaam', 'parakeet']:
            for mode in ['debug', 'release']:
                name = flavor + mode.title()
                title = name[0].upper() + name[1:]
                rows.append(dict(name=name, buildType=mode, flavors={'speechModel': flavor},
                    applicationId='app.example' + ('.debug' if mode == 'debug' else ''),
                    versionName='1.2.3', versionCode=12, assembleTask=':app:assemble' + title,
                    compileTasks=[':app:compile' + title + 'Kotlin'], lintTask=':app:lint' + title,
                    minifyTask=':app:minify' + title + 'WithR8' if mode == 'release' else None,
                    apkDirectory='app/build/outputs/apk/' + flavor + '/' + mode,
                    artifactStem='example-1.2.3-' + flavor + '-' + mode))
        self.info = {'versionName': '1.2.3', 'variants': rows}
        self.enterContext(patch.object(ci, 'refresh_build_info', return_value=self.info))
        self.gradle = self.enterContext(patch.object(ci, 'gradle'))
        self.collect = self.enterContext(patch.object(ci, 'collect'))

    def test_single_release_build_only_invokes_selected_tasks(self):
        ci.build_from_info(self.root, 'release')
        calls = [call.args[1] for call in self.gradle.call_args_list]
        self.assertEqual([
            [':app:compileParakeetReleaseKotlin'], [':app:lintParakeetRelease'],
            [':app:minifyParakeetReleaseWithR8'], [':app:assembleParakeetRelease']], calls)
        self.assertEqual('parakeetRelease', self.collect.call_args.kwargs['chosen']['name'])
        self.assertEqual(1, self.collect.call_count)

    def test_all_releases_build_and_collect_each_variant_once(self):
        with patch.dict(os.environ, ANDROID_BUILD_VARIANT='all'):
            ci.build_from_info(self.root, 'release')
        self.assertEqual(['gigaamRelease', 'parakeetRelease'],
                         [call.kwargs['chosen']['name'] for call in self.collect.call_args_list])
        self.assertEqual(2, sum('assemble' in call.args[1][0] for call in self.gradle.call_args_list))

    def test_unknown_variant_does_not_start_a_build(self):
        with patch.dict(os.environ, ANDROID_BUILD_VARIANT='typo'), self.assertRaises(ValueError):
            ci.build_from_info(self.root, 'release')
        self.gradle.assert_not_called()
        self.collect.assert_not_called()

    def test_single_debug_copies_only_selected_versioned_apk(self):
        row = next(row for row in self.info['variants'] if row['name'] == 'parakeetDebug')
        apk_dir = self.root / row['apkDirectory']
        apk_dir.mkdir(parents=True)
        (apk_dir / 'app.apk').write_bytes(b'selected debug APK')
        (apk_dir / 'output-metadata.json').write_text(json.dumps(dict(
            applicationId=row['applicationId'], elements=[dict(outputFile='app.apk',
            versionName=row['versionName'], versionCode=row['versionCode'])])))
        artifacts = self.root / 'artifacts'
        with patch.dict(os.environ, READER_ARTIFACTS_DIR=str(artifacts)), patch.object(ci, 'ARTIFACTS_ROOT', artifacts, create=True):
            ci.build_from_info(self.root, 'debug')
        files = [path for path in artifacts.rglob('*.apk')]
        self.assertEqual([artifacts / 'debug/1.2.3-parakeet/example-1.2.3-parakeet-debug.apk'], files)
        self.assertEqual(b'selected debug APK', files[0].read_bytes())
        self.assertEqual([[':app:assembleParakeetDebug']], [call.args[1] for call in self.gradle.call_args_list])
        self.collect.assert_not_called()
