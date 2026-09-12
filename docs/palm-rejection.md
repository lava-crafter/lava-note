# Touch navigation and palm rejection

`PalmInputPolicy` provides conservative contact checks. `PalmNavigationIntent` adds
per-pointer contact history; `TouchNavigationController` confirms motion before applying
viewport changes. The scrollbar uses the same contact checks and motion confirmation.

- Ordinary navigation requires 32 ms of contact settling and 32 ms after first crossing
  touch/pinch slop. These windows overlap. The acceptance frame establishes a new baseline;
  buffered movement is never replayed. Subsequent pan/zoom frames are applied immediately.
- A clean, completed single-finger flick can start inertia on UP even if confirmation has
  not completed, or acceptance was the last MOVE. It requires actual MOVE displacement,
  8–120 ms duration, at least max(4 × touch slop, 32 px) travel, at least
  max(100 × touch slop, 800 px/s) speed, and at least 90% path straightness. Contact
  instability, multiple pointers, cancellation and two-finger-only mode veto this fallback.
  Normal fling limits still apply; the pending displacement is never replayed.
- Broad or abruptly collapsing contacts get a longer 120 ms settling interval. Broad,
  stable fingers can still navigate. Rapid expansion, or collapse followed by expansion,
  during the first 180 ms rejects the stream until all pointers lift.
- Each contact is tracked by pointer ID, including batched historical samples. Missing
  historical contact axes do not count as zero-size measurements. Elongation checks require
  a nonzero minor axis from the same touch/tool ellipse.
- Single-finger pan/fling, two-finger pan/pinch (including a stationary anchor finger),
  and the optional two-finger-scroll mode remain supported. Tap/long-press events are not
  deferred or replayed by this guard. Toolbar and other Compose click handlers are unchanged.
- Stylus input bypasses confirmation. There is no additional cooldown after S Pen hover;
  Samsung's existing system suppression is not the basis of the contact heuristics.
- Late Android cancellation and late definitive palm evidence still abort the transaction.
  This remains a fallback; the regression tests require captured palm streams to be rejected
  before any viewport movement. See [Android cancellation semantics](https://developer.android.com/develop/ui/views/touch-and-input/stylus-input/advanced-stylus-features#palm-rejection).

Validation uses the unmodified `issue74/hardware-traces/sm-x730.json`: six intentional
single/pinch streams and seven palm/pinky-edge streams. All BLOCK streams must avoid
viewport movement and fling. The 418 historical ALLOW contact samples must
also continue to pass the static policy. Geometry/transaction-only tests explicitly set
confirmation time to zero; separate tests exercise confirmation and short flicks.

The parameter sweep on this capture (not a universal device benchmark) found:

| Confirmation | Intentional gestures retained | BLOCK streams activating | BLOCK streams visibly moving |
| --- | --- | --- | --- |
| 16 ms | 6/6 | 2/7 | 2/7 |
| 24 ms | 6/6 | 1/7 | 0/7 |
| 32 ms (default) | 6/6 | 1/7 | 0/7 |
| 40 ms | 6/6 | 0/7 | 0/7 |
| 48 ms (previous) | 6/6 | 0/7 | 0/7 |

32 ms leaves some margin above the observed 24 ms boundary. At 24/32 ms, one pinky-edge
stream reaches the baseline-only acceptance frame, then is rejected before any movement.
40 ms is the conservative option if even that transient interaction start is undesirable.
Event delivery and the baseline-only frame add to the configured duration; subtracting
16 ms from the setting does not guarantee exactly 16 ms lower display latency. The
quickest captured deliberate swipe lasted 105 ms; faster flick coverage is synthetic and
needs fresh physical testing.

The thresholds are heuristics, not a universal classifier. The captured Samsung samples
do not cover all hand postures or touch controllers. A new physical check should include
fast flicks, slow drags, firm finger presses, taps/long presses, one stationary pinch finger,
rapid pointer replacement, the scrollbar, and knuckle-first palm placement with the pen
outside hover range. Compare both accidental movement and intentional gesture latency.
