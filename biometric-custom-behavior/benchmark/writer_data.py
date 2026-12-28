"""Local deterministic splits of public pen traces. Only process the two timed UNIPEN series."""
import hashlib
import re
import tarfile
from collections import defaultdict

from handwriting import plucoll

UNIPEN = '7be855532b981c73973764e2fec196ffd0b910c0fb672144d8976e8ba9c0c22a'


def check_split(*groups):
    seen = set()
    for group in groups:
        if not group or seen.intersection(group):
            raise ValueError('Empty or overlapping writer split')
        seen.update(group)


def split_words(records, reserve=36):
    if reserve not in (36, 60):
        raise ValueError('Invalid enrollment budget')
    unique = {}
    for label, points in records:
        unique.setdefault(label, points)
    if len(unique) < reserve + 24:
        return None
    words = list(unique.values())
    return words[:reserve], words[reserve:reserve + (len(words) - reserve) // 24 * 24]


def segments(index, stream, scale, *, text=False):
    # Category 6 uses zero-based, inclusive stream ranges. A trailing air stream
    # must not add contact time. Inner air samples advance the clock only.
    fields = re.split(rb'^\.PEN_(DOWN|UP)[ \t]*\n', stream, flags=re.M)
    streams = list(zip(fields[1::2], fields[2::2], strict=True))
    if text:
        # In the continuous-text series an empty pen marker has no stream number.
        streams = [(kind, rows) for kind, rows in streams if rows.strip()]
    last = -1
    for line in index.splitlines():
        if not line.startswith(b'.SEGMENT WORD '):
            continue
        if text and re.search(rb'[:,]', line.split()[2]):
            continue  # Shared strokes and non-contiguous ranges are not complete word traces.
        match = re.fullmatch(rb'\.SEGMENT WORD\s+(\d+)(?:-(\d+))?\s+\S+\s+"(.+)"\s*', line)
        if not match:
            raise ValueError('Unexpected word boundary')
        a, b = int(match[1]), int(match[2] or match[1])
        if not last < a <= b < len(streams):
            raise ValueError('Overlapping or invalid pen stream')
        last = b
        if text and (streams[a][0] != b'DOWN' or streams[b][0] != b'DOWN'):
            continue
        time, stroke, points = 0, -1, []
        for kind, rows in streams[a:b + 1]:
            if kind == b'DOWN':
                stroke += 1
            for row in rows.strip().splitlines():
                if not row.strip() or row.startswith(b'.'):
                    continue
                x, y = map(int, row.split())
                if kind == b'DOWN':
                    if not points:
                        start = time
                    points.append((x * scale, y * scale, time - start, stroke))
                time += 10
        yield match[3].decode('latin-1').casefold(), points


def external(path):
    sources, indices = {}, []
    with tarfile.open(path, 'r|gz') as archive:
        for member in archive:
            name = member.name
            if not member.isfile() or not re.search(r'/(?:data/6|include)/(?:hpp|cec)/', name):
                continue
            if member.size > 8_000_000:
                raise ValueError('Oversized file')
            data = archive.extractfile(member).read()
            if '/data/6/' in name:
                indices.append(data)
            else:
                key = name.split('/include/')[-1].encode('ascii')
                if key in sources:
                    raise ValueError('Duplicate include')
                sources[key] = data
    cohorts = defaultdict(list)
    writers = set()
    for index in indices:
        files = re.findall(rb'^\.INCLUDE\s+(\S+)', index, re.M)
        doc, = [name for name in files if name.endswith(b'.doc')]
        dpi = {b'hpp/hpb2.doc': 500, b'hpp/hpb3.doc': 1000, b'cec/ced2.doc': 1270}[doc]
        source, = [sources[name] for name in files if b'/data/' in name]
        key, = re.findall(rb'^\.WRITER_ID[ \t]+([^\n]+)', source, re.M)
        if not key.strip() or key.strip() in writers:
            raise ValueError('Duplicate writer')
        writers.add(key.strip())
        # Five units/mm, same scale as PluColl.
        cohorts[dpi].append(list(segments(index, source, 5 * 25.4 / dpi, text=dpi == 1270)))
    if {k: len(v) for k, v in cohorts.items()} != {500: 14, 1000: 18, 1270: 35}:
        raise ValueError('Incomplete UNIPEN cohort')
    return cohorts


def plucoll_groups(path, study):
    authors = defaultdict(lambda: defaultdict(list))
    for owner, prompt, role, points in plucoll(path, study=study, sessions=True):
        authors[owner][prompt].append((role, points))
    for prompts in authors.values():
        if list(prompts) != list(range(len(prompts))):
            raise ValueError('Incomplete vocabulary')
    return authors


def verify(path, expected):
    with path.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != expected:
            raise ValueError('Unexpected archive')
