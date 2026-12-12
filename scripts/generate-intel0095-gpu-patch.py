#!/usr/bin/env python3
"""Generate a compact overlay for the pinned Intel 0095 TFLite GPU graph."""

import argparse
from collections import Counter
import hashlib
from pathlib import Path
import struct


ASSETS = Path(__file__).resolve().parents[1] / 'biometric-custom-face-tf/src/main/assets/tf_bio'
STOCK = ASSETS / 'intel0095_float32.tflite'
PATCH = ASSETS / 'intel0095_gpu_prelu.patch'
STOCK_SHA256 = '0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0'
PRELU = 54


class FlatBuffer:
    def __init__(self, data):
        self.data = data

    def int_at(self, offset):
        return struct.unpack_from('<i', self.data, offset)[0]

    def short_at(self, offset):
        return struct.unpack_from('<H', self.data, offset)[0]

    def field(self, table, index):
        vtable = table - self.int_at(table)
        entry = 4 + index * 2
        relative = self.short_at(vtable + entry) if entry < self.short_at(vtable) else 0
        return table + relative if relative else 0

    def scalar(self, table, index):
        offset = self.field(table, index)
        return self.int_at(offset) if offset else 0

    def vector_offset(self, table, index):
        offset = self.field(table, index)
        return offset + self.int_at(offset) if offset else 0

    def vector(self, table, index, indirect=False):
        start = self.vector_offset(table, index)
        if not start:
            return []
        offsets = range(start + 4, start + 4 + 4 * self.int_at(start), 4)
        return [self.int_at(offset) + (offset if indirect else 0) for offset in offsets]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def generate(stock):
    require(hashlib.sha256(stock).hexdigest() == STOCK_SHA256, 'Unexpected original Intel model hash')
    model = FlatBuffer(stock)
    root = model.int_at(0)
    opcodes = model.vector(root, 1, indirect=True)
    graph, = model.vector(root, 2, indirect=True)
    buffers = model.vector(root, 4, indirect=True)
    tensors = model.vector(graph, 0, indirect=True)
    operators = model.vector(graph, 3, indirect=True)
    input_uses = Counter(tensor for op in operators for tensor in model.vector(op, 1))
    buffer_uses = Counter(model.scalar(tensor, 2) for tensor in tensors)
    metadata_buffers = set(model.vector(root, 5)) | {
        model.scalar(metadata, 1) for metadata in model.vector(root, 6, indirect=True)
    }

    writes = {}
    tail = bytearray()
    for op in operators:
        if model.scalar(opcodes[model.scalar(op, 0)], 3) != PRELU:
            continue
        activation_index, slope_index = model.vector(op, 1)
        require(len(model.vector(op, 2)) == 1, 'Expected one PReLU output')
        activation = model.vector(tensors[activation_index], 0)
        require(len(activation) == 4 and activation[-1] > 1, 'Expected multichannel NHWC input')
        channels = activation[-1]
        slope = tensors[slope_index]
        element_type = model.field(slope, 1)
        require(not element_type or stock[element_type] == 0, 'Expected FLOAT32 slope')
        require(model.vector(slope, 0) == [1, 1, 1], 'Expected broadcast scalar slope')
        require(not model.vector(slope, 7), 'Unexpected dynamic slope shape')
        buffer_index = model.scalar(slope, 2)
        require(input_uses[slope_index] == buffer_uses[buffer_index] == 1 and buffer_index not in metadata_buffers,
                'Expected an unshared slope buffer')
        data = model.vector_offset(buffers[buffer_index], 0)
        require(model.int_at(data) == 4, 'Expected a single Float32 coefficient')
        coefficient = stock[data + 4:data + 8]
        shape_field = model.vector_offset(slope, 0) + 12
        buffer_field = model.field(buffers[buffer_index], 0)
        require(shape_field not in writes and buffer_field not in writes, 'Overlapping FlatBuffer updates')

        # TFLite Buffer.data aligns its payload to 16 bytes after the vector length.
        tail.extend(b'\0' * (-(len(stock) + len(tail) + 4) % 16))
        vector_start = len(stock) + len(tail)
        tail.extend(struct.pack('<I', channels * len(coefficient)))
        tail.extend(coefficient * channels)
        writes[shape_field] = channels
        writes[buffer_field] = vector_start - buffer_field

    require(len(writes) == 2 * 48, 'Expected exactly 48 scalar PReLUs')
    candidate = bytearray(stock)
    patch = bytearray()
    for offset, value in sorted(writes.items()):
        struct.pack_into('<I', candidate, offset, value)
        patch.extend(struct.pack('<II', offset, value))
    candidate.extend(tail)
    patch.extend(tail)
    return patch, candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='Validate the checked-in overlay without writing it')
    args = parser.parse_args()
    patch, candidate = generate(STOCK.read_bytes())
    if args.check:
        require(PATCH.read_bytes() == patch, 'GPU overlay differs from the deterministic output')
    else:
        PATCH.write_bytes(patch)
    print(f'GPU overlay: {len(patch)} bytes, SHA-256 {hashlib.sha256(patch).hexdigest()}')
    print(f'Patched model: {len(candidate)} bytes, SHA-256 {hashlib.sha256(candidate).hexdigest()}')


if __name__ == '__main__':
    main()
