# Unused locale resource source pruning: independent review

Source-cleared the exact stage `build/obsolete-pruning/unused-locale-source/manifest.json`, SHA-256 `7f9538e12122a968a22a0c77b8481df08b3530ee7896f51740e20dda7ec2b6a1`.

The finite change removes 46 obsolete string/plural IDs: 2,243 declarations from 216 existing resource XML files, totaling 231,486 source bytes. It deletes no locale file or directory. This is source cleanup: the inventory classifies these IDs as already unreachable in the measured optimized release. This review establishes no additional APK size saving.

## Independent verification

- Verified the frozen manifest and guarded inventory hashes, all 216 current source/original/prepared hashes and lengths, and the live-original snapshots.
- Verified all 63 overlapping files use the exact already-applied changelog afterimages. These predecessors are not interchangeable with the pre-changelog originals.
- Parsed every before/after XML document. Confirmed exactly the declared removals, identical retained XML tags/attributes/text/child structure, and identical nonblank bytes outside the removed declaration spans. Comments, headers, retained translations and unrelated resources remain intact; only blank sibling whitespace around deleted declarations can differ.
- Independently scanned 5,911 current source/config/resource files for exact resource names after excluding declarations. Found no remaining literal consumer.
- Independently scanned 1,987 staged Kotlin/Java/XML/build-resource files. The only nondeclaration matches were three archived preimages: import-export/import-before PasswordPromptDialogFragment, server/applied-backup NativeServerForm, and onboarding/welcome-permissions/before WelcomeScreen. None is a current active afterimage. The third archive appeared beyond the owner's earlier two-hit audit; the owner was notified to update supplemental evidence.
- Reviewed current resource-name API sites. The only getIdentifier sites are isolated visual-test helpers. Their connection-security/authentication name construction and welcome/import control names do not target these deleted IDs. Other bounded source hits obtain existing resource type/name information for attributes or view IDs. No production name-to-string/plural lookup was found in this scan.
- This bounded source proof does not assert that dependencies or the Android platform never use dynamic resource lookup. It does not authorize general resource-name collapse or removal of additional IDs.

## Application helper and boundaries

Read `apply.py`, SHA-256 `73e736d4ca6e1617c6649103593f614244ff7555e0661e959472ebc23d8f9c52`, and executed only its `--check` mode as UID 10533. It passed all 216 guards and the patch applicability check with applied=false. The helper pins the manifest, requires exact inputs/ownership, uses an exclusive receipt to prevent blind replay, preserves file modes, and records partial failure rather than silently retrying a partially applied operation.

Application is coordinated by root after the checkpoint. Re-run guards immediately before applying; any new source edits or changed prerequisites require review rather than overwriting. Atomic replacement is per file, not a single transaction spanning all 216 files.

No license, notice, provenance, authentication/client registration, account data, backup-format or runtime behavior source is modified by this finite stage. Resource linking/build and device behavior are not validated by this source review. No production application, Gradle build, device action, Git staging or commit was performed by this reviewer.

## Native B261 predecessor confirmation

Independently source-cleared the metadata-only successor attestation `build/obsolete-pruning/unused-locale-source/b261-successor-guard.json`, SHA-256 `33256400ec13820505502632abef13b902d5283c5e365590687eb7e72ab869f0`.

The exact B manifest `build/native-ui-retirement/integration-batch-b/manifest.json`, SHA-256 `e79ab9cd1e90d49ed851f9265be8b46b84eecdf699a2caec3f297c57451bc044`, has 261 final paths and 270 operations whose path union is the same 261 paths. Independently confirmed zero overlap with the 216 accepted locale paths, verified all 185 surviving B afterimage hashes (76 other paths are deletions), and found no mention of any of the 46 retired IDs in those B afterimages.

The original accepted locale manifest and helper hashes are unchanged; independently reverified all 216 staged before/after pairs and current predecessor hashes. No source rebase or new deletion scope is needed, and the locale patch does not overwrite a B path. Root must first finish the B checkpoint and release this successor, then rerun the unchanged helper's --check immediately before application. This confirmation performs no live source application, build or device action, and makes no additional APK-size claim.
