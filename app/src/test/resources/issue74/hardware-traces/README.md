# SM-X730 palm-rejection hardware trace fixture

`sm-x730.json` is the checked-in physical-device gate. Do not replace it with synthetic contact
data. Replay uses the calibrated 48 ms admission window: Pending contacts may roll back, while
Accepted motion is latched and cannot be retroactively undone by later shape growth.

1. In the debug build, perform exactly three normal single-finger gestures, three normal
   two-finger gestures, three palm/thenar BLOCK gestures, and three pinky-edge BLOCK gestures.
   For this fixture, do not use S Pen hover or contact: the goal is to exercise palm rejection
   without system-level stylus suppression.
2. Save the debug trace with:

   ```bash
   adb logcat -d -v raw LongNoteInkExperiment:D '*:S' > /tmp/issue74-logcat.txt
   ```

3. Create `labels.json`, mapping each finger-candidate trace stream id to `ALLOW_SINGLE`,
   `ALLOW_PINCH`, or `BLOCK`. Each `BLOCK` entry must include its physical-contact subtype.
   Stylus-only/hover streams are retained as auxiliary diagnostics and do not need labels.

   ```json
   {
     "101": "ALLOW_SINGLE",
     "102": "ALLOW_PINCH",
     "107": { "label": "BLOCK", "subtype": "palm" },
     "110": { "label": "BLOCK", "subtype": "pinky-edge" }
   }
   ```
4. Validate and convert the trace:

   ```bash
   python3 tools/device-test/issue74_trace.py collect \
     --logcat /tmp/issue74-logcat.txt \
     --labels labels.json \
     --device SM-X730 \
     --output app/src/test/resources/issue74/hardware-traces/sm-x730.json
   ```

The collector rejects any capture other than 3 `ALLOW_SINGLE`, 3 `ALLOW_PINCH`, 3 palm `BLOCK`,
and 3 pinky-edge `BLOCK` streams. `Issue74TraceReplayTest` always runs the schema fixture and
skips the separate SM-X730 hardware replay test with a clear message if this file is absent; it
never substitutes synthetic data for the hardware gate. Multi-pointer BLOCK contacts can be
rejected at pointer admission without suppressing already accepted members of the gesture.
