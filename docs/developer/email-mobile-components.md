# Email Mobile Components

Mail uses Thunderbird Mobile Components for outcomes and logging. The platform BOM pins their compatible versions. The catalog declares `libs.tb.mobile.components.core.outcome`, `libs.tb.mobile.components.core.logging.core`, `libs.tb.mobile.components.core.logging.file`, and the host-test logging artifact. [Version catalog](../../gradle/libs.versions.toml)

The app consumes the published component artifacts through `:app`. Shared Android Views come from SmallThingz Native UI. [Native UI dependency](../../third_party/native-ui/README.md)
