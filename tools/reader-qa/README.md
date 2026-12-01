# Synthetic reader validation

From a Mail clone with Git history, run `python3 tools/reader-qa/prepare.py ../mail-reader-validation`. This prepares the current committed app and the diagnostic fixtures in a separate detached worktree. The preparation script obtains the published fixture sources from commit `44a313cc49671c7a10653888bd7e484b06f94bd4` and verifies the reconstructed files.

In the prepared worktree, run `./gradlew -PreaderUiQa=true -PreaderUiQaValidation832e=true :app:assembleFossReaderUiQa`. The resulting `app.smallthings.email.readerqa.validation832e` package includes the reader timing hooks and 18 synthetic EMLs. Its launcher exercises authored HTML, plain text, RTL, CID isolation, inline cards and cache replay. The manifest excludes Internet permission, the OAuth activities and the external MCP service.

For the ordinary 17-fixture reader QA launcher, visual instrumentation and optimized reader benchmark, use the [QA worktree instructions](../qa/README.md).
