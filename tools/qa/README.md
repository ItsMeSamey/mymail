# Visual and reader QA worktrees

Run `python3 tools/qa/prepare.py ../mail-qa` from the Mail clone. The script checks out the current commit in a new detached worktree and restores the historical fixtures from Git commit `44a313cc49671c7a10653888bd7e484b06f94bd4`. A shallow clone needs that commit in its local history. The script checks the reconstructed fixture paths, resource namespace and file bytes before applying the QA build configuration.

Run these Gradle tasks from the prepared worktree.

| QA package | Build |
| --- | --- |
| Reader launcher with 17 synthetic EMLs | `./gradlew -PreaderUiQa=true :app:assembleFossReaderUiQa` |
| Visual fixtures and their instrumentation APK | `./gradlew -PvisualQa=true :app:assembleFossVisual :app:assembleFossVisualAndroidTest` |
| Optimized reader benchmark candidate and companion | `./gradlew -PreleaseReaderCohort=true -PreaderPerfArm=c194candidate :app:assembleFossBenchmarkDelivery :app:assembleFossBenchmarkDeliveryAndroidTest` |

The visual worktree uses its own test suite and manifest. Standard Mail instrumentation stays in the product checkout. For the diagnostic reader application with timing hooks and the cache fixture, see [reader validation](../reader-qa/README.md).
