"""Run the pinned public-corpus regression checks with a freshly compiled benchmark JAR."""
import argparse
from pathlib import Path
import re
import subprocess
import sys


def check_report(report, enrollment, limits):
    if report.splitlines().count(enrollment) != 1:
        raise ValueError("Enrollment population changed")
    for label, (maximum, valid, excluded) in limits.items():
        pattern = (rf"^{re.escape(label)} (\d+)/(\d+) \([\d.]+%\), "
                   r"rejected before matching (\d+)/(\d+)$")
        rows = re.findall(pattern, report, re.MULTILINE)
        if len(rows) != 1:
            raise ValueError(f"Missing or ambiguous result for {label}")
        errors, count, skipped, total = map(int, rows[0])
        if (count, skipped, total) != (valid, excluded, valid + excluded):
            raise ValueError(f"Different trial population for {label}")
        if errors > maximum:
            raise ValueError(f"{label} exceeded {maximum}/{valid}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("data", type=Path)
    args = parser.parse_args()

    def verify(name, filename, enrollment, limits, *flags):
        run = subprocess.run(
            [sys.executable, "-B", str(Path(__file__).with_name("evaluate.py")), str(args.jar),
             name, str(args.data / filename), *flags],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=True)
        print(run.stdout, end="")
        check_report(run.stdout, enrollment, limits)
        if "--check-owners" in flags:
            for label in ("Owners above false match limit", "Owners below genuine match minimum"):
                lines = [line for line in run.stdout.splitlines() if line.startswith(label)]
                if lines != [f"{label} 0/51"]:
                    raise ValueError(f"Missing or failed CMU check for {label}")
        if "--adaptive" in flags and run.stdout.splitlines().count("Additional captures 7/51, replacements 3") != 1:
            raise ValueError("Adaptive practice population changed")
        if "--extended" in flags and run.stdout.splitlines().count("Captures 3=39, 4=5, 5=0, 6=7, replacements 8") != 1:
            raise ValueError("Extended practice population changed")

    # Count whole trials and freeze screening exclusions. Removing difficult writers cannot pass.
    genuine, random = "False non-match", "Zero-effort false match"
    verify("cmu", "cmu.csv", "HARDWARE enrolled 51/51 (first three 51)",
           {genuine: (15889, 17850, 0), random: (9064, 892500, 0)}, "--all-pairs", "--check-owners")
    verify("cmu", "cmu.csv", "HARDWARE enrolled 51/51 (adaptive selection)",
           {genuine: (15818, 17850, 0), random: (9047, 892500, 0)}, "--adaptive", "--all-pairs", "--check-owners")
    verify("cmu", "cmu.csv", "HARDWARE enrolled 51/51, unusable 0, inconsistent 0",
           {genuine: (15818, 17850, 0), random: (42, 2550, 0)}, "--adaptive")
    verify("cmu", "cmu.csv", "HARDWARE enrolled 51/51 (extended selection)",
           {genuine: (15754, 17850, 0), random: (9011, 892500, 0)}, "--extended", "--all-pairs", "--check-owners")
    verify("signeeg", "signatures.zip", "STYLUS enrolled 64/70 (first three 29)",
           {genuine: (470, 556, 0), random: (0, 37268, 1152), "Imitation match": (0, 899, 17)},
           "--all-pairs")
    verify("signeeg", "signatures.zip", "STYLUS enrolled 29/70, unusable 3, inconsistent 38",
           {genuine: (291, 339, 0), random: (0, 1945, 56), "Imitation match": (0, 406, 14)})
    for start, rejected, accepted in ((1, 15889, 42), (4, 14569, 49), (48, 8963, 72)):
        verify("cmu", "cmu.csv", "HARDWARE enrolled 51/51, unusable 0, inconsistent 0",
               {genuine: (rejected, 17850, 0), random: (accepted, 2550, 0)}, "--cmu-start", str(start))
    verify("meu", "meu.zip", "KEYS enrolled 56/56, unusable 0, inconsistent 0",
           {genuine: (1103, 2688, 0), random: (268, 3080, 0)})


if __name__ == "__main__":
    main()
