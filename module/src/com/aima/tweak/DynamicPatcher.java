package com.aima.tweak;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Best-effort patcher for app versions other than 5.9.6.
 *
 * It extracts the *installed* APK's own libapp.so, locates the nine patch
 * points with masked instruction signatures (object-pool/branch/mov
 * immediates are allowed to move), verifies every signature is unique,
 * applies the patch and probes the result. If any step fails it returns
 * null and the caller leaves the original library alone.
 *
 * This cannot make an arbitrary changed Dart UI patchable; it only makes
 * the module version-agnostic for builds where the tab code is the same.
 */
final class DynamicPatcher {
    private static final String TAG = "AimaTweak";
    private static final String LIB_ENTRY = "lib/arm64-v8a/libapp.so";
    private static final String PATTERN_VERSION = "1";
    private static final long FAIL_COOLDOWN_MS = 24L * 60 * 60 * 1000;

    private DynamicPatcher() {}

    static String patch(Context ctx, int versionCode) {
        if (ctx == null) return null;
        File dir = new File(ctx.getCodeCacheDir(),
                "aima_dyn_" + versionCode + "_" + PATTERN_VERSION);
        File fail = new File(dir, ".fail");
        if (fail.isFile()
                && System.currentTimeMillis() - fail.lastModified() < FAIL_COOLDOWN_MS) {
            Module.log("dynamic patch: cached unsupported for version " + versionCode);
            return null;
        }
        String result = patchInternal(ctx, versionCode, dir);
        try {
            if (result == null) {
                if (dir.isDirectory() || dir.mkdirs()) fail.createNewFile();
            } else {
                fail.delete();
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static String patchInternal(Context ctx, int versionCode, File dir) {
        File lib = new File(dir, "libapp.so");
        File ok = new File(dir, ".ok");
        try {
            if (ok.isFile() && lib.isFile()) {
                if (Module.probeLoad(ctx, lib.getAbsolutePath())) {
                    Module.log("reusing dynamic patched lib: " + lib);
                    return dir.getAbsolutePath();
                }
                // A stale/corrupt dynamic copy: rebuild it.
                ok.delete();
                lib.delete();
            }
        } catch (Throwable t) {
            Module.log("dynamic marker check failed", t);
        }

        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Module.log("cannot create dynamic patch dir: " + dir);
                return null;
            }
            File tmp = new File(dir, "libapp.tmp");
            if (!extractInstalledLib(ctx, tmp)) {
                Module.log("dynamic patch: installed libapp.so not found in APK");
                return null;
            }

            byte[] data = readAll(tmp);
            if (data == null) {
                Module.log("dynamic patch: read failed");
                return null;
            }

            // Sensor-unlock capability gates are independent of the tab layout.
            // Apply them first; if the tab patterns later fail for a new build,
            // the sensor-only patch is still usable.
            boolean sensorPatched = SensorPatcher.apply(data);

            int[] positions = new int[PatchPatterns.ALL.length];
            int[] patchValues = new int[PatchPatterns.ALL.length];
            boolean tabPatched = true;
            for (int i = 0; i < PatchPatterns.ALL.length; i++) {
                PatchPatterns.P p = PatchPatterns.ALL[i];
                int pos = findUnique(data, p);
                if (pos < 0) {
                    Module.log("dynamic patch: pattern " + i + " not unique/found");
                    tabPatched = false;
                    break;
                }
                int cur = readInt(data, pos);
                if ((cur & p.origMask) != (p.orig & p.origMask)
                        && (cur & p.origMask) != (p.patched & p.origMask)) {
                    Module.log("dynamic patch: site " + i + " unexpected bytes 0x"
                            + Integer.toHexString(cur));
                    tabPatched = false;
                    break;
                }
                positions[i] = pos;
                patchValues[i] = p.patched;
                if (i == 5) {
                    // The fifth label load (site+9 words) is "我的". Reuse its pool
                    // offset so the second tab label follows object-pool relocation.
                    int myInsn = readInt(data, pos + 9 * 4);
                    if ((myInsn & 0xFFC00000) != 0xF9400000) {
                        Module.log("dynamic patch: site 5 target is not an LDR");
                        return null;
                    }
                    int imm12 = (myInsn >> 10) & 0xFFF;
                    int siteInsn = readInt(data, pos);
                    patchValues[i] = (siteInsn & 0xFFF003FF) | (imm12 << 10);
                    Module.log("dynamic patch: my-label pool offset -> 0x"
                            + Integer.toHexString(imm12));
                }
            }
            if (tabPatched && !saneLayout(data, positions)) {
                Module.log("dynamic patch: matched sites are not in a sane layout");
                tabPatched = false;
            }
            if (tabPatched) {
                for (int i = 0; i < PatchPatterns.ALL.length; i++) {
                    writeInt(data, positions[i], patchValues[i]);
                }
                Module.log("dynamic patch: tabs -> 2 entries");
            }
            if (!tabPatched && !sensorPatched) {
                Module.log("dynamic patch: no usable patch for this build");
                return null;
            }

            // Atomic-ish replace.
            if (lib.exists()) lib.delete();
            if (!writeAll(tmp, data, lib)) {
                Module.log("dynamic patch: write failed");
                return null;
            }
            tmp.delete();
            lib.setReadable(true, false);
            lib.setExecutable(true, false);

            if (!Module.probeLoad(ctx, lib.getAbsolutePath())) {
                Module.log("dynamic patch: probe load failed");
                lib.delete();
                return null;
            }
            ok.createNewFile();
            Module.log("dynamic patch applied: version=" + versionCode
                    + " lib=" + lib);
            return dir.getAbsolutePath();
        } catch (Throwable t) {
            Module.log("dynamic patch failed", t);
            return null;
        }
    }

    private static boolean saneLayout(byte[] data, int[] p) {
        // Sites 0..6 are in one constructor, in ascending order and close together.
        for (int i = 0; i < 6; i++) {
            if (p[i + 1] <= p[i]) return false;
        }
        if (p[6] - p[0] > 0x1000 || p[6] - p[0] < 0x80) return false;
        // The three skipped calls must all target the same PageRoutes.buildPage
        // function, otherwise we would null out the wrong calls.
        int t0 = branchTarget(p[0], readInt(data, p[0]));
        int t1 = branchTarget(p[1], readInt(data, p[1]));
        int t2 = branchTarget(p[2], readInt(data, p[2]));
        if (t0 != t1 || t1 != t2) return false;
        // Sites 7/8 are the two bottom-bar list entries.
        if (p[8] <= p[7] || p[8] - p[7] > 0x100) return false;
        return true;
    }

    private static int branchTarget(int pc, int insn) {
        int imm26 = insn & 0x03FFFFFF;
        if ((imm26 & 0x02000000) != 0) imm26 |= ~0x03FFFFFF;
        return pc + (imm26 << 2);
    }

    private static int findUnique(byte[] data, PatchPatterns.P p) {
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
        int foundSite = -1;
        // Instructions are 4-byte aligned in the AOT snapshot.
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
                foundSite = site + p.siteIndex * 4;
                if (matches > 1) return -1;
            }
        }
        return matches == 1 ? foundSite : -1;
    }

    private static boolean extractInstalledLib(Context ctx, File dst) {
        ZipFile zip = null;
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            List<File> apks = new ArrayList<>();
            if (ai.sourceDir != null) apks.add(new File(ai.sourceDir));
            if (ai.splitSourceDirs != null) {
                for (String s : ai.splitSourceDirs) {
                    if (s != null) apks.add(new File(s));
                }
            }
            for (File apk : apks) {
                if (!apk.isFile()) continue;
                zip = new ZipFile(apk);
                ZipEntry entry = zip.getEntry(LIB_ENTRY);
                if (entry == null) {
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (e.getName().endsWith("/libapp.so")) {
                            entry = e;
                            break;
                        }
                    }
                }
                if (entry == null) {
                    zip.close();
                    zip = null;
                    continue;
                }
                InputStream in = zip.getInputStream(entry);
                FileOutputStream out = new FileOutputStream(dst);
                byte[] buf = new byte[128 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                in.close();
                out.close();
                zip.close();
                dst.setReadable(true, false);
                dst.setExecutable(true, false);
                return dst.length() > 1024;
            }
        } catch (Throwable t) {
            Module.log("extract installed lib failed", t);
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static byte[] readAll(File f) {
        FileInputStream in = null;
        try {
            long len = f.length();
            if (len <= 0 || len > 512L * 1024 * 1024) return null;
            byte[] data = new byte[(int) len];
            in = new FileInputStream(f);
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) {
                off += n;
            }
            return off == data.length ? data : null;
        } catch (Throwable t) {
            Module.log("readAll failed", t);
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean writeAll(File src, byte[] data, File dst) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(dst);
            out.write(data);
            out.flush();
            return dst.length() == src.length();
        } catch (Throwable t) {
            Module.log("writeAll failed", t);
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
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
