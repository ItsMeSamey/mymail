# Managing strings and languages

Mail uses Android string and plural resources. English is the source language. Edit the appropriate XML file under `app/src/main/res/values/` and read the string through `R.string`, for example `context.getString(R.string.welcome_message, userName)`. Locale-specific resources live in the corresponding `values-*` directories. [Android localization guide](https://developer.android.com/guide/topics/resources/localization)

Keep an existing resource key for a spelling, punctuation or grammar correction. When the meaning changes, add a new key, update its callers and remove the old key from the source and translated files. Build Mail to catch references to a removed key. When reviewing imported translations, check placeholder order and plural forms, particularly the `many` and `other` forms for Czech, Lithuanian and Slovak.

## Changing the packaged languages

The historical translation coverage thresholds for adding and removing languages are 70% and 60%. Review coverage when deciding to change the supported set. Mail's picker and Android package use these checked-in files.

1. Edit `supported_languages` in `app/src/main/res/values/arrays_general_settings_values.xml`. The empty first item selects the system language.
2. For a new picker choice, add its code to `language_values` and its label at the corresponding index in `language_entries` in `arrays_general_settings_strings.xml`. Preserve the display-name order.
3. Run `python3 scripts/mail-locales.py --print-filters` to generate the matching Android locale filters. Copy the declaration into `app/build.gradle.kts`.
4. Run `python3 scripts/mail-locales.py` to check the package filters and the alignment of picker values and labels.

Android uses qualifiers such as `en-rGB` for region-specific resources. The corresponding picker value is `en_GB`. Existing codes also include Android's historical Hebrew identifier `iw`. [Android language codes](https://developer.android.com/guide/topics/resources/localization#LocaleCodes)
