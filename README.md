# Email

Email is an Android mail client fork with application ID `app.smallthings.email`.
It uses SmallThingz Native UI and Android Views while retaining the mail engine,
account storage, OAuth/client identity profiles, and compatible settings import/export.

All build variants use version `0.1.0` and internal version code `4`.

## Build

Use JDK 21 and the Android SDK in the connected cloud development environment.
The application module is `app-email`:

```sh
./gradlew -PunsignedDebug=true :app-email:assembleFossDebug
```

Add `-PoptimizeDebug=true` to enable code and resource shrinking for the debug APK.
Use the existing dependency cache and resource limits described in [AGENTS.md](AGENTS.md).
DC/RD is a physical-device testing connection, not a build environment.

Build the affected modules and run focused tests for changed behavior. Keep account
data and settings formats compatible. Test fixtures must use an isolated application
ID; do not clear or replace personal account data.

## Development references

- [Agent and project instructions](AGENTS.md)
- [Native UI source pin](third_party/native-ui/README.md)
- [MCP interface](docs/MCP.md)
- [Historical verification records](docs/verification/)

Verification records apply only to their recorded source revision and variant.
They do not establish that the current checkout has been built or tested.

## License and provenance

The existing [LICENSE](LICENSE) and [NOTICE](NOTICE) remain in force. Dependencies
retain their own licenses and attribution. See [source provenance](docs/FORK_PROVENANCE.md).
