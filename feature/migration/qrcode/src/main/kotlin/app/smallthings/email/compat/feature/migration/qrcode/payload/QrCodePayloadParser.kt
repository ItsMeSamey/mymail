package app.smallthings.email.compat.feature.migration.qrcode.payload

import com.squareup.moshi.JsonDataException
import java.io.IOException
import app.smallthings.email.legacy.logging.Log

private const val TAG = "QrCodePayloadParser"

internal class QrCodePayloadParser(
    private val qrCodePayloadAdapter: QrCodePayloadAdapter,
) {
    /**
     * Parses the QR code payload as JSON and reads it into [QrCodeData].
     *
     * @return [QrCodeData] if the JSON was parsed successfully and has the correct structure, `null` otherwise.
     */
    fun parse(payload: String): QrCodeData? {
        return try {
            qrCodePayloadAdapter.fromJson(payload)
        } catch (_: JsonDataException) {
            Log.d(TAG, "Failed to parse QR settings JSON")
            null
        } catch (_: IOException) {
            Log.d(TAG, "Failed to read QR settings JSON")
            null
        }
    }
}
