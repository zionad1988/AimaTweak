#!/usr/bin/env python3
"""Generate PatchPatterns.java / verify signatures against a libapp.so.

Requires: pip install capstone

The SITES table is the 5.9.6 layout. For another app version, locate the same
nine instructions (they normally stay in the same order/relative layout),
update vaddr/original/new widths, then regenerate and verify.
"""
import argparse
import struct
import sys

try:
    from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
except ImportError:
    sys.exit("pip install capstone")


# (vaddr, original 4-byte word, patched 4-byte word, context instructions on each side, site orig mask)
SITES = [
    (0x176d13C, 0x97D1752B, 0xD2800000, 4, 0xFC000000),
    (0x176D158, 0x97D17524, 0xD2800000, 4, 0xFC000000),
    (0x176D174, 0x97D1751D, 0xD2800000, 4, 0xFC000000),
    (0x176D1B4, 0xF85E83A0, 0xF85F83A0, 6, 0xFFFFFFFF),
    (0x176D1EC, 0xD2800142, 0xD2800082, 4, 0xFFFFFFFF),
    (0x176D358, 0xF9450631, 0x00000000, 10, 0xFFC003FF),  # patched value derived at runtime
    (0x176D398, 0xD2800140, 0xD2800080, 4, 0xFFFFFFFF),
    (0x13E59A0, 0xF85C03A0, 0xF85A83A0, 6, 0xFFFFFFFF),
    (0x13E59DC, 0xD2800140, 0xD2800080, 4, 0xFFFFFFFF),
]


def mask_for(insn) -> int:
    mn = insn.mnemonic
    if mn == "bl":
        return 0xFC000000
    if mn == "b":
        return 0xFC000000
    if mn.startswith("b."):
        return 0xFF00001F
    if mn in ("cbz", "cbnz"):
        return 0xFF00001F
    if mn in ("tbz", "tbnz"):
        return 0xFFF8001F
    if mn in ("adrp", "adr"):
        return 0x9F00001F
    if mn in ("add", "sub") and "x27" in insn.op_str:
        return 0xFFC003FF
    if mn in ("ldr", "str") and "[" in insn.op_str and "#" in insn.op_str:
        return 0xFFC003FF
    if mn in ("mov", "movz", "movk"):
        return 0xFFE0001F
    return 0xFFFFFFFF


def pattern_for(data: bytes, md, site, n):
    start = site - n * 4
    end = site + (n + 1) * 4
    insns = list(md.disasm(data[start:end], start))
    if len(insns) != 2 * n + 1:
        raise ValueError(f"{site:#x}: expected {2*n+1} instructions, got {len(insns)}")
    vals, masks = [], []
    for insn in insns:
        vals.append(struct.unpack("<I", insn.bytes)[0])
        masks.append(0 if insn.address == site else mask_for(insn))
    return vals, masks


def find_unique(data: bytes, p):
    vals, masks, site_index = p
    anchor = next((i for i, m in enumerate(masks) if m == 0xFFFFFFFF), None)
    if anchor is None:
        return -1
    needle = struct.pack("<I", vals[anchor])
    matches = []
    pos = 0
    while True:
        i = data.find(needle, pos)
        if i < 0:
            break
        site = i - anchor * 4
        if site >= 0 and site + len(masks) * 4 <= len(data):
            ok = True
            for j, (v, m) in enumerate(zip(vals, masks)):
                cur = struct.unpack("<I", data[site + j * 4:site + j * 4 + 4])[0]
                if (cur & m) != (v & m):
                    ok = False
                    break
            if ok:
                matches.append(site + site_index * 4)
                if len(matches) > 1:
                    return -1
        pos = i + 1
    return matches[0] if len(matches) == 1 else -1


def emit_java(data: bytes, md) -> str:
    out = []
    out.append("package com.aima.tweak;\n")
    out.append("/**\n * Generated from a libapp.so by tools/gen_patterns.py.\n"
               " * Masks accept shifted object-pool/branch/mov immediates; site words\n"
               " * are checked against opcode/stack-slot masks before patching.\n */\n")
    out.append("final class PatchPatterns {\n")
    out.append("    static final class P {\n")
    out.append("        final int[] vals;\n        final int[] masks;\n        final int siteIndex;\n")
    out.append("        final int orig;\n        final int patched;\n        final int origMask;\n\n")
    out.append("        P(int[] vals, int[] masks, int orig, int patched, int origMask) {\n")
    out.append("            this.vals = vals; this.masks = masks; this.orig = orig;\n")
    out.append("            this.patched = patched; this.origMask = origMask;\n")
    out.append("            int idx = -1;\n")
    out.append("            for (int i = 0; i < masks.length; i++) {\n")
    out.append("                if (masks[i] == 0) { idx = i; break; }\n")
    out.append("            }\n            this.siteIndex = idx;\n        }\n    }\n\n")
    out.append("    static final P[] ALL = {\n")
    for site, orig, patched, n, orig_mask in SITES:
        vals, masks = pattern_for(data, md, site, n)
        out.append("        new P(new int[]{" + ", ".join(f"0x{v:08x}" for v in vals) + "},\n")
        out.append("              new int[]{" + ", ".join(f"0x{m:08x}" for m in masks) + "},\n")
        out.append(f"              0x{orig:08x}, 0x{patched:08x}, 0x{orig_mask:08x}),\n")
    out.append("    };\n\n    private PatchPatterns() {}\n}\n")
    return "".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("libapp", help="path to libapp.so")
    ap.add_argument("--output", "-o", help="write Java here (default stdout)")
    ap.add_argument("--verify", action="store_true", help="only verify all patterns are unique")
    args = ap.parse_args()

    data = open(args.libapp, "rb").read()
    md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
    patterns = []
    for site, _orig, _patched, n, _mask in SITES:
        vals, masks = pattern_for(data, md, site, n)
        site_index = next(i for i, m in enumerate(masks) if m == 0)
        patterns.append((vals, masks, site_index))

    if args.verify:
        ok = True
        for i, p in enumerate(patterns):
            pos = find_unique(data, p)
            print(f"site {i}: {'0x%x' % pos if pos >= 0 else 'NOT UNIQUE/FOUND'}")
            ok = ok and pos >= 0
        sys.exit(0 if ok else 1)

    text = emit_java(data, md)
    if args.output:
        open(args.output, "w", encoding="utf-8").write(text)
    else:
        print(text, end="")


if __name__ == "__main__":
    main()
