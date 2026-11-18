"""Reset guard regressions. No DB connection, service stop, or real reset."""
from pathlib import Path
import json
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('Reset-LocalTest.ps1')
SHELL = shutil.which('pwsh') or shutil.which('powershell')


@unittest.skipUnless(SHELL, 'PowerShell required')
class ResetSafetyTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix='ontrack-reset-guard-')
        self.root = Path(self.directory.name)
        (self.root / 'pgdata').mkdir()
        (self.root / 'pgdata/PG_VERSION').write_text('18')
        (self.root / 'Start-Local.ps1').touch()
        (self.root / 'stack.cjs').touch()
        self.config = self.root / 'mosquitto.conf'
        self.config.write_text('listener 11883 127.0.0.1\npersistence false\n')
        (self.root / 'node-red/context').mkdir(parents=True)
        self.sentinel = self.root / 'node-red/context/state.json'
        self.sentinel.write_text('{"cursor":123}')

    def tearDown(self):
        self.directory.cleanup()

    def rejected(self, expected, apply=False):
        result = subprocess.run([SHELL, '-NoProfile', '-File', str(SCRIPT), '-RuntimeDir', str(self.root),
                                 '-PgBin', str(self.root / 'missing-bin')] + (['-Apply'] if apply else []),
                                capture_output=True, timeout=15)
        output = (result.stdout + result.stderr).decode('utf-8', errors='replace')
        self.assertNotEqual(0, result.returncode, output)
        self.assertIn(expected, output)
        self.assertEqual('{"cursor":123}', self.sentinel.read_text())
        self.assertFalse((self.root / 'reset-backups').exists())

    def test_incomplete_runtime_rejected_before_any_action(self):
        (self.root / 'stack.cjs').unlink()
        self.rejected('Not an initialized OnTrack local runtime', apply=True)

    def test_persistent_broker_rejected(self):
        self.config.write_text('listener 11883 127.0.0.1\npersistence true\n')
        self.rejected('Expected isolated MQTT', apply=True)

    def test_other_broker_rejected(self):
        self.config.write_text('listener 1883 127.0.0.1\npersistence false\n')
        self.rejected('Expected isolated MQTT', apply=True)

    def test_external_config_include_rejected(self):
        self.config.write_text(self.config.read_text() + 'include_dir C:/other\n')
        self.rejected('Expected isolated MQTT', apply=True)

    def test_missing_tools_aborts_without_moving_context(self):
        self.rejected('Missing PostgreSQL tool', apply=True)

    def plan(self, include_v6=False):
        helper = str(SCRIPT.with_name('Reset-Plan.ps1')).replace("'", "''")
        command = f". '{helper}'; Get-LocalResetPlan {'-IncludeEquipMessages' if include_v6 else ''} | ConvertTo-Json -Compress"
        result = subprocess.run([SHELL, '-NoProfile', '-Command', command], capture_output=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stderr.decode('utf-8',errors='replace'))
        return json.loads(result.stdout)

    def test_reset_plan_includes_v6_kit_events_and_preserves_accounts(self):
        plan = self.plan(include_v6=True)
        self.assertIn('equip_event_message', plan['tables'])
        self.assertEqual(15, len(plan['tables']))
        self.assertNotIn('users', plan['tables'])
        self.assertNotIn('flyway_schema_history', plan['tables'])
        self.assertNotIn('CASCADE', plan['sql'])
        self.assertIn('public."equip_event_message"', plan['sql'])
        self.assertTrue(plan['sql'].startswith('BEGIN;'))
        self.assertTrue(plan['sql'].endswith('COMMIT;'))

    def test_pre_v6_reset_plan_has_only_existing_base_tables(self):
        plan = self.plan()
        self.assertEqual(14, len(plan['tables']))
        self.assertNotIn('equip_event_message', plan['tables'])


if __name__ == '__main__':
    unittest.main()
