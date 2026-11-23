# Test helper provenance

MainDispatcherHelper and its existing tests originate from
components/ui/testing/src/commonMain/kotlin/app/smallthings/email/components/ui/testing/coroutines/MainDispatcherHelper.kt
and the corresponding commonTest file in inherited commit 2d881297d9005af4d8035d382f078d07aaa0e079.

The implementation and test bodies are unchanged; only their package declarations were moved to core.testing.
The applicable license is retained verbatim in LICENSE.MainDispatcherHelper (copied from LICENSE).

This module supplies test utilities only. Production application modules must not depend on it.
