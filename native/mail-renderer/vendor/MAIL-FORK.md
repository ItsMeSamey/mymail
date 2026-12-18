This is the MPL-2.0 Stylo 0.24.0 source published on crates.io. Its crate
SHA-256 was `bcaf37ee278f57db8274561000dd859cb94d82871fbfde34bbf3045914855376`.
It records upstream commit `32359dc3f17780ee269980cb7a3a7f8597a1dc0e`.

This fork restricts generated declaration parsers and cascade dispatch to
the native mail view's CSS properties. It also restricts which at-rules the
stylesheet parser recognizes. Update `properties/mail_properties.py`
when exposing additional CSS through the Android renderer. Shorthand parsers
validate the full value before storing the longhands used by Android. Invalid
declarations are discarded immediately. The reader omits developer-console
diagnostics, browser usage counters and stylesheet source-map metadata.

The immutable document indexes primary element rules, nested selectors and
cascade layers. It skips mutation invalidation, generated boxes, scoped
and container rules, and definitions for fonts, animations and printing.
