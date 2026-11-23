package app.smallthings.email.legacy.mail.oauth;


import java.io.IOException;

import app.smallthings.email.legacy.mail.LegacyMailLib;
import app.smallthings.email.legacy.mail.filter.Base64;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.JsonDataException;
import com.squareup.moshi.Moshi;
import app.smallthings.email.legacy.logging.Log;


/**
 * Parses Google's Error/Challenge responses
 * See: https://developers.google.com/gmail/xoauth2_protocol#error_response
 */
public class XOAuth2ChallengeParser {
    private static final String TAG = "XOAuth2ChallengeParser";

    public static final String BAD_RESPONSE = "400";


    public static boolean shouldRetry(String response, String host) {
        String decodedResponse = Base64.decode(response);

        if (LegacyMailLib.isDebug()) {
            Log.v(TAG, "Challenge response: %s", decodedResponse);
        }

        try {
            Moshi moshi = new Moshi.Builder().build();
            JsonAdapter<XOAuth2Response> adapter = moshi.adapter(XOAuth2Response.class);
            XOAuth2Response responseObject = adapter.fromJson(decodedResponse);
            if (responseObject != null && responseObject.status != null &&
                    !BAD_RESPONSE.equals(responseObject.status)) {
                return false;
            }
        } catch (IOException | JsonDataException e) {
            Log.e(TAG, e, "Error decoding JSON response from: %s. Response was: %s", host, decodedResponse);
        }

        return true;
    }
}
