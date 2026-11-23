package app.smallthings.email.legacy.ui.messageview

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeBackdropBinding
import smallthingz.ui.components.NativeTextRole

class PlaceholderFragment : Fragment() {
    private var backdrop: NativeBackdropBinding? = null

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
        val ui = view.context.reverbUiEnvironment()
        val retained = backdrop
        if (retained == null) backdrop = ui.appearance.backdrops.attachPage(view, ui.colors)
        else ui.appearance.backdrops.bindPage(retained, ui.colors)
        view.findViewById<NativeXmlTextView>(R.id.message_view_empty_text)
            .bindNativeTextRole(NativeTextRole.MUTED)
    }

    override fun onDestroyView() {
        backdrop = null
        super.onDestroyView()
    }
}
