package app.smallthings.email.legacy.view

import android.content.Context
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance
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

/** Capture immutable window colors on the UI thread. The worker formats the canvas CSS for authored mail. */
internal class PassiveReaderPalette private constructor(
    private val colors: NativeColorScheme,
    private val dark: Boolean,
) {
    fun recipe() = ReaderProjectionRecipe(NativeMessageHtmlTheme.readerCanvas(colors, dark), null, dark, false)

    companion object {
        fun capture(context: Context): PassiveReaderPalette {
            val dark = context.nativeThemeIsDark()
            return PassiveReaderPalette(NativeUiAppearance.Default.resolveColorScheme(context, dark), dark)
        }
    }
}

/** A single initial passive dispatch can consume a worker copy. Viewport recovery uses the normal projection. */
internal class PassiveReaderProjection private constructor(
    private val source: String,
    private val generation: Long,
    private val recipe: ReaderProjectionRecipe,
    projected: String,
) {
    internal var projected: String? = projected
        private set

    fun take(source: String, recipe: ReaderProjectionRecipe): String? {
        val result = projected
        projected = null
        return result?.takeIf {
            this.source === source && this.recipe == recipe && generation == ReaderHtmlCache.shared.currentGeneration()
        }
    }

    companion object {
        fun prepare(source: String, generation: Long, recipe: ReaderProjectionRecipe, active: () -> Boolean): PassiveReaderProjection? {
            fun current() = active() && generation == ReaderHtmlCache.shared.currentGeneration()
            if (!current() || recipe.allowRemoteImages || recipe.generatedCss != null ||
                MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
            ) return null
            val projected = recipe.project(source) ?: return null
            return if (current()) PassiveReaderProjection(source, generation, recipe, projected) else null
        }
    }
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

        fun prepare(info: MessageViewInfo, trace: ReaderOpenQaTrace.Trace? = null, context: Context? = null) {
            synchronized(this) {
                if (retired) return
                result = null
            }
            val source = info.text ?: return
            if (generation != ReaderHtmlCache.shared.currentGeneration()) return
            val images = context?.let { ReaderImagePlan.prepare(it, info, generation, owner.recipe.allowRemoteImages) }
            val canProject = source.length <= ReaderHtmlCache.MAX_INPUT_CHARS &&
                !MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
            if (!canProject && images == null && (context == null || !ReaderImagePlan.eligible(info))) return
            val recipe = owner.recipe.copy(allowRemoteImages = info.hasExternalImages && owner.recipe.allowRemoteImages)
            trace?.mark("rich-project-worker-start")
            val displaySource = if (!recipe.allowRemoteImages && images != null) images.cacheOnlySource else source
            val projected = if (canProject) recipe.project(displaySource) else null
            trace?.mark("rich-project-worker-end")
            synchronized(this) {
                if (!retired) result = Prepared(info, displaySource, generation, recipe, projected, images)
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
        private val projected: String?,
        val images: ReaderImagePlan?,
    ) {
        fun forReader(source: String, recipe: ReaderProjectionRecipe): String? =
            projected.takeIf {
                this.source === source && this.recipe == recipe && generation == ReaderHtmlCache.shared.currentGeneration()
            }
    }
}
