# Changelog resource pruning review

Reviewer: council_resource_pruning. Result: source-cleared, not built or applied by this reviewer.

## Exact scope

Reviewed frozen stage build/apk-size-stage/resources/changelog-pruning/manifest.json,
SHA-256 f1de3021b148f7b6e211bffcfe64f588966df3c5b7cb44f47ac0432f52b6dfab.
The stage deletes 13 files and edits 63 resource XML files, removing 537 declarations
for 11 obsolete changelog string IDs. Net source reduction is 48,630 bytes.

## Independent checks

- All 76 current source preimages and staged before/after hashes and byte counts matched.
- Parsed every edited XML file. No remaining resource element, attribute, or value changed.
  A separate byte comparison confirmed every nonblank byte outside the selected string
  elements remains intact, including XML headers and comments.
- The removed keep.xml contains only the obsolete changelog raw wildcard/index roots.
- Current source searches found no runtime changelog or generated binding consumers.
  Remaining changelog references include provenance schemas, vendor documentation,
  and retained Python release-note generation tooling, outside application runtime.
- Retained Python release-note tooling can recreate raw files if explicitly invoked.
  Current Gradle and hidden workflow searches found no invocation; the shared script
  check only compiles those Python files. Tooling retirement is a separate scope.
- The three IDs declared by the two deleted layouts (change_text, version_name,
  version_date) have no other current source references.
- Independently inspected 143 cached AAR archives: none defines either deleted layout.
  This agrees with the author's earlier 142-archive overlay check.
- Reviewed actual candidate resource/shrinker reports and retained dynamic-resource
  caller analysis. This finite deletion does not rename retained resources or approve
  general resource-name collapse.
- No supported locale directory, active translated resource, legal asset, mail/storage
  format, OAuth registration, or public callback is modified by this stage.

## Measurement and limits

For candidate APK 2c684258bac27dca8f99a6fbc5af398cd0f364aeba5dc6cfdda9dcff90c951cf,
the two kept release raw resources contribute 119 + 171 = 290 compressed payload bytes.
The layouts and 11 string IDs were already absent after resource shrinking. Source
bytes removed must not be reported as incremental APK savings.

The owner's shrinker diagnostic classifies 3,043 unreachable entries (including
224 styleable declarations); this is not a measured before/after deletion count.

Fresh hash guards remain required when applying the stage. Central rebuild/resource
linking and actual final APK inspection remain pending. No tests, Gradle invocation,
installation, device interaction, source apply, Git staging or commit were performed
by this reviewer.
