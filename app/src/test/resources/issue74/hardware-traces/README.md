# #74 SM-X730 hardware trace fixture

This directory intentionally has no checked-in hardware trace until the one-time physical
collection is complete. Do not replace it with synthetic contact data.

1. In the debug build, perform exactly five normal single-finger gestures, five normal
   two-finger gestures, five palm/thenar BLOCK gestures, and five pinky-edge BLOCK gestures.
   Prefer the BLOCK gestures while the S Pen is hovering or in contact.
2. Save the debug trace with:

   ```bash
   adb logcat -d -v raw LongNoteInkExperiment:D '*:S' > /tmp/issue74-logcat.txt
   ```

3. Create `labels.json`, mapping each finger-candidate trace stream id to `ALLOW_SINGLE`,
   `ALLOW_PINCH`, or `BLOCK`. Stylus-only/hover streams are retained as auxiliary diagnostics
   and do not need labels.
4. Validate and convert the trace:

   ```bash
   python3 tools/device-test/issue74_trace.py collect \
     --logcat /tmp/issue74-logcat.txt \
     --labels labels.json \
     --device SM-X730 \
     --output app/src/test/resources/issue74/hardware-traces/sm-x730.json
   ```

The collector rejects any capture other than 5 `ALLOW_SINGLE`, 5 `ALLOW_PINCH`, and 10 `BLOCK`
streams. `Issue74TraceReplayTest` automatically prefers this fixture over its schema-only fallback
and retains the same navigation-ownership assertions.
