package dev.skomlach.common.contextprovider

import android.app.Application
import android.content.Context
import androidx.annotation.RestrictTo
import androidx.startup.Initializer

/** AndroidX Startup needs a public constructor. Both library providers use this entry point. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal class AndroidContextInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        (context.applicationContext as? Application)?.let(AndroidContext::attachApplication)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
