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
        } catch (e: JsonDataException) {
            Log.d(TAG, e, "Failed to parse JSON")
            null
        } catch (e: IOException) {
            Log.d(TAG, e, "Unexpected IOException")
            null
        }
    }
}
