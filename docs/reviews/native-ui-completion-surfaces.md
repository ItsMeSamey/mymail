# Native UI completion: surface council review

Independent source review, 2026-11-23. Production source was read only. No Gradle build, tests, device actions, account access, sign-in attempt, screenshot or visual comparison was performed. The earlier sheet review remains in ui-surfaces.md.

## Reader header and recipient consumers — source clear with prerequisites

Reviewed reader-material-retirement manifest SHA-256 24a36c53943141d43abdd1f17da8189c79b2905028b30cf5ad389da79d0b6f98 (six writes, two unchanged guards) and final recipient-material-retirement manifest 2e0a157ef4d357897c0701dc9d7783ab9dcf159c6fc0c0b241246c734e17fe22 (eleven writes, three unchanged guards), under build/reverb-ui-stage. All specified afterimages, live preimages and guard hashes matched during review.

The reader changes preserve the MessageHeader callbacks, account name/color/visibility source, FontSizes calls and existing constraints. RecipientNamesView changes only declared TextView types; fitting, CharSequence assignment, count and RTL algorithms remain the existing implementation. BottomBaselineTextView retains its last-line baseline override. NativeReaderAccountBadge uses the pinned settingsChoices NativeGroupLayout, draws its measured surface off-hierarchy, and retains a single inert text/accessibility owner. Actual group create, immediate palette, measure/layout/draw and configuration APIs were read; the backing group does not join the input hierarchy or create a second accessibility target.

The recipient consumer delta keeps layout attributes, IDs, text and Java callback/data logic intact. Its existing test change is only a helper cast/import; no test execution is claimed. Contact-photo/token-layout/dropdown-owner sources are unchanged guards.

One concrete issue was corrected: the initial NativeRecipientChrome replacement obtained an eight-attribute TypedArray and built a ControlPalette on every unchanged token/highlight draw. The final source restores the original retained TypedValue scalar color probe and exceptional fallback, using the app-owned theme R.attr.colorSurface. Final NativeRecipientChrome SHA-256: a1d4e3fe52a3b8f2f5360a5afd52d55834c9b2d521128ff39efcc047e24f167f. This removes the introduced ordinary draw allocation; no measured performance claim is made.

**Shared text source prerequisite satisfied:** the complete final NativeXmlTextView source c0b0d5826361950fda34a889882865e77df1618ac439c8c74130c29a60a62559, manifest d7fc78e4c416404123e028f2dd4766cc58cca18c540573eeb3bb027c48ef4f0d, was independently reread for these consumers after the core-controls council cleared it. It preserves XML attributes, rich CharSequence/spans, selection, real TextView layout/baseline, external FontSizes/typeface/color/spacing, and redirects native metric refresh before final measurement. Final locale intent, inherited direction/focus and style-color precedence corrections address the shared findings.

The exact header and recipient consumer manifests were rechecked and all preimages, afterimages and guards still match. A bounded scan found no inherited applyPalette calls on these text adapters; future XML-aware rebinding must use bindNativePalette. The native text stage, graph edges and recipient theme-api stage still need guarded integration together. No remaining source blocker is identified for this exact consumer set; compilation, tests and device/visual checks remain unexecuted.

## Import OAuth and native resources — source clear

Reviewed build/native-ui-completion-stage/import-export/oauth-manifest.json SHA-256 3e07d3e184c3e120f2888f565a253cd34d9d50e16d153971108dd76f0f35c680 and qr-manifest.json 8a6e216ac2601d605dded025b7d58dde2366983f3f969d6b882172ed0e99adf0. All listed preimages and afterimages matched.

OAuthFlowActivity afterimage 469dcc88743851e0c4b89012a40384856610ac9fe6165a8896d8d7b238fbd6ad replaces presentation while retaining AuthViewModel initialization, account lookup, state handler, result-consumption sequence, launch intent and saved progress key. The existing BaseActivity setup supports direct setContentView; the native content supplies its toolbar and safe system/cutout/IME insets. Scrollable content, retained native button targets, role typography and polite error announcements are present.

The actual pinned NativeCircularProgress implementation was read. Visibility and host lifecycle stop its frame job, onDestroy cancels the owned scope, system animation scale is honored, and its accessibility node reports indeterminate progress. These source checks do not establish OAuth browser return or successful authentication on a device.

PasswordPromptDialogFragment afterimage 0f3dd939cd9f49f3f2aa959549ba386350ac484f11420a0dc897ada713316e72 differs from the prior reviewed 891eaa16… source only in its app-owned visibility icon binding. Existing logical-owner guards, positive-only result, responsive actions and draft handling remain intact. Both icon XMLs retain source/license comments; Show/Hide labels still track the action. QR manifest afterimage 022ca5df93e6d8d6865cd6472e4ec7fb235640ff784cedf83a6b76a73e8d6019 removes only the forced Material dark theme. BaseActivity applies the effective application theme before super.onCreate.

Obsolete resource deletion closure and ID preservation are the import owner’s separate audit, not independently approved by this record.

## Finite theme API ownership — source clear

Reviewed build/native-ui-retirement/theme-api/manifest.json SHA-256 93aa2ed5e635ef1606abc1ad78965b66dbcefe340e295c4eeca30d13df6c9fb4. All three before/after hashes and the unchanged legacy colors.xml guard matched.

The module namespace is app.smallthings.email.core.ui.theme.api. NativeTheme.kt changes Material R references to this module’s R with the same attribute names, lookup order, indices, numeric literals and fallback values. It adds 43 color attributes and 15 reference-valued typography attributes, covering every replaced lookup; the direct dependency becomes AppCompat. No RGB resource value is modified.

Compared the declarations with cached Material 1.14.0 AAR values: 57 explicitly formatted declarations match exactly; colorOnBackground was an unformatted declaration and is now color-valued, consistent with its unchanged getColor consumer. The app-owned names preserve resource identity at the merge boundary; no conflicting local duplicate declaration was found. AAPT/resource linking remains unexecuted.

This finite verdict does not review the separate thin XML theme replacement, shared adapter implementation, complete Material dependency retirement, or actual rendered color/geometry parity. The reviewed source is suitable for guarded integration and compilation only after its stated prerequisites.
