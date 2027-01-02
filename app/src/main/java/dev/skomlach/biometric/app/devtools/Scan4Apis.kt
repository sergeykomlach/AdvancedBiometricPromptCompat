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
package dev.skomlach.biometric.app.devtools

import androidx.annotation.WorkerThread
import dev.skomlach.common.network.TrustedTimeProvider
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
private const val MAX_DEX_BYTES = 12L * 1024 * 1024
private const val MAX_SCAN_BYTES = 256L * 1024 * 1024

internal class DiagnosticScanLimit(val total: Boolean) : IOException()

/** Shared by archive copies and the uncompressed DEX entries from those archives. */
internal class DiagnosticScanBudget(private var remaining: Long) {
    private val buffer = ByteArray(32 * 1024)

    fun copy(source: InputStream, destination: OutputStream, fileLimit: Long, checkActive: () -> Unit) {
        var remainingFile = fileLimit
        while (true) {
            checkActive()
            // Read one extra byte to distinguish a file exactly at the limit from a larger file.
            val size = minOf(buffer.size.toLong(), minOf(remainingFile, remaining) + 1).toInt()
            val count = source.read(buffer, 0, size)
            checkActive()
            if (count == -1) return
            if (count > remaining) {
                remaining = 0
                throw DiagnosticScanLimit(true)
            }
            remaining -= count
            if (count > remainingFile) throw DiagnosticScanLimit(false)
            remainingFile -= count
            destination.write(buffer, 0, count)
        }
    }
}

/** A positive allowlist of read-only framework directories. Never follow a directory or file link. */
internal class DiagnosticScan(
    private val checkActive: () -> Unit,
    private val expired: () -> Boolean
) {
    private val budget = DiagnosticScanBudget(MAX_SCAN_BYTES)
    private val report = StringBuilder()
    private var entries = 0
    private var archives = 0
    private var zipEntries = 0
    private var limited = false

    private fun checkScan() {
        checkActive()
        if (expired()) throw DiagnosticScanLimit(true)
    }

    fun collect(roots: Map<String, File>, inspect: (File, String) -> Unit = ::inspectArchive): String? {
        try {
            for ((label, root) in roots) visit(root, label, 0, inspect)
        } catch (limit: DiagnosticScanLimit) {
            limited = true
        }
        checkActive()
        if (limited) report.append("\nScan incomplete. Diagnostic limit reached.\n")
        return report.toString().takeIf(String::isNotBlank)
    }

    private fun visit(file: File, label: String, depth: Int, inspect: (File, String) -> Unit) {
        checkScan()
        if (++entries > 1024) throw DiagnosticScanLimit(true)
        try {
            if (file.absoluteFile != file.canonicalFile) return
            if (file.isDirectory) {
                if (depth >= 3) {
                    limited = true
                    return
                }
                file.listFiles()?.forEach { visit(it, label, depth + 1, inspect) }
                return
            }
            if (!file.isFile || file.extension.lowercase(Locale.ROOT) !in FORMATS ||
                !FILE_NAME.matches(file.name)) return
            if (++archives > 128) throw DiagnosticScanLimit(true)
            if (file.length() > MAX_ARCHIVE_BYTES) throw DiagnosticScanLimit(false)
            inspect(file, "$label / ${file.name}")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: DiagnosticScanLimit) {
            if (limit.total) throw limit
            limited = true
        } catch (_: Exception) {
            // An inaccessible or malformed OEM archive must not put a local path in the report.
        }
    }

    private fun inspectArchive(file: File, label: String) {
        if (file.extension.equals("dex", ignoreCase = true)) {
            file.inputStream().use { inspectDex(it, label) }
            return
        }
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                checkScan()
                if (++zipEntries > 16_384) throw DiagnosticScanLimit(true)
                val entry = entries.nextElement()
                if (entry.isDirectory || !DEX_ENTRY.matches(entry.name)) continue
                if (entry.size > MAX_DEX_BYTES) {
                    limited = true
                    continue
                }
                zip.getInputStream(entry).use { inspectDex(it, label) }
            }
        }
    }

    private fun inspectDex(input: InputStream, label: String) {
        // Inspect a bounded buffer directly. Process death cannot strand a system archive in cache.
        val bytes = ByteArrayOutputStream().use {
            budget.copy(input, it, MAX_DEX_BYTES, ::checkScan)
            it.toByteArray()
        }
        checkScan()
        val dex = DexBackedDexFile(Opcodes.getDefault(), bytes)
        for (definition in dex.classes) {
            checkScan()
            val type = definition.type
            if (!CLASS_NAME.matches(type)) continue
            val lower = type.lowercase(Locale.ROOT)
            if (BIOMETRIC.none { it in lower } || "/facebook" in lower || "androidx/" in lower ||
                "/support/" in lower) continue
            val name = type.substring(1, type.lastIndex).replace('/', '.')
            try {
                Class.forName(name, false, javaClass.classLoader)
            } catch (_: ClassNotFoundException) {
                continue
            } catch (_: LinkageError) {
                continue
            }
            append(label, name)
        }
    }

    internal fun append(label: String, name: String) {
        // The allowed names and labels are ASCII. Reserve room for the truncation notice.
        if (report.length + label.length + name.length + 4 > 32 * 1024 - 64) throw DiagnosticScanLimit(true)
        report.append(label).append("  ").append(name).append('\n')
    }

    private companion object {
        val FILE_NAME = Regex("[A-Za-z0-9_.-]{1,128}")
        val CLASS_NAME = Regex("L[A-Za-z0-9_$/]{1,300};")
        val DEX_ENTRY = Regex("classes[0-9]*[.]dex")
        val FORMATS = setOf("jar", "apk", "dex")
        val BIOMETRIC = listOf("/fingerprint", "/biometric", "/face", "/iris")
    }
}

class Scan4Apis {
    @WorkerThread
    suspend fun getList(): String? {
        val context = currentCoroutineContext()
        val deadline = TrustedTimeProvider.deadline(15_000L)
        return DiagnosticScan(context::ensureActive) { deadline.remainingMillis() == 0L }.collect(
            listOf("system", "vendor", "product", "system_ext", "odm").associateWith { File("/$it/framework") }
        )
    }
}
