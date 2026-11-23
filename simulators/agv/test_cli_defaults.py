"""T3-115: 옵션 없이 켜면 단방향 순환로 지도와 explicit 취급으로 뜬다."""
import unittest
from unittest import mock

import agv.__main__ as agv_main
from common import masterdata


class CliDefaultsTest(unittest.TestCase):

    def _run_main(self, argv):
        """masterdata.load·run을 가짜로 바꿔, main이 넘기는 값만 받아 온다(브로커에 붙지 않는다)."""
        real_load = masterdata.load
        seen = {}

        def fake_load(path=None):
            seen["master_data"] = path
            return real_load(path)

        def fake_run(master, host, port, **kwargs):
            seen["kwargs"] = kwargs

        with mock.patch.object(agv_main.masterdata, "load", side_effect=fake_load), \
                mock.patch.object(agv_main, "run", side_effect=fake_run), \
                mock.patch.object(agv_main.signal, "signal"):
            self.assertEqual(0, agv_main.main(argv))
        return seen

    def test_옵션_없이_켜면_단방향_지도와_explicit(self):
        seen = self._run_main([])
        self.assertEqual(str(masterdata.LOOP_DIR), seen["master_data"])
        self.assertEqual("explicit", seen["kwargs"]["handling_mode"])

    def test_옵션으로_옛_지도와_auto로_돌릴_수_있다(self):
        seen = self._run_main(["--master-data", str(masterdata.DEFAULT_DIR), "--handling-mode", "auto"])
        self.assertEqual(str(masterdata.DEFAULT_DIR), seen["master_data"])
        self.assertEqual("auto", seen["kwargs"]["handling_mode"])

    def test_단방향_지도_폴더는_읽힌다(self):
        master = masterdata.load(masterdata.LOOP_DIR)
        self.assertTrue(master.agvs)


if __name__ == "__main__":
    unittest.main()
