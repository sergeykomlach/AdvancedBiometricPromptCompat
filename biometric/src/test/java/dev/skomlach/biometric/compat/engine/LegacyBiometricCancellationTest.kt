package dev.skomlach.biometric.compat.engine

import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.BIOMETRIC_INITIALIZATION_TIMEOUT_MS
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.HostMode
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.WindowMode
import dev.skomlach.biometric.compat.VerifiedFrameworkFingerprintUiOwners
import dev.skomlach.biometric.compat.canRetryWithUntypedSystemPrompt
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.onTerminalFailure
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.impl.AuthSessionState
import dev.skomlach.biometric.compat.impl.AuthenticationUiBackend
import dev.skomlach.biometric.compat.impl.LegacyFingerprintUi
import dev.skomlach.biometric.compat.impl.LegacyFingerprintUiStage
import dev.skomlach.biometric.compat.impl.PendingAuthStart
import dev.skomlach.biometric.compat.impl.planSilentAuthStage
import dev.skomlach.biometric.compat.impl.resolveAuthenticationUiOwner
import dev.skomlach.biometric.compat.impl.resumeCompatPermissionRetry
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LegacyBiometricCancellationTest {

    @Test fun directAuthenticationWithoutCryptoCannotClaimProviderCryptoOrHardwareBinding() {
        val method = BiometricMethod.FINGERPRINT_API23
        val module = RecordingModule(method.id)
        val results = RecordingLegacyListener()
        withTestModules(mapOf(BiometricModuleKey.hardware(method) to module)) {
            for (providerResult in listOf(BiometricCryptoObject(),
                BiometricCryptoObject(cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")))) {
                LegacyBiometric.authenticate(null, null, listOf(BiometricType.BIOMETRIC_FINGERPRINT), results, null)
                module.listener!!.onSuccess(module.tag(), providerResult)
            }
            assertEquals(2, results.successes.size)
            results.successes.forEach {
                assertNull(it.cryptoObject)
                assertEquals(dev.skomlach.biometric.compat.CryptoSecurityLevel.NONE, it.cryptoSecurityLevel)
            }
        }
    }

    @Test fun trustFailureReleasesDirectRequestBeforeListenerRetries() {
        val method = BiometricMethod.FINGERPRINT_API23
        val module = RecordingModule(method.id)
        val results = object : RecordingLegacyListener() {
            fun start() = LegacyBiometric.authenticate(null, null, listOf(BiometricType.BIOMETRIC_FINGERPRINT), this, null)
            override fun onFailure(result: AuthenticationResult) {
                super.onFailure(result)
                if (failures.size == 1) start()
            }
        }
        withTestModules(mapOf(BiometricModuleKey.hardware(method) to module)) {
            results.start()
            val old = module.listener!!
            old.onFailure(module.tag(), AuthenticationFailureReason.INSUFFICIENT_TRUST, null)
            assertEquals(2, module.starts)
            old.onSuccess(module.tag(), null)
            module.listener!!.onSuccess(module.tag(), null)
            assertEquals(1, results.successes.size)
            assertEquals(AuthenticationFailureReason.INSUFFICIENT_TRUST, results.failures.single().reason)
        }
    }

    @Test
    fun `prepared built in fingerprint owns the launch if USB becomes ready afterwards`() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val builtIn = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val usb = RecordingModule(901, BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE).apply { hasEnrolled = false }
        val listener = RecordingLegacyListener()
        withTestModules(mapOf(
            BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to builtIn,
            BiometricModuleKey.software(usb.tag(), fingerprint) to usb
        )) {
            val prepared = LegacyBiometric.getSelectedBiometricModule(fingerprint, BiometricProviderType.COMBINED, enroll = false)
            assertSame(builtIn, prepared)
            usb.hasEnrolled = true

            LegacyBiometric.authenticateOffMain(
                null, null, null, listOf(fingerprint), listener, null,
                BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run,
                expectedFingerprintModule = prepared, preparedModules = mapOf(fingerprint to requireNotNull(prepared))
            ) { true }

            assertEquals(1, builtIn.starts)
            assertEquals(0, usb.starts)
            assertTrue(listener.failures.isEmpty())
        }
    }

    @Test
    fun `a dialog prepared for an unplugged sensor cannot start the replacement fingerprint`() {
        val builtIn = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val unplugged = RecordingModule(901)
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val listener = RecordingLegacyListener()
        withTestModules(mapOf(BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to builtIn)) {
            fun start(expected: BiometricModule) = LegacyBiometric.authenticateOffMain(
                null, null, null, listOf(fingerprint), listener, null,
                BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run,
                expectedFingerprintModule = expected
            ) { true }

            start(unplugged)
            assertEquals(fingerprint, listener.failures.single().type)
            assertEquals(AuthenticationFailureReason.HARDWARE_UNAVAILABLE, listener.failures.single().reason)
            assertEquals(0, builtIn.starts)

            start(builtIn)
            assertEquals(1, builtIn.starts)
            assertEquals(1, listener.failures.size)
        }
    }

    @Test
    fun `USB permission denial rebuilds the dialog before starting the built in fingerprint`() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val builtIn = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val usb = RecordingModule(901, BiometricModule.PRIORITY_SYSTEM_HARDWARE + 1)
        var dialogModule: BiometricModule? = usb
        val excluded = HashSet<Int>()
        val dialogEvents = ArrayList<String>()
        val listener = object : RecordingLegacyListener(), PermissionFailureListener {
            fun start() = LegacyBiometric.authenticateOffMain(
                null, null, null, listOf(fingerprint), this, null,
                BiometricProviderType.COMBINED, excluded, false, Runnable::run, Runnable::run,
                expectedFingerprintModule = dialogModule
            ) { true }

            override fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int) {
                assertEquals(AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR, result.reason)
                assertEquals(fingerprint, type)
                excluded.add(moduleTag)
                LegacyBiometric.cancelAuthentication()
                val replacement = LegacyBiometric.getSelectedBiometricModule(
                    type, BiometricProviderType.COMBINED, enroll = false, excludedModuleTags = excluded
                )
                assertSame(builtIn, replacement)
                resumeCompatPermissionRetry(dialogModule, replacement, { true }, dismiss = {
                    assertEquals(0, builtIn.starts)
                    dialogEvents += "dismiss USB dialog"
                    dialogModule = null
                }) { rebuildDialog ->
                    assertTrue(rebuildDialog)
                    dialogEvents += "show built-in dialog"
                    dialogModule = replacement
                    start()
                }
            }
        }
        withTestModules(mapOf(
            BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to builtIn,
            BiometricModuleKey.software(usb.tag(), fingerprint) to usb
        )) {
            listener.start()
            assertEquals(1, usb.starts)
            usb.listener!!.onTerminalFailure(
                usb.tag(), AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR, null
            )

            assertEquals(listOf("dismiss USB dialog", "show built-in dialog"), dialogEvents)
            assertEquals(1, usb.starts)
            assertEquals(1, builtIn.starts)
            assertTrue(listener.failures.isEmpty())
            assertTrue(listener.cancellations.isEmpty())
        }
    }

    @Test
    fun `cancellation while closing the USB dialog prevents the fallback stage`() {
        val session = AuthSessionState<AuthenticationResult>()
        val token = session.begin()
        val usb = RecordingModule(901)
        val builtIn = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        resumeCompatPermissionRetry(usb, builtIn, { session.owns(token) }, dismiss = session::invalidate) {
            error("Reopened a dialog for a canceled authentication")
        }
    }

    @Test
    fun `platform-only replacement retires the compat dialog before starting the native prompt`() {
        val request = BiometricAuthRequest.default()
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        fun canRetry(
            authRequest: BiometricAuthRequest = request,
            enroll: Boolean = false,
            silent: Boolean = false,
            hasLegacyReplacement: Boolean = false,
            systemReady: Boolean = true
        ) = authRequest.canRetryWithUntypedSystemPrompt(fingerprint, enroll, silent, hasLegacyReplacement) { systemReady }

        val nativeRetry = canRetry()
        assertTrue(nativeRetry)
        assertFalse(canRetry(systemReady = false))
        assertFalse(canRetry(hasLegacyReplacement = true))
        assertFalse(canRetry(enroll = true))
        assertFalse(canRetry(silent = true))
        assertFalse(canRetry(request.withType(fingerprint)))
        assertFalse(canRetry(request.withConfirmation(BiometricConfirmation.ALL)))
        assertFalse(canRetry(request.withApi(BiometricApi.LEGACY_API)))

        val events = mutableListOf<String>()
        resumeCompatPermissionRetry(null, null, { true }, dismiss = { events += "close compat" },
            requiresNewUi = nativeRetry) { rebuild ->
            if (rebuild && nativeRetry) events += "start system"
        }
        assertEquals(listOf("close compat", "start system"), events)
    }

    @Test
    fun `silent retry pins the replacement module or lets an independent factor continue`() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val face = BiometricType.BIOMETRIC_FACE
        val requested = setOf(fingerprint, face)
        val usb = RecordingModule(901, BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE)
        val builtIn = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val usbUi = LegacyFingerprintUi(usb, null,
            resolveAuthenticationUiOwner(AuthenticationUiBackend.SOFTWARE, missingSystemUi = false))
        fun builtInUi(owner: AuthenticationUiOwner) = LegacyFingerprintUi(builtIn, null,
            resolveAuthenticationUiOwner(AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
                missingSystemUi = false, verifiedFrameworkOwner = owner))

        assertSame(usb, planSilentAuthStage(requested, BiometricConfirmation.ANY, usbUi).fingerprintModule)
        val retry = planSilentAuthStage(requested, BiometricConfirmation.ANY, builtInUi(AuthenticationUiOwner.COMPAT))
        assertSame(builtIn, retry.fingerprintModule)
        assertEquals(requested, retry.types)
        val systemUi = builtInUi(AuthenticationUiOwner.SYSTEM)
        val anyRetry = planSilentAuthStage(requested, BiometricConfirmation.ANY, systemUi)
        assertNull(anyRetry.fingerprintModule)
        assertEquals(setOf(face), anyRetry.types)
        assertTrue(anyRetry.skipsFingerprint)
        val allRetry = planSilentAuthStage(requested, BiometricConfirmation.ALL, systemUi)
        assertTrue(allRetry.types.isEmpty())
        assertFalse(allRetry.skipsFingerprint)
    }

    @Test
    fun `a deferred fingerprint stage reads the new window profile and holds it while active`() {
        val module = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val profile = VerifiedFrameworkFingerprintUiOwners(AuthenticationUiOwner.UNKNOWN, mapOf(
            WindowMode.FULLSCREEN to AuthenticationUiOwner.SYSTEM,
            WindowMode.MULTI_WINDOW to AuthenticationUiOwner.COMPAT,
            WindowMode.APP_BUBBLE to AuthenticationUiOwner.COMPAT
        ))
        fun resolve(mode: HostMode) = LegacyFingerprintUi(module, null,
            resolveAuthenticationUiOwner(AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
                missingSystemUi = false, verifiedFrameworkOwner = profile.ownerFor(mode)))

        for (mode in listOf(HostMode.MULTI_WINDOW, HostMode.APP_BUBBLE)) {
            val stage = LegacyFingerprintUiStage()
            assertEquals(AuthenticationUiOwner.SYSTEM, stage.resolve(module) { resolve(HostMode.FULLSCREEN) }.owner)
            val active = stage.resolve(module) { resolve(mode) }
            assertEquals(AuthenticationUiOwner.COMPAT, active.owner)
            stage.start(active)
            assertSame(active, stage.resolve(module) { error("An active stage re-read the host mode") })
            stage.finish()
            assertEquals(AuthenticationUiOwner.SYSTEM, stage.resolve(module) { resolve(HostMode.FULLSCREEN) }.owner)
        }
    }

    @Test
    fun `legacy initialization reports one failure at the original deadline`() {
        var now = 14_940L
        val polls = ArrayDeque<Pair<Long, () -> Unit>>()
        var timeouts = 0
        waitForLegacyInitialization(
            BIOMETRIC_INITIALIZATION_TIMEOUT_MS, { now }, { true }, { delay, poll -> polls.addLast(delay to poll) },
            isActive = { true }, onReady = { error("Started before initialization completed") },
            onTimeout = { timeouts++ }
        )

        val (firstDelay, firstPoll) = polls.removeFirst()
        assertEquals(50L, firstDelay)
        now += firstDelay
        firstPoll()
        val (lastDelay, lastPoll) = polls.removeFirst()
        assertEquals(10L, lastDelay)
        now += lastDelay
        lastPoll()

        assertEquals(1, timeouts)
        assertTrue(polls.isEmpty())
    }

    @Test
    fun `canceling an initialization wait drops an already queued poll`() {
        var active = true
        val polls = ArrayDeque<() -> Unit>()
        waitForLegacyInitialization(
            5_000L, { 1L }, { true }, { _, poll -> polls.addLast(poll) },
            isActive = { active }, onReady = { error("Started a canceled request") },
            onTimeout = { error("Reported failure from a canceled request") }
        )
        active = false
        polls.removeFirst().invoke()
        assertTrue(polls.isEmpty())
    }

    @Test
    fun `cancel stops the running request while provider maintenance owns its monitor`() {
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        withTestModules(mapOf(BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger)) {
            LegacyBiometric.authenticate(null, null, listOf(BiometricType.BIOMETRIC_FINGERPRINT),
                RecordingLegacyListener(), null)
            val field = LegacyBiometric::class.java.getDeclaredField("softwareMaintenanceLock")
            field.isAccessible = true
            val lock = field.get(LegacyBiometric)!!
            val maintaining = CountDownLatch(1)
            val finishMaintenance = CountDownLatch(1)
            val workers = Executors.newFixedThreadPool(2)
            try {
                val maintenance = workers.submit {
                    synchronized(lock) {
                        maintaining.countDown()
                        check(finishMaintenance.await(10, TimeUnit.SECONDS))
                    }
                }
                assertTrue(maintaining.await(5, TimeUnit.SECONDS))
                workers.submit { LegacyBiometric.cancelAuthentication() }.get(5, TimeUnit.SECONDS)
                assertTrue(finger.signal!!.isCanceled)
                finishMaintenance.countDown()
                maintenance.get(5, TimeUnit.SECONDS)
            } finally {
                finishMaintenance.countDown()
                workers.shutdownNow()
            }
        }
    }

    @Test
    fun `unavailable factors report once while a joined provider keeps running`() {
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val owner = Any()
        val outcomes = RecordingLegacyListener()
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val face = BiometricType.BIOMETRIC_FACE
        val iris = BiometricType.BIOMETRIC_IRIS
        withTestModules(mapOf(BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger)) { modules ->
            fun join(vararg types: BiometricType) = LegacyBiometric.authenticateOffMain(
                owner, null, null, types.toList(), outcomes, null,
                BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run
            ) { true }

            join(fingerprint, face, iris)
            assertEquals(listOf(face, iris), outcomes.failures.map { it.type })
            assertTrue(outcomes.failures.all { it.reason == AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED })
            assertEquals(1, finger.starts)

            synchronized(modules) { modules.clear() }
            join(fingerprint, face)
            assertEquals(listOf(face, iris), outcomes.failures.map { it.type })
            assertFalse(finger.signal!!.isCanceled)
            finger.listener!!.onSuccess(finger.tag(), null)
            assertEquals(listOf(fingerprint), outcomes.successes.map { it.type })
        }
    }

    @Test
    fun `terminal unavailable factor can close startup before another module starts`() {
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val listener = object : RecordingLegacyListener() {
            override fun onFailure(result: AuthenticationResult) {
                super.onFailure(result)
                LegacyBiometric.cancelAuthentication()
            }
        }
        withTestModules(mapOf(BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger)) {
            LegacyBiometric.authenticateOffMain(
                Any(), null, null, listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_FINGERPRINT),
                listener, null, BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run
            ) { true }

            assertEquals(listOf(BiometricType.BIOMETRIC_FACE), listener.failures.map { it.type })
            assertEquals(0, finger.starts)
        }
    }

    @Test
    fun `partial start reserves the direct legacy gate before reporting a missing factor`() {
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val iris = RecordingModule(BiometricMethod.IRIS_SAMSUNG.id)
        val listener = object : RecordingLegacyListener() {
            override fun onFailure(result: AuthenticationResult) {
                super.onFailure(result)
                LegacyBiometric.authenticate(null, null, listOf(BiometricType.BIOMETRIC_IRIS), this, null)
            }
        }
        withTestModules(mapOf(
            BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger,
            BiometricModuleKey.hardware(BiometricMethod.IRIS_SAMSUNG) to iris
        )) {
            LegacyBiometric.authenticate(null, null, listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_FINGERPRINT),
                listener, null)

            assertEquals(listOf(BiometricType.BIOMETRIC_FACE), listener.failures.map { it.type })
            assertEquals(1, finger.starts)
            assertEquals(0, iris.starts)
        }
    }

    @Test
    fun `terminal permission failure keeps the cause while genuine cancellation remains visible`() {
        val face = RecordingModule(BiometricMethod.FACE_MIUI.id)
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val listener = object : RecordingLegacyListener(), PermissionFailureListener {
            override fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int) =
                onFailure(result)
        }
        withTestModules(mapOf(
            BiometricModuleKey.hardware(BiometricMethod.FACE_MIUI) to face,
            BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger
        )) {
            LegacyBiometric.authenticateOffMain(
                Any(), null, null, listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_FINGERPRINT),
                listener, null, BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run
            ) { true }

            face.listener!!.onFailure(face.tag(), AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR, null)
            face.listener!!.onCanceled(face.tag(), AuthenticationFailureReason.CANCELED, null)
            finger.listener!!.onCanceled(finger.tag(), AuthenticationFailureReason.CANCELED, null)
            face.listener!!.onCanceled(face.tag(), AuthenticationFailureReason.CANCELED_BY_USER, null)

            assertEquals(listOf(AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR), listener.failures.map { it.reason })
            assertEquals(
                listOf(BiometricType.BIOMETRIC_FINGERPRINT, BiometricType.BIOMETRIC_FACE),
                listener.cancellations.map { it.type }
            )
        }
    }

    @Test
    fun `terminal provider failure keeps its cause and a sibling may still succeed`() {
        val face = RecordingModule(BiometricMethod.FACE_MIUI.id)
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val terminal = mutableListOf<AuthenticationResult>()
        val listener = object : RecordingLegacyListener(), TerminalLegacyBiometricAuthenticationListener {
            override fun onTerminalFailure(result: AuthenticationResult) { terminal += result }
        }
        withTestModules(mapOf(
            BiometricModuleKey.hardware(BiometricMethod.FACE_MIUI) to face,
            BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23) to finger
        )) {
            LegacyBiometric.authenticateOffMain(
                Any(), null, null, listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_FINGERPRINT),
                listener, null, BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run
            ) { true }

            face.listener!!.onTerminalFailure(face.tag(), AuthenticationFailureReason.SENSOR_FAILED, "finished")
            face.listener!!.onCanceled(face.tag(), AuthenticationFailureReason.CANCELED, null)
            assertEquals(listOf(AuthenticationFailureReason.SENSOR_FAILED), terminal.map { it.reason })
            assertTrue(listener.cancellations.isEmpty())
            assertFalse(finger.signal!!.isCanceled)
            finger.listener!!.onSuccess(finger.tag(), null)
            assertEquals(listOf(BiometricType.BIOMETRIC_FINGERPRINT), listener.successes.map { it.type })
        }
    }

    @Test
    fun `late routes join live core modules without restart and all signals cancel`() {
        val modules = moduleMap()
        val original = synchronized(modules) { modules.toMap() }
        val logging = BiometricLoggerImpl.DEBUG
        val finger = RecordingModule(BiometricMethod.FINGERPRINT_API23.id)
        val face = RecordingModule(BiometricMethod.FACE_MIUI.id)
        val iris = RecordingModule(BiometricMethod.IRIS_SAMSUNG.id)
        val owner = Any()
        fun join(type: BiometricType) = LegacyBiometric.authenticateOffMain(
            owner, null, null, listOf(type), NoOpLegacyListener, null,
            BiometricProviderType.COMBINED, emptySet(), false, Runnable::run, Runnable::run
        ) { true }
        try {
            BiometricLoggerImpl.DEBUG = false
            LegacyBiometric.cancelAuthentication()
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules[BiometricModuleKey.hardware(BiometricMethod.FINGERPRINT_API23)] = finger
                modules[BiometricModuleKey.hardware(BiometricMethod.FACE_MIUI)] = face
                modules[BiometricModuleKey.hardware(BiometricMethod.IRIS_SAMSUNG)] = iris
            }
            join(BiometricType.BIOMETRIC_FINGERPRINT)
            assertEquals(1, finger.starts)
            val originalSignal = finger.signal!!
            join(BiometricType.BIOMETRIC_FACE)
            assertEquals(1, finger.starts)
            assertFalse(originalSignal.isCanceled)
            assertEquals(1, face.starts)
            // An ALL request can continue after one module succeeds and releases the old gate.
            finger.listener!!.onSuccess(finger.tag(), null)
            join(BiometricType.BIOMETRIC_IRIS)
            join(BiometricType.BIOMETRIC_FACE)
            assertEquals(1, iris.starts)
            assertEquals(1, face.starts)
            assertFalse(face.signal!!.isCanceled)
            LegacyBiometric.cancelAuthentication()
            assertTrue(originalSignal.isCanceled)
            assertTrue(face.signal!!.isCanceled)
            assertTrue(iris.signal!!.isCanceled)
        } finally {
            LegacyBiometric.cancelAuthentication()
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules.putAll(original)
            }
            BiometricLoggerImpl.DEBUG = logging
        }
    }

    @Test
    fun `a module cancellation releases legacy authentication for the next route`() {
        val modules = moduleMap()
        val authInProgress = authInProgress()
        val originalModules = synchronized(modules) { modules.toMap() }
        val originalLogging = BiometricLoggerImpl.DEBUG
        try {
            BiometricLoggerImpl.DEBUG = false
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules[BiometricModuleKey.hardware(BiometricMethod.FACE_MIUI)] = CancelingModule
            }
            authInProgress.set(false)

            LegacyBiometric.authenticate(
                biometricCryptographyPurpose = null,
                targetView = null,
                requestedMethods = listOf(BiometricType.BIOMETRIC_FACE),
                listener = NoOpLegacyListener,
                bundle = null,
                provider = BiometricProviderType.COMBINED
            )

            assertTrue(NoOpLegacyListener.canceled)
            assertFalse(authInProgress.get())
        } finally {
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules.putAll(originalModules)
            }
            authInProgress.set(false)
            NoOpLegacyListener.canceled = false
            BiometricLoggerImpl.DEBUG = originalLogging
        }
    }

    @Test
    fun `success then cancel stops every remaining core signal even when start gate is free`() {
        val authInProgress = authInProgress()
        val previousGate = authInProgress.get()
        val previousLogging = BiometricLoggerImpl.DEBUG
        val first = RecordingModule(301)
        val second = RecordingModule(302)
        try {
            BiometricLoggerImpl.DEBUG = false
            Core.cleanModules()
            Core.registerModule(first)
            Core.registerModule(second)
            Core.authenticate(null, first, null, null)
            Core.authenticate(null, second, null, null)
            // Mirrors the state after LegacyBiometric.onSuccess/onCanceled releases the gate.
            authInProgress.set(false)
            LegacyBiometric.cancelAuthentication()
            assertTrue(first.signal?.isCanceled == true)
            assertTrue(second.signal?.isCanceled == true)
            LegacyBiometric.cancelAuthentication()
        } finally {
            Core.cleanModules()
            authInProgress.set(previousGate)
            BiometricLoggerImpl.DEBUG = previousLogging
        }
    }

    @Test
    fun `canceled delayed failure cannot notify or stop the replacement core session`() {
        val previousLogging = BiometricLoggerImpl.DEBUG
        val previousGate = authInProgress().get()
        val queue = mutableListOf<Runnable>()
        val pendingFailure = PendingAuthStart({ task, _ -> queue += task }, { queue.remove(it) })
        val replacementModule = RecordingModule(303)
        var failureDelivered = false
        try {
            BiometricLoggerImpl.DEBUG = false
            Core.cleanModules()
            pendingFailure.schedule(2000) {
                failureDelivered = true
                LegacyBiometric.cancelAuthentication()
            }
            // A callback already taken out of the queue must also become inert on cancellation.
            val staleFailure = queue.removeAt(0)
            pendingFailure.cancel()

            Core.registerModule(replacementModule)
            Core.authenticate(null, replacementModule, null, null)
            assertTrue(replacementModule.signal != null)
            staleFailure.run()
            assertFalse(failureDelivered)
            assertFalse(replacementModule.signal!!.isCanceled)

            // The replacement session must still be able to deliver its own failure and stop.
            pendingFailure.schedule(2000) {
                failureDelivered = true
                LegacyBiometric.cancelAuthentication()
            }
            queue.removeAt(0).run()
            assertTrue(failureDelivered)
            assertTrue(replacementModule.signal!!.isCanceled)
        } finally {
            pendingFailure.cancel()
            Core.cleanModules()
            authInProgress().set(previousGate)
            BiometricLoggerImpl.DEBUG = previousLogging
        }
    }

    private class RecordingModule(
        private val id: Int,
        override val priority: Int = BiometricModule.PRIORITY_SYSTEM_HARDWARE
    ) : BiometricModule {
        var signal: CancellationSignal? = null
        var starts = 0
        var listener: AuthenticationListener? = null
        override val isManagerAccessible = true
        override val isHardwarePresent = true
        override val isLockOut = false
        override val isUserAuthCanByUsedWithCrypto = false
        override var hasEnrolled = true
        @Deprecated("Unused in tests")
        override val isBiometricEnrollChanged = false
        override fun tag() = id
        override fun authenticate(biometricCryptoObject: BiometricCryptoObject?, cancellationSignal: CancellationSignal?, listener: AuthenticationListener?, restartPredicate: RestartPredicate?) {
            starts++
            this.listener = listener
            signal = cancellationSignal
        }
    }

    private open class RecordingLegacyListener : LegacyBiometricAuthenticationListener {
        val failures = mutableListOf<AuthenticationResult>()
        val successes = mutableListOf<AuthenticationResult>()
        val cancellations = mutableListOf<AuthenticationResult>()

        override fun onSuccess(result: AuthenticationResult) { successes += result }
        override fun onHelp(msg: CharSequence?) = Unit
        override fun onFailure(result: AuthenticationResult) { failures += result }
        override fun onCanceled(result: AuthenticationResult) { cancellations += result }
    }

    private fun withTestModules(
        selected: Map<BiometricModuleKey, BiometricModule>,
        run: (MutableMap<BiometricModuleKey, BiometricModule>) -> Unit
    ) {
        val modules = moduleMap()
        val original = synchronized(modules) { modules.toMap() }
        val logging = BiometricLoggerImpl.DEBUG
        try {
            BiometricLoggerImpl.DEBUG = false
            LegacyBiometric.cancelAuthentication()
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules.putAll(selected)
            }
            run(modules)
        } finally {
            LegacyBiometric.cancelAuthentication()
            Core.cleanModules()
            synchronized(modules) {
                modules.clear()
                modules.putAll(original)
            }
            BiometricLoggerImpl.DEBUG = logging
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun moduleMap(): MutableMap<BiometricModuleKey, BiometricModule> {
        val field = LegacyBiometric::class.java.getDeclaredField("moduleHashMap")
        field.isAccessible = true
        return field.get(LegacyBiometric) as MutableMap<BiometricModuleKey, BiometricModule>
    }

    private fun authInProgress(): AtomicBoolean {
        val field = LegacyBiometric::class.java.getDeclaredField("authInProgress")
        field.isAccessible = true
        return field.get(LegacyBiometric) as AtomicBoolean
    }

    private object CancelingModule : BiometricModule {
        override val isManagerAccessible: Boolean = true
        override val isHardwarePresent: Boolean = true
        override val isLockOut: Boolean = false
        override val isUserAuthCanByUsedWithCrypto: Boolean = false
        override val hasEnrolled: Boolean = true

        @Deprecated("Unused in tests")
        override val isBiometricEnrollChanged: Boolean = false

        override fun authenticate(
            biometricCryptoObject: BiometricCryptoObject?,
            cancellationSignal: CancellationSignal?,
            listener: AuthenticationListener?,
            restartPredicate: RestartPredicate?
        ) {
            listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED, null)
        }

        override fun tag(): Int = BiometricMethod.FACE_MIUI.id
    }

    private object NoOpLegacyListener : LegacyBiometricAuthenticationListener {
        var canceled = false

        override fun onSuccess(result: AuthenticationResult) = Unit

        override fun onHelp(msg: CharSequence?) = Unit

        override fun onFailure(result: AuthenticationResult) = Unit

        override fun onCanceled(result: AuthenticationResult) {
            canceled = true
        }
    }
}
