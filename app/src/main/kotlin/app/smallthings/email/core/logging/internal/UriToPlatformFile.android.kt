package app.smallthings.email.core.logging.internal

import com.eygraber.uri.Uri
import com.eygraber.uri.toAndroidUri
import io.github.vinceglb.filekit.PlatformFile

internal fun uriToPlatformFile(uri: Uri): PlatformFile = PlatformFile(uri.toAndroidUri())
