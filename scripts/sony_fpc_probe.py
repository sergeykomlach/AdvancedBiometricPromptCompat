#!/usr/bin/env python3
"""Check Xperia XZ3 SO-01L FPC startup over ADB, without changing phone settings."""

import argparse
import re
import statistics
import subprocess
import sys
from dataclasses import dataclass


# Only a registered binderized instance counts. A VINTF declaration is insufficient.
SAMPLE = r'''
[ "$(getprop ro.product.model)" = SO-01L ] || exit 2
check_hidl() {
    lshal --types=binderized --neat -i 2>/dev/null |
        grep -Eq '^android\.hardware\.biometrics\.fingerprint@2\.1::IBiometricsFingerprint/default[[:space:]]*$' && echo HIDL
}
check_hidl
end=$(( $(date +%s) + SECONDS_TO_SAMPLE ))
while :; do
    now=$(date +%s.%3N)
    state=$(getprop init.svc.fps_hal)
    irq=$(awk '/soc:fpc1145$/ {for(i=2; $i ~ /^[0-9]+$/; i++) n+=$i; print n+0}' /proc/interrupts 2>/dev/null)
    echo "$now ${state:--} ${irq:--}"
    [ "${now%.*}" -ge "$end" ] && break
    sleep 0.25
done
check_hidl
echo LOG
logcat -d -b main -v epoch -t 12000 -s fpc_hidl:D fpc_tac:E fpc_fingerprint_hal:E QSEECOMAPI:D
'''

START = 'fpc_hidl: fpc fingerprint hwbinder service starting'
FAIL = 'fpc_fingerprint_hal: fpc_hal_open failed'
SIGNATURE = (
    'QSEECOMAPI: Loaded image:',
    'fpc_tac: fpc_tac_transfer send_cmd failed -11',
    'fpc_tac: fpc_tee_print_build_info, fpc_tac_transfer failed -4',
    'fpc_tac: fpc_tac_transfer send_cmd failed -11',
    'fpc_tac: sensor_command, Failed to send command: 4 to TA, status code: -4',
)


@dataclass
class Report:
    status: str
    matches: int
    intervals: list
    irq_deltas: list


def analyze(samples, logs):
    times, states, irq_deltas = [], [], []
    previous_irq = None
    for row in samples:
        if row == 'HIDL':
            continue
        stamp, state, count = row.split()
        times.append(float(stamp))
        if state == 'restarting' and (not states or states[-1] != state):
            irq = None if count == '-' else int(count)
            if (states and states[-1] == 'running' and previous_irq is not None
                    and irq is not None and irq >= previous_irq):
                irq_deltas.append(irq - previous_irq)
            previous_irq = irq
        states.append(state)
    if len(times) < 2 or times != sorted(times):
        raise ValueError('Incomplete samples or device clock changed')

    # Attribute each command to the current launch of the same process only.
    attempts = {}
    failed_starts = []
    matches = 0
    saw_transition = False
    for line in logs:
        event = re.match(r'\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+[A-Z]\s+(.+)', line)
        if not event or not times[0] <= float(event[1]) <= times[-1]:
            continue
        pid, message = event[2], re.sub(r'\s+:', ':', event[3], count=1)
        if message in (START, FAIL):
            saw_transition = True
        if message == START:
            attempts[pid] = (float(event[1]), 0)
        elif message == FAIL:
            if pid in attempts:
                start, step = attempts.pop(pid)
                failed_starts.append(start)
                matches += step == len(SIGNATURE)
        elif pid in attempts:
            start, step = attempts[pid]
            # Ignore QSEE's per-launch app ID and punctuation, but match exact error codes.
            if message.startswith(SIGNATURE[0]):
                message = SIGNATURE[0]
            if step < len(SIGNATURE) and message.rstrip('.') == SIGNATURE[step]:
                attempts[pid] = (start, step + 1)

    status = 'INCONCLUSIVE'
    if len(failed_starts) >= 2 and 'restarting' in states:
        status = 'OPEN_FAILURE_LOOP'
    elif samples[0] == samples[-1] == 'HIDL' and set(states) == {'running'} and not saw_transition:
        status = 'HIDL_PRESENT'
    intervals = [b - a for a, b in zip(failed_starts, failed_starts[1:])]
    return Report(status, matches, intervals, irq_deltas)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('-s', '--serial', help='ADB serial if multiple SO-01L phones are attached')
    parser.add_argument('--seconds', type=int, default=25, help='15 to 300 seconds (default 25)')
    args = parser.parse_args()
    if not 15 <= args.seconds <= 300:
        parser.error('Choose a duration from 15 to 300 seconds')
    serial = args.serial
    if not serial:
        devices = subprocess.check_output(['adb', 'devices', '-l'], timeout=10).decode()
        phones = re.findall(r'^(\S+)\s+device\s+.*\bmodel:SO[_-]01L\b', devices, re.M)
        if len(phones) != 1:
            parser.error('Connect one authorized SO-01L or specify its ADB serial with -s')
        serial = phones[0]
    script = SAMPLE.replace('SECONDS_TO_SAMPLE', str(args.seconds))
    output = subprocess.check_output(
        ['adb', '-s', serial, 'shell', '-T', 'sh'], input=script.encode(),
        stderr=subprocess.DEVNULL, timeout=args.seconds + 40,
    ).decode(errors='replace').splitlines()
    split = output.index('LOG')
    report = analyze(output[:split], output[split + 1:])
    print(report.status)
    print('Complete FPC -11/-4 failure sequences:', report.matches)
    if report.intervals:
        print(f'Median interval between failed starts: {statistics.median(report.intervals):.3f} s')
    print('IRQ deltas between restart periods:', report.irq_deltas or 'unavailable')
    return {'HIDL_PRESENT': 0, 'OPEN_FAILURE_LOOP': 1, 'INCONCLUSIVE': 2}[report.status]


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (OSError, subprocess.SubprocessError, ValueError):
        print('Probe unavailable. Check ADB authorization, model and Android 10 shell tools.', file=sys.stderr)
        sys.exit(2)
