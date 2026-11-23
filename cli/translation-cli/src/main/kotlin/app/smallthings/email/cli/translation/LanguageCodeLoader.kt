package app.smallthings.email.cli.translation

import app.smallthings.email.cli.translation.net.Language
import app.smallthings.email.cli.translation.net.Translation
import app.smallthings.email.cli.translation.net.WeblateClient
import app.smallthings.email.cli.translation.net.WeblateConfig

class LanguageCodeLoader(
    config: WeblateConfig = WeblateConfig(),
    private val client: WeblateClient = WeblateClient(config = config),
) {
    fun loadCurrentAndroidLanguageCodes(token: String, threshold: Double): List<String> {
        val languages = client.loadLanguages(token)
        val translations = client.loadTranslations(token)
        val languageCodeLookup = createLanguageCodeLookup(translations)

        return filterAndMapLanguages(languages, threshold, languageCodeLookup)
    }

    private fun createLanguageCodeLookup(translations: List<Translation>): Map<String, String> {
        return translations.associate { it.language.code to it.languageCode }
    }

    private fun filterAndMapLanguages(
        languages: List<Language>,
        threshold: Double,
        languageCodeLookup: Map<String, String>,
    ): List<String> {
        return languages.filter { it.translatedPercent >= threshold }
            .map {
                languageCodeLookup[it.code] ?: throw IllegalArgumentException("Language code ${it.code} is not mapped")
            }.sorted()
    }
}
