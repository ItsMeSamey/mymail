package app.smallthings.email.mcp.fixture;

/** Test only. The implementation accepts only the fixed, same-signer fixture caller. */
interface ITestBroker {
    String invoke(int operation, @nullable String message);
}
