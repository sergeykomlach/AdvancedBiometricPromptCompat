package dev.skomlach.common.contextprovider

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.lifecycle.MutableLiveData
import java.lang.reflect.Modifier
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidContextApiTest {
    @Test
    fun androidContextExposesOnlyTheOriginalPropertyGetters() {
        val expected = mapOf(
            "getActivity" to Activity::class.java,
            "getResumedActivityLiveData" to MutableLiveData::class.java,
            "getConfigurationLiveData" to MutableLiveData::class.java,
            "getAppConfiguration" to Configuration::class.java,
            "getSystemConfiguration" to Configuration::class.java,
            "getAppInstance" to Application::class.java,
            "getAppContext" to Context::class.java,
            "getAppLocale" to Locale::class.java,
            "getSystemLocale" to Locale::class.java
        )
        val methods = AndroidContext::class.java.declaredMethods.filter {
            Modifier.isPublic(it.modifiers) && !it.isSynthetic
        }
        assertEquals(expected, methods.associate { it.name to it.returnType })
        assertTrue(methods.all { it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) })
    }

    @Test
    fun applicationReferenceRetainsItsNoArgumentJvmMethod() {
        val method = ApplicationReference::class.java.getMethod("getOrNull")
        assertEquals(Any::class.java, method.returnType)
    }
}
