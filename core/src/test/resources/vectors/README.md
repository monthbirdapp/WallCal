# Test vector provenance

These files (`time.json`, `dst.json`, `allday.json`, `recurrence.json`) are copied
verbatim from the public conformance vector set at
https://github.com/monthbirdapp/device-calendar-core (`vectors/v0/`).

The 21 vectors here cover the time base and event model layers (zone conversion,
DST gap/overlap resolution, all-day exclusive-end spans, recurrence expansion).
The shadow-protocol and permissions vectors from the same set are not used by
this app yet; they will be added when those layers land.

`VectorTest.kt` evaluates all of them against this app's Kotlin implementation.
Identical fixtures passing in both the Node validator (`tools/validate.mjs` in
device-calendar-core) and here is the conformance guarantee: two independent
implementations must agree on the same fixtures.
