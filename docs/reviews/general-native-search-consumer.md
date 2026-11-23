# General settings native search: independent app-consumer review

Source-cleared the nine-file stage `build/native-ui-completion-stage/settings-search/manifest.json`, SHA-256 `b5e18be26a5e6b5c22d9b575ad5247233fec1e1163d84472aa6f54ff9c977306`, for the app-consumer scope below. This is a source review, not a build, test execution, runtime, visual-parity, or shared-toolbar approval.

## Evidence and scope

- Independently verified all nine staged preimage and afterimage hashes. The General settings XML prerequisite is the settings-general staged afterimage `0907e5ac9abb13592768ef94c9e39e87cae445afc186b8a10e034c2fe74e12d0`; the search XML afterimage is `347508e4f6a3a1cd5828e0418583506e3a9d7266a4c2886e63142fda4948be9c`. Apply in dependency order and recheck hashes.
- Parsed and compared all 70 General XML nodes: only the old search metadata attribute namespace/names change. Preference keys, titles, summaries, entries, values and hierarchy remain unchanged; no duplicate preference keys were found.
- Read the index, history, Activity, results fragment, menu, resource declarations and six proposed regression tests. Compared matching and history behavior with the retained SearchPreference 2.7.3 bytecode evidence.
- Inspected the staged GeneralSettingsFragment release guards, the shared NativeSearchView contract, the platform backup manifest and settings exporter boundary. Shared NativeMailToolbar/Menu integration remains the navigation council's separate scope.

## App-consumer findings

No remaining source blocker was found in this finite scope.

Indexing reads XML metadata without creating Preference instances or writing settings. It preserves summary suppression, entries, nearest screen targets and breadcrumbs. Current ReverbPreferenceCategory headings are treated as non-actionable categories rather than dead result destinations. Disabled font configuration and release debug preferences exclude their whole descendant subtrees. Result navigation validates key/screen against the available index again before opening a destination, with an additional explicit release debug guard.

Matching retains the former locale-aware fuzzy consecutive-character bonus, threshold above 0.3, stable score ordering and ten-result limit. History retains the private preferenceSearch/history_size/history_N keys, five-entry order, duplicate behavior and explicit clearing, without touching unrelated stored values. The stage adds no network, telemetry or mail-content access. The app manifest has allowBackup=false; account/settings export reads its settings storage and declared setting descriptions, not the separate search-history preference file.

The Activity retains query state in saved state, uses a tagged search back-stack entry, restores expansion before the query, and pops search through MenuItem collapse. Search-result navigation occurs only while FragmentManager state is writable; cancellation does not change settings or mail drafts. Query listeners and result-row callbacks are detached when their owning UI is destroyed. These are reviewed source paths; their actual back/rotation/menu behavior still needs focused runtime verification with the shared toolbar.

The review found and the owner fixed one concrete localization regression: the replacement Clear history label initially lost the original library's German translation. The final stage includes values-de/native_settings_search.xml with the exact original “Verlauf löschen” text; independently compared it against the cached original AAR. Default/en text remains Clear history. Existing notices/licenses are unchanged.

## Remaining validation

The six new index/history regression tests were inspected but not executed by this reviewer. They cover release filtering, disabled-font exclusion, metadata/screen mapping and read-only indexing, fuzzy matching/result bounds, old history ordering and safe clearing. They do not establish Activity recreation/back-stack or actual native menu behavior. Root should run the appropriate finite checks and isolated-device back/search/result/rotation checks after applying the independently reviewed shared toolbar and General settings prerequisites. No personal app data should be used for synthetic tests.

No production source was applied, no Gradle build or device action was run, and no Git staging or commit was performed by this reviewer. The coordinating parent owns application and commits.
