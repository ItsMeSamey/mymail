package app.smallthings.email.core.android.testing.shadows

import android.graphics.Typeface
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLegacyTypeface

/**
 * Robolectric 4.17's legacy Typeface shadow models style but not API-28 font
 * weight, and its weighted create overload treats the weight as a style bitmask.
 * Model only that missing platform boundary; production validation stays unchanged.
 */
@Implements(Typeface::class)
class WeightAwareTypefaceShadow : ShadowLegacyTypeface() {
    @RealObject private lateinit var actualTypeface: Typeface
    private var explicitWeight: Int? = null

    @Implementation(minSdk = 28)
    protected fun getWeight(): Int = explicitWeight ?: if (actualTypeface.style and Typeface.BOLD != 0) 700 else 400

    // API28 reads native-populated mStyle directly in these final methods;
    // the legacy shadow keeps that information in its FontDesc instead.
    @Implementation
    protected fun isBold(): Boolean = actualTypeface.style and Typeface.BOLD != 0

    @Implementation
    protected fun isItalic(): Boolean = actualTypeface.style and Typeface.ITALIC != 0

    companion object {
        @JvmStatic
        @Implementation(minSdk = 28, methodName = "create")
        protected fun createWithWeight(family: Typeface?, weight: Int, italic: Boolean): Typeface {
            require(weight in 1..1000)
            val style = (if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) or
                (if (italic) Typeface.ITALIC else Typeface.NORMAL)
            return Typeface.create(family, style).also {
                Shadow.extract<WeightAwareTypefaceShadow>(it).explicitWeight = weight
            }
        }
    }
}
