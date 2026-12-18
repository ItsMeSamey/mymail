package app.smallthings.email.legacy.ui.messageview

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.NativeTextInk
import org.smallthingz.ui.NativeSurfaceMaterial

class PlaceholderFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.empty_message_view, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindNativePalette(view)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.let(::bindNativePalette)
    }

    private fun bindNativePalette(view: View) {
        view.bindReaderPageBackground()
        view.findViewById<NativeXmlTextView>(R.id.message_view_empty_text)
            .bindNativeTextRole(NativeTextInk.MUTED)
    }
}

internal fun View.bindReaderPageBackground(
    dark: Boolean = context.nativeThemeIsDark(),
    fill: Int = NativeSurfaceMaterial.pageColor(context, dark),
) {
    val retained = background as? NativeWindowBackdrop
    if (retained == null) background = NativeWindowBackdrop(fill, dark) else retained.bind(fill, dark)
}
