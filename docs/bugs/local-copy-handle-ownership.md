# Local finding: copy handle ownership

Status: implementation and focused copy regressions verified; 10/10 tests passed.
This was independently found during avatar cleanup review. No upstream issue ID is assigned.

The old command opened the destination even when the source was unavailable and only
closed resources after both handles were acquired. A null or throwing destination open
therefore leaked an already-open source; an unavailable source could also unnecessarily
truncate an existing destination.

The command now acquires the source first and scopes every acquired handle to one
try/finally. Existing copy error mapping and quiet-close behavior are preserved. Focused
common tests cover unavailable handles, throwing open, successful copy, read/write/flush failure,
and close failure without skipping the other handle.

Source/bytecode inspection of the resolved kotlinx-io-core-jvm 0.9.1 adapter confirms
OutputStream.asSink creates an unbuffered OutputStreamSink whose write, flush and close
delegate directly to the underlying stream. Android/JVM filesystem implementations use
this adapter. The explicit flush remains before Success and is covered by a failure test.
Existing quiet-close semantics are retained; no stronger close-only-error, fsync, or
power-loss guarantee is claimed.

Verification completed: `:core:file:jvmTest --tests '*CopyCommand*'` passed CopyCommandOwnershipTest (8/8) and existing CopyCommandTest (2/2), with zero failures, errors or skips. Preserved XML:
- `build/termux/evidence/native-app-resume/core/file/TEST-app.smallthings.email.core.file.command.CopyCommandOwnershipTest.xml`
- `build/termux/evidence/native-app-resume/core/file/TEST-app.smallthings.email.core.file.command.CopyCommandTest.xml`

Council independently approved the applied ownership/flush source. This is actual passing-after evidence; no failing-before assertions ran because the baseline was environment-blocked, so no red→green claim is made. These copy-unit results do not verify avatar persistence, import or account-removal integration.
