package com.aima.tweak;

/**
 * Best-effort force-enable of the sensor/unlock capability gates.
 *
 * Three Dart call sites return a bool from a vehicle-config check:
 *   - more-settings "感应解锁" entry visibility
 *   - unlock settings page (customDistance support)
 *   - home preview sensor quick action
 *
 * Replacing the `bl` with Dart `true` bypasses those UI/config checks. The
 * vehicle still has to accept the BLE command; this cannot add missing hardware
 * or firmware support. If any signature is not unique the whole sensor patch is
 * skipped, leaving the tab patch result untouched.
 */
final class SensorPatcher {
    private SensorPatcher() {}

    static boolean apply(byte[] data) {
        int[] positions = new int[SensorPatchPatterns.ALL.length];
        for (int i = 0; i < SensorPatchPatterns.ALL.length; i++) {
            SensorPatchPatterns.P p = SensorPatchPatterns.ALL[i];
            int pos = findUnique(data, p);
            if (pos < 0) {
                Module.log("sensor patch: pattern " + i + " not unique/found");
                return false;
            }
            int cur = readInt(data, pos);
            if ((cur & p.origMask) != (p.orig & p.origMask)
                    && (cur & p.origMask) != (p.patched & p.origMask)) {
                Module.log("sensor patch: site " + i + " unexpected bytes 0x"
                        + Integer.toHexString(cur));
                return false;
            }
            positions[i] = pos;
        }
        for (int i = 0; i < positions.length; i++) {
            writeInt(data, positions[i], SensorPatchPatterns.ALL[i].patched);
        }
        Module.log("sensor patch: 3/3 gates forced true");
        return true;
    }

    private static int findUnique(byte[] data, SensorPatchPatterns.P p) {
        int anchor = -1;
        for (int i = 0; i < p.masks.length; i++) {
            if (p.masks[i] == 0xFFFFFFFF) {
                anchor = i;
                break;
            }
        }
        if (anchor < 0) return -1;
        int anchorVal = p.vals[anchor];
        int matches = 0;
        int found = -1;
        for (int off = 0; off + 4 <= data.length; off += 4) {
            if (readInt(data, off) != anchorVal) continue;
            int site = off - anchor * 4;
            if (site < 0 || site + p.masks.length * 4 > data.length) continue;
            boolean ok = true;
            for (int j = 0; j < p.masks.length; j++) {
                int cur = readInt(data, site + j * 4);
                if ((cur & p.masks[j]) != (p.vals[j] & p.masks[j])) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                matches++;
                found = site + p.siteIndex * 4;
                if (matches > 1) return -1;
            }
        }
        return matches == 1 ? found : -1;
    }

    private static int readInt(byte[] d, int off) {
        return (d[off] & 0xff)
                | ((d[off + 1] & 0xff) << 8)
                | ((d[off + 2] & 0xff) << 16)
                | ((d[off + 3] & 0xff) << 24);
    }

    private static void writeInt(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >>> 8);
        d[off + 2] = (byte) (v >>> 16);
        d[off + 3] = (byte) (v >>> 24);
    }
}
