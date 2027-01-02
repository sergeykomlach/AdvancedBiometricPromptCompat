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

package dev.skomlach.biometric.app.utils

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.core.app.ShareCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.app.devtools.LogCat as CapturedLog
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.network.TrustedTimeProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream


object MailTo {
    internal fun reportAuthority(applicationId: String) =
        applicationId.removeSuffix(".app") + ".fileprovider"

    private const val ARCHIVE_DIRECTORY = "zipfiles"
    private const val ARCHIVE_PREFIX = "biometric-"
    private const val TIMED_PREFIX = "${ARCHIVE_PREFIX}utc-"
    private const val ARCHIVE_TTL_MS = 60 * 60 * 1000L
    private val archiveCleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val credentialLog = Regex(
        """(?i)\b(?:authorization|cookie|password|passcode|pin|(?:access|refresh|id)?[_-]?token|api[_-]?key|key[ _-]?(?:name|alias)|alias)\b["']?\s*[:=]|\bnot unlocked for key:|\bbearer\s+"""
    )

    internal enum class Report(private val entryName: String) {
        DEVICE("deviceapi.log"), LOGS("biometric.log");

        fun writeTo(destination: OutputStream, text: String) {
            ZipOutputStream(BufferedOutputStream(destination)).use { output ->
                output.putNextEntry(ZipEntry(entryName).apply { time = 0L })
                output.write(text.toByteArray(Charsets.UTF_8))
            }
        }
    }

    fun startMailClient(
        ctx: FragmentActivity,
        to: String,
        subject: String,
        logData: String
    ) {
        shareArchive(ctx, to, subject, Report.LOGS) { logAttachment(logData) }
    }

    internal fun logAttachment(logData: String): String {
        val start = (logData.length - CapturedLog.MAX_TEXT_LENGTH).coerceAtLeast(0)
        val tail = logData.substring(start)
        val completeLines = if (start > 0 && logData[start - 1] != '\n') tail.substringAfter('\n', "") else tail
        return completeLines.lineSequence().joinToString("\n") { line ->
            if (credentialLog.containsMatchIn(line)) "[Redacted]" else line
        }
    }

    internal fun startDeviceReport(
        ctx: FragmentActivity,
        to: String,
        subject: String,
        report: String
    ) {
        shareArchive(ctx, to, subject, Report.DEVICE) { report }
    }

    internal fun resumeArchiveCleanup(context: Context) {
        val appContext = context.applicationContext
        archiveCleanup.launch {
            File(appContext.cacheDir, "deviceapi.log").delete()
            val now by lazy { TrustedTimeProvider.serverTimeMillisOrNull() }
            File(appContext.cacheDir, ARCHIVE_DIRECTORY).listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith(ARCHIVE_PREFIX) && file.extension == "zip") {
                    // Legacy files have a device timestamp. Never renew them after a restart.
                    val created = if (file.name.startsWith(TIMED_PREFIX)) file.lastModified() else 0L
                    expireArchive(file, archiveRemainingMillis(created, now))
                }
            }
        }
    }

    internal fun archiveRemainingMillis(created: Long, now: Long?): Long {
        if (now == null || created <= 0L || created > now) return 0L
        return (ARCHIVE_TTL_MS - (now - created)).coerceAtLeast(0L)
    }

    private fun expireArchive(file: File, remaining: Long) {
        archiveCleanup.launch {
            delay(remaining)
            file.delete()
        }
    }

    private fun shareArchive(
        ctx: FragmentActivity,
        to: String,
        subject: String,
        type: Report,
        report: () -> String
    ) {
        val appContext = ctx.applicationContext
        ctx.lifecycleScope.launch {
            var archive: File? = null
            var shared = false
            try {
                val fileUri = withContext(Dispatchers.IO) {
                    val dir = File(appContext.cacheDir, ARCHIVE_DIRECTORY).apply { mkdirs() }
                    val file = File.createTempFile(TIMED_PREFIX, ".zip", dir)
                    archive = file
                    val text = report()
                    ensureActive()
                    type.writeTo(FileOutputStream(file), text)
                    if (!file.setLastModified(TrustedTimeProvider.serverTimeMillisOrNull() ?: 0L)) {
                        throw IOException("Cannot timestamp the report")
                    }
                    ensureActive()
                    // Preserve the original demo's authority. Each sibling app has its own provider.
                    val authority = reportAuthority(appContext.packageName)
                    FileProvider.getUriForFile(appContext, authority, file)
                }
                if (ctx.isFinishing || !ctx.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                val builder = ShareCompat.IntentBuilder(ctx)
                    .setType("message/rfc822")
                    .addEmailTo(to)
                    .setText(ctx.getString(R.string.see_attachment))
                    .setStream(fileUri)
                    .setSubject(subject)
                    .setChooserTitle(ctx.getString(R.string.send_email))
                builder.startChooser()
                shared = true
            } catch (e: ActivityNotFoundException) {
                LogCat.logException(e, "Opening report chooser")
            } catch (e: IOException) {
                LogCat.logException(e, "Preparing biometric report")
            } catch (e: IllegalArgumentException) {
                LogCat.logException(e, "Preparing biometric report")
            } finally {
                archive?.let { file ->
                    if (shared) expireArchive(file, ARCHIVE_TTL_MS)
                    else withContext(NonCancellable + Dispatchers.IO) { file.delete() }
                }
            }
        }
    }
}
