/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

@file:JvmSynthetic

package dev.skomlach.common.contextprovider

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import androidx.lifecycle.MutableLiveData
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.LocaleHelper
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

object AndroidContext {
    private val resumedActivities = ResumedActivityState<Activity>()
    private val resumedActivityMutableLiveData = MutableLiveData<Activity?>()
    private val configurationRelay = AtomicReference<Configuration?>(null)
    private val configurationMutableLiveData = MutableLiveData<Unit>(null)

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            updateConfiguration(newConfig)
        }

        override fun onLowMemory() {}
    }
    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            updateConfiguration(activity.resources.configuration)
        }

        override fun onActivityStarted(activity: Activity) {}

        override fun onActivityResumed(activity: Activity) {
            resumedActivities.resume(activity)
            publishResumedActivity()
            updateConfiguration(activity.resources.configuration)
        }

        override fun onActivityPaused(activity: Activity) {
            removeResumedActivity(activity)
        }

        override fun onActivityStopped(activity: Activity) {
            removeResumedActivity(activity)
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
            removeResumedActivity(activity)
        }
    }

    // Accessed only by ApplicationReference's serialized initialization callback.
    private var componentCallbacksRegistered = false
    private var activityCallbacksRegistered = false
    private val applicationReference = ApplicationReference(
        resolve = platformApplicationLookup(),
        onAvailable = ::registerApplicationCallbacks,
        onError = { LogCat.logException(it, "AndroidContext") }
    )

    val activity: Activity?
        get() = withApplicationCallbacks { resumedActivities.current }

    val resumedActivityLiveData: MutableLiveData<Activity?>
        get() = withApplicationCallbacks { resumedActivityMutableLiveData }

    val configurationLiveData: MutableLiveData<Unit>
        get() = withApplicationCallbacks { configurationMutableLiveData }

    var appConfiguration: Configuration? = null
        get() = configurationRelay.get() ?: appContext.resources.configuration
        private set

    var systemConfiguration: Configuration? = null
        get() = Resources.getSystem().configuration
        private set

    @JvmSynthetic
    internal fun attachApplication(application: Application) {
        applicationReference.getOrNull(application)
    }

    val appInstance: Application?
        get() = applicationReference.getOrNull()

    val appContext: Context
        get() = appInstance ?: throw RuntimeException("Application is NULL")

    val appLocale: Locale
        get() = LocaleHelper.getDefault(appContext)

    val systemLocale: Locale
        get() = LocaleHelper.systemLocale(appContext)

    private inline fun <T> withApplicationCallbacks(read: () -> T): T {
        // A lifecycle property can be the first access in a process without Startup.
        // Keep the observable available even if Application is not ready yet.
        applicationReference.getOrNull()
        return read()
    }

    private fun registerApplicationCallbacks(application: Application) {
        // Application synchronizes both registration APIs. Register on the caller's thread:
        // waiting for Main here can deadlock the first access during object initialization.
        // Keep each step idempotent if a later step fails and the next access retries it.
        if (!componentCallbacksRegistered) {
            application.registerComponentCallbacks(componentCallbacks)
            componentCallbacksRegistered = true
        }
        if (!activityCallbacksRegistered) {
            application.registerActivityLifecycleCallbacks(activityCallbacks)
            activityCallbacksRegistered = true
        }
        updateConfiguration(application.resources.configuration)
    }

    private fun updateConfiguration(configuration: Configuration) {
        val snapshot = Configuration(configuration)
        val previous = configurationRelay.getAndSet(snapshot)
        if (previous == null || previous.diff(snapshot) != 0) {
            configurationMutableLiveData.postValue(Unit)
        }
    }

    private fun removeResumedActivity(activity: Activity) {
        resumedActivities.remove(activity)
        publishResumedActivity()
    }

    private fun publishResumedActivity() {
        // Application delivers lifecycle callbacks on Main. Publish synchronously so a
        // rapid resume/pause cannot leave LiveData holding an already paused Activity.
        val current = resumedActivities.current
        if (resumedActivityMutableLiveData.value !== current) {
            resumedActivityMutableLiveData.value = current
        }
    }
}

/** Last resort for processes where no Application has been supplied. */
// Only for processes without a supplied or cached Application. Both lookups tolerate blocked access.
@SuppressLint("PrivateApi")
@JvmSynthetic
internal fun platformApplicationLookup(
    findCurrentApplication: () -> Method = {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")
    }
): () -> Application? {
    val currentApplicationMethod: Method? by lazy {
        runCatching(findCurrentApplication).getOrNull()
    }
    val initialApplicationMethod: Method? by lazy {
        runCatching {
            Class.forName("android.app.AppGlobals").getMethod("getInitialApplication")
        }.getOrNull()
    }

    fun invoke(method: Method?): Application? =
        runCatching { method?.invoke(null) as? Application }.getOrNull()

    return { invoke(currentApplicationMethod) ?: invoke(initialApplicationMethod) }
}
