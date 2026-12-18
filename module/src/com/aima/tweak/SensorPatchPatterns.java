package com.aima.tweak;

/**
 * 5.9.6 sensor-unlock capability gates (best effort).
 * Each site is a Dart `bl` returning a bool; it is replaced by `mov x0,#0x20`
 * (Dart true). Context masks allow branch/object-pool/mov immediates to shift.
 */
final class SensorPatchPatterns {
    static final class P {
        final int[] vals;
        final int[] masks;
        final int siteIndex;
        final int orig;
        final int patched;
        final int origMask;

        P(int[] vals, int[] masks, int orig, int patched, int origMask) {
            this.vals = vals;
            this.masks = masks;
            this.orig = orig;
            this.patched = patched;
            this.origMask = origMask;
            int idx = -1;
            for (int i = 0; i < masks.length; i++) {
                if (masks[i] == 0) { idx = i; break; }
            }
            this.siteIndex = idx;
        }
    }

    static final P[] ALL = {
        // +0xcc307c
        new P(new int[]{0xa90005f0, 0xd1053c1e, 0xf87e7abe, 0xd63f03c0, 0xf90001e0, 0x97fff58c, 0x362000a0, 0xaa1603e0, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0},
              new int[]{0xffffffff, 0xffffffff, 0xffc003ff, 0xffffffff, 0xffffffff, 0x00000000, 0xfff8001f, 0xffe0001f, 0xffe0001f, 0xffffffff, 0xffffffff},
              0x97fff58c, 0xd2800400, 0xfc000000),
        // +0xdf4d80
        new P(new int[]{0xf9448042, 0x94361894, 0xf9400fb0, 0xf90001f0, 0x97f8cd7c, 0xaa0003e1, 0xf85f83a0, 0xb840f002, 0x8b1c8042},
              new int[]{0xffc003ff, 0xfc000000, 0xffc003ff, 0xffffffff, 0x00000000, 0xffe0001f, 0xffffffff, 0xffffffff, 0xffffffff},
              0x97f8cd7c, 0xd2800400, 0xfc000000),
        // +0x13e8ddc
        new P(new int[]{0xf9401770, 0x6b10001f, 0x54000081, 0x91407362, 0xf9462442, 0x941e487d, 0xf9400bb0, 0xf90001f0, 0x97e35e34, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0x941e4fbd, 0x17fffff1, 0xa9bf79fd, 0xaa0f03fd, 0xd10061ef},
              new int[]{0xffc003ff, 0xffffffff, 0xff00001f, 0xffc003ff, 0xffc003ff, 0xfc000000, 0xffc003ff, 0xffffffff, 0x00000000, 0xffe0001f, 0xffffffff, 0xffffffff, 0xfc000000, 0xfc000000, 0xffffffff, 0xffe0001f, 0xffffffff},
              0x97e35e34, 0xd2800400, 0xfc000000),
    };

    private SensorPatchPatterns() {}
}
