import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from sony_fpc_probe import analyze


def failed_start(at, pid):
    return [
        f'{at}.00 {pid} 1 D fpc_hidl: fpc fingerprint hwbinder service starting',
        f'{at}.10 {pid} 1 D QSEECOMAPI: Loaded image: APP id = 5',
        f'{at}.20 {pid} 1 E fpc_tac : fpc_tac_transfer send_cmd failed -11',
        f'{at}.21 {pid} 1 E fpc_tac : fpc_tee_print_build_info, fpc_tac_transfer failed -4.',
        f'{at}.30 {pid} 1 E fpc_tac : fpc_tac_transfer send_cmd failed -11',
        f'{at}.31 {pid} 1 E fpc_tac : sensor_command, Failed to send command: 4 to TA, status code: -4',
        f'{at}.40 {pid} 1 E fpc_fingerprint_hal: fpc_hal_open failed',
    ]


class SonyFpcProbeTest(unittest.TestCase):
    def test_repeated_open_failures_and_irq_deltas(self):
        samples = ['10 restarting 700', '11 running 701', '12 restarting 783',
                   '13 restarting 783', '16 running 789', '17 restarting 866']
        report = analyze(samples, failed_start(11, 31) + failed_start(16, 44))
        self.assertEqual('OPEN_FAILURE_LOOP', report.status)
        self.assertEqual(2, report.matches)
        self.assertEqual([83, 83], report.irq_deltas)
        self.assertEqual([5.0], report.intervals)

    def test_mixed_pids_and_stale_events_do_not_establish_a_loop(self):
        partial = failed_start(11, 7)
        partial[1] = '11.10 8 8 D QSEECOMAPI: Loaded image: APP id = 4'
        report = analyze(['10 running -', '13 restarting -'], failed_start(5, 6) + partial)
        self.assertEqual('INCONCLUSIVE', report.status)
        self.assertEqual(0, report.matches)
        self.assertEqual([], report.irq_deltas)

    def test_running_alone_does_not_confirm_registration(self):
        samples = ['10 running 100', '30 running 100']
        self.assertEqual('INCONCLUSIVE', analyze(samples, []).status)
        registered = ['HIDL', *samples, 'HIDL']
        self.assertEqual('HIDL_PRESENT', analyze(registered, failed_start(1, 4)).status)
        self.assertEqual('INCONCLUSIVE', analyze(registered, failed_start(11, 5)).status)
        self.assertEqual('INCONCLUSIVE', analyze(registered, failed_start(11, 5)[:1]).status)

    def test_other_transport_error_does_not_match_the_signature(self):
        logs = failed_start(11, 7)
        logs[2] = logs[2].replace('-11', '-110')
        self.assertEqual(0, analyze(['10 running -', '12 restarting -'], logs).matches)
