package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot

internal data class ReaderProjectionRecipe(
    val canvasCss: String,
    val generatedCss: String?,
    val darkTheme: Boolean,
    val allowRemoteImages: Boolean,
) {
    fun project(source: String): String? =
        MessageHtmlThemeSlot.projectReader(source, canvasCss, allowRemoteImages) { checkNotNull(generatedCss) }
}

/** Immutable reader window values. No view, context or resolver is retained. */
internal class ReaderWorkerProjection private constructor(
    private val recipe: ReaderProjectionRecipe,
) {
    companion object {
        fun capture(context: Context, imagesAuthorized: Boolean): ReaderWorkerProjection {
            val dark = context.nativeThemeIsDark()
            return ReaderWorkerProjection(
                ReaderProjectionRecipe(
                    NativeMessageHtmlTheme.readerCanvas(context.nativeColorScheme(), dark),
                    generatedCss = null,
                    darkTheme = dark,
                    allowRemoteImages = imagesAuthorized,
                ),
            )
        }
    }

    private var activeSlot: Slot? = null
    private var retired = false

    @Synchronized
    fun newSlot(generation: Long): Slot? {
        if (retired) return null
        activeSlot?.retire()
        return Slot(this, generation).also { activeSlot = it }
    }

    @Synchronized
    fun retire() {
        retired = true
        activeSlot?.retire()
        activeSlot = null
    }

    class Slot(private val owner: ReaderWorkerProjection, private val generation: Long) {
        private var result: Prepared? = null
        private var retired = false

        fun prepare(info: MessageViewInfo, trace: ReaderOpenQaTrace.Trace? = null) {
            synchronized(this) {
                if (retired) return
                result = null
            }
            val source = info.text ?: return
            if (source.length > ReaderHtmlCache.MAX_INPUT_CHARS ||
                generation != ReaderHtmlCache.shared.currentGeneration() ||
                MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
            ) return
            val recipe = owner.recipe.copy(allowRemoteImages = info.hasExternalImages && owner.recipe.allowRemoteImages)
            trace?.mark("rich-project-worker-start")
            val projected = recipe.project(source) ?: return
            trace?.mark("rich-project-worker-end")
            synchronized(this) {
                if (!retired) result = Prepared(info, source, generation, recipe, projected)
            }
        }

        @Synchronized
        fun take(owner: ReaderWorkerProjection, generation: Long, info: MessageViewInfo): Prepared? {
            val candidate = result
            result = null
            return candidate?.takeIf {
                !retired && this.owner === owner && this.generation == generation &&
                    generation == ReaderHtmlCache.shared.currentGeneration() && it.info === info
            }
        }

        @Synchronized
        fun retire() {
            retired = true
            result = null
        }
    }

    class Prepared(
        val info: MessageViewInfo,
        private val source: String,
        private val generation: Long,
        private val recipe: ReaderProjectionRecipe,
        private val projected: String,
    ) {
        fun forReader(source: String, recipe: ReaderProjectionRecipe): String? =
            projected.takeIf {
                this.source === source && this.recipe == recipe && generation == ReaderHtmlCache.shared.currentGeneration()
            }
    }
}
