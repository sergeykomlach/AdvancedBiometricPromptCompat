"""Local Aalto replay using KVC Desktop counts and comparison structure."""
import argparse
from pathlib import Path
import re
from zipfile import ZipFile

import numpy as np

from aalto_typing import FILES, InvalidRecording, sentence_sections
from kvc_typing import (ENROLL, N_PAIRS, OWNERS, PROBES, QUOTAS, SESSIONS, TARGETS,
                        backgrounds, compare, metrics, sentence, trials)


def _groups(stream):
    if stream.readline().split(b"\t")[:3] != [b"PARTICIPANT_ID", b"AGE", b"GENDER"]:
        raise ValueError("Unexpected metadata")
    result = {}
    for line in stream:
        writer, age, gender, _ = line.split(b"\t", 3)
        if not writer.isdigit() or not age.isdigit() or writer in result:
            raise ValueError("Invalid metadata")
        if 10 <= int(age) <= 79 and gender in (b"female", b"male"):
            band = np.searchsorted([13, 17, 26, 35, 44, 79], int(age))
            result[writer] = 2 * band + int(gender == b"female")
    return result


def cohort(source):
    remaining = QUOTAS.copy()
    malformed = 0
    seen = set()
    references, cells, sessions = [], [], []
    with ZipFile(source) as archive:
        meta = archive.getinfo("Keystrokes/files/metadata_participants.txt")
        if meta.file_size > 30_000_000:
            raise ValueError("Oversized metadata")
        with archive.open(meta) as stream:
            groups = _groups(stream)
        for member in archive.infolist():
            match = re.fullmatch(r"Keystrokes/files/([0-9]+)_keystrokes\.txt", member.filename)
            if not match:
                continue
            writer = match[1].encode("ascii")
            if writer in seen or member.file_size > 2_000_000:
                raise ValueError("Duplicate or oversized participant")
            seen.add(writer)
            if len(seen) <= FILES:
                continue
            cell = groups.get(writer)
            if cell is None or not remaining[cell]:
                continue
            try:
                with archive.open(member) as stream:
                    parsed = sentence_sections(stream, writer)
            except InvalidRecording:
                parsed = None
            if parsed is None or parsed[1] or len(parsed[0]) != SESSIONS:
                malformed += 1
                continue
            # Freeze the split before assessing any matcher or label.
            records = sorted(parsed[0].values(), key=lambda rows: min(p[0] for p in rows))
            if len(references) < 96:
                references.append(sentence(records[0]))
                continue
            sessions.extend(sentence(rows) for rows in records)
            cells.append(cell)
            remaining[cell] -= 1
            if len(cells) % 2500 == 0:
                print("enrolled", len(cells), "scanned", len(seen), flush=True)
            if not remaining.any():
                break
    if remaining.any() or len(sessions) != OWNERS * SESSIONS:
        raise ValueError("Incomplete desktop cohort")
    print("rejected whole malformed recordings", malformed, flush=True)
    return references, np.asarray(cells), sessions


def replay(jar, source):
    references, cells, sessions = cohort(source)
    print("groups", np.bincount(cells).tolist(), "session lengths empty/short/full",
          np.bincount([0 if not len(x) else 1 if len(x) < 50 else 2 for x in sessions],
                      minlength=3).tolist(), flush=True)
    pairs = trials(cells).reshape(N_PAIRS, 2)
    values = compare(jar, sessions, pairs, backgrounds(references))
    own = np.tile(np.arange(3 * PROBES) < PROBES, OWNERS)
    print("owners", OWNERS, "pairs", len(pairs), "genuine", own.sum(), "other", (~own).sum())
    print("method, AUC %, EER %, actual FMR % / FNMR % near", np.array(TARGETS) * 100)
    for name, scores in values.items():
        mean = scores.reshape(-1, ENROLL).mean(1)
        auc, eer, points = metrics(own, mean)
        print(name, round(100 * auc, 4), round(100 * eer, 4),
              np.round(np.asarray(points) * 100, 4).tolist())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("archive", type=Path)
    args = parser.parse_args()
    replay(args.jar, args.archive)
