# Historical reader diagnostics

The 18-message timing and cache fixture instruments the earlier WebView reader. From the historical checkout at `cda662e3d49ceee658d72a8f6a933e74bf7411ca` described in the [QA worktree guide](../qa/README.md), run:

```sh
python3 tools/reader-qa/prepare.py ../mail-historical-reader
cd ../mail-historical-reader
./gradlew -PreaderUiQa=true -PreaderUiQaValidation832e=true :app:assembleFossReaderUiQa
```

The resulting package is `app.smallthings.email.readerqa.validation832e`. For the current native reader, use the [isolated native instrumentation suite](../qa/README.md).
