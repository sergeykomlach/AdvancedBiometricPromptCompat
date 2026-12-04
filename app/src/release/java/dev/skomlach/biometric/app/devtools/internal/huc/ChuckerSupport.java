package dev.skomlach.biometric.app.devtools.internal.huc;

import okhttp3.OkHttpClient;

final class ChuckerSupport {
    static void addInterceptor(OkHttpClient.Builder client) {
        // Network inspection is available in debug variants.
    }
}
