> Current verified result: native settings root and home captures passed and were reviewed. Actual Display leaf then crashed in production ReverbPreferenceCategory binding before capture; the settings owner is investigating, and Interaction remains held. Original-source comparison and broader UI/accessibility coverage remain pending. No inset defect or blanket parity is claimed.

# Visual verification status

The latest user direction is a Reverb reskin across the app, with home and the email list remaining familiar. This supersedes blanket upstream pixel identity. Review home/list structure against the same-source baseline; review other screens against the pinned native design, state behavior and accessibility.

See [Reverb guidance](REVERB_UI.md), [capture plan](visual-parity/HARNESS.md), [fixture matrix](visual-parity/fixtures.json) and [historical observations](visual-parity/manifest.json).

All 36 existing capture cases remain source-prepared, not compiled or run. Prioritize the populated email list and its rows. A real primary-home/navigation fixture is still missing; welcome/onboarding does not count as home. Old settings/server/reader captures are historical content and behavior evidence, not new-design pixel goldens.

The installed app.smallthings.email.debug is now personally used for manual Google testing. Do not run the current hardcoded harness against it, inspect its accounts, retry live sign-in, or alter its foreground/data. A separate isolated visual package/UID or emulator and reviewed package guards are prerequisites. Zero-account checks remain required and do not authorize reusing a personal install.

No accepted images or visual sign-off exist. Exact-window privacy/stability safeguards remain unchanged. Reference production at 2d881297d9005af4d8035d382f078d07aaa0e079 and existing source/build patches are retained; this acceptance update changes documentation only.
