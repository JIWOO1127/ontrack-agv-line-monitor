"""T3-115: 생산 시뮬레이터도 옵션 없이 켜면 단방향 순환로 지도를 읽는다."""
import unittest
from unittest import mock

import production.__main__ as production_main
from common import masterdata


class _Stop(Exception):
    pass


class CliDefaultsTest(unittest.TestCase):

    def _master_data_arg(self, argv):
        """기준정보를 읽는 순간 멈추고, 넘긴 폴더만 받아 온다(OPC UA·브로커를 켜지 않는다)."""
        seen = {}

        def fake_load(path=None):
            seen["path"] = path
            raise _Stop()

        with mock.patch.object(production_main.masterdata, "load", side_effect=fake_load):
            with self.assertRaises(_Stop):
                production_main.main(argv)
        return seen["path"]

    def test_옵션_없이_켜면_단방향_지도(self):
        self.assertEqual(str(masterdata.LOOP_DIR), self._master_data_arg([]))

    def test_옵션으로_옛_지도를_줄_수_있다(self):
        self.assertEqual(str(masterdata.DEFAULT_DIR),
                         self._master_data_arg(["--master-data", str(masterdata.DEFAULT_DIR)]))


if __name__ == "__main__":
    unittest.main()
