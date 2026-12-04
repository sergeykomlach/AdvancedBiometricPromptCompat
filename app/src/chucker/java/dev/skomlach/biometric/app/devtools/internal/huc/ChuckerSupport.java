package dev.skomlach.biometric.app.devtools.internal.huc;

import com.chuckerteam.chucker.api.ChuckerInterceptor;
import dev.skomlach.common.contextprovider.AndroidContext;
import okhttp3.OkHttpClient;

final class ChuckerSupport {
    static void addInterceptor(OkHttpClient.Builder client) {
        client.addInterceptor(new ChuckerInterceptor(AndroidContext.INSTANCE.getAppContext()));
    }
}
