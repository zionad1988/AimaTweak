# tools/gen_patterns.py

Regenerate `module/src/com/aima/tweak/PatchPatterns.java` from a `libapp.so`.

Requirements:

```bash
python3 -m pip install capstone
```

Usage:

```bash
python3 tools/gen_patterns.py /path/to/libapp.so > module/src/com/aima/tweak/PatchPatterns.java
```

The script contains the nine 5.9.6 virtual addresses and the mask rules used by the
runtime matcher. For a different app version, first locate the corresponding nine
instructions (they usually remain in the same order), update the `SITES` table, then
run the script and verify the generated patterns match exactly once:

```bash
python3 tools/gen_patterns.py --verify /path/to/new/libapp.so
```

Never commit a `libapp.so` extracted from a proprietary application.
