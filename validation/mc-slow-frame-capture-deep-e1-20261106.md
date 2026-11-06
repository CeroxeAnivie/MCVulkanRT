# MC Slow Frame Capture DEEP E1

## Run

The hidden 2560x1600 DEEP suite completed with exit code 0 on `7.2.0-rc.3`, with DLSS_RR at 1280x800 and frame reuse disabled. The initial GPU peak was 0%. The Windows Job process-tree peak was 8.500 GB within the 10 GB cap. VSync was off; the benchmark requested unlimited FPS and logged the configured 260 FPS cap. No visible client window or foreground takeover was used.

## Motion

| Measurement | rc.3 matched DEEP C1 | Prefetch + slow-frame capture E1 | Change |
|---|---:|---:|---:|
| FPS | 98.05 | 106.23 | +8.34% |
| P95 | 23.193 ms | 23.111 ms | -0.35% |
| P99 | 36.881 ms | 34.716 ms | -5.87% |
| Frames above 33.333 ms | 22 | 19 | -3 |
| Frames above 50 ms | 1 | 5 | +4 |
| Maximum | not retained in C1 summary | 111.806 ms | not comparable |

This run improves FPS and the 33 ms tail against C1, but the count above 50 ms is worse. It is a sequential comparison, not ABBA; the result is a promising signal and still needs confirmation on the API-fixed candidate.

Additional RT results: valley 127.78 FPS, P95 12.425 ms; ridge 136.14 FPS, P95 11.587 ms. They are fixed-view measurements, not direct controls for the motion segment.

## Root-Cause Evidence

The motion recording contains API `UPDATE` submissions up to 88.339 ms (session 2, sequence 342), with further updates at 47.333 ms (sequence 33), 40.225 ms (1559), and 39.501 ms (344). The initial GPU sample was clean, and the submit table reports the 88 ms sample as completed and entered into the native frame path.

The corrected MC collector writes `lastSlowFrame`, but this run's native status reaches five slow-frame triggers while both slow-scope CSVs retain only session 3/4 sequence 1 startup/resize groups. There is no scope group for session 2 sequence 342. Therefore the long UPDATE's internal API stage remains unresolved; its 88 ms envelope cannot be attributed to resource staging or another child stage yet. The API agent is investigating why its `SubmissionSample` and slow-frame scope retention disagree.

## Artifacts

- Run log: `build/renderer-audit/7.2.0-rc.3/mc-slow-frame-capture-deep-e1/run.log`
- Diagnostics: `build/renderer-audit/7.2.0-rc.3/mc-slow-frame-capture-deep-e1/diagnostics/`
- Parsed diagnostics: `validation/rtxpt-720-evidence/rc3-mc-slow-frame-capture-deep-e1-analysis.json`
- MC compile, gametest compile, unit tests, and runtime verification passed after the collector/test change.
