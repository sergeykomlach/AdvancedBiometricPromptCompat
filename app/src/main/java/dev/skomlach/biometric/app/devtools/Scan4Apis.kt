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
import dev.skomlach.biometric.app.BuildConfig
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.Array
import kotlin.Boolean
import kotlin.ByteArray
import kotlin.Exception
import kotlin.String
import kotlin.Throwable
import kotlin.Throws
import kotlin.arrayOf
import kotlin.plus

private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
private const val MAX_DEX_BYTES = 32L * 1024 * 1024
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

class Scan4Apis {
    @WorkerThread
    suspend fun getList(): String? {
        val scanContext = currentCoroutineContext()
        try {
            val context = AndroidContext.appContext
            val cache = File(context.cacheDir, UUID.randomUUID().toString())
            check(cache.mkdir()) { "Could not create diagnostic scratch directory" }
            try {
                val paths = HashSet<String>()
                val bootPath = splitString(System.getProperty("java.boot.class.path"), ":/")

                paths.addAll(bootPath.toList())

                val javaPath = splitString(System.getProperty("java.library.path"), ":/")
                paths.addAll(javaPath.toList())
                val javaHomePath = splitString(System.getProperty("java.home"), ":/")
                paths.addAll(javaHomePath.toList())
                val userDir = splitString(System.getProperty("user.dir"), ":/")
                paths.addAll(userDir.toList())

                val path = HashSet<File>()
                for (p in paths) {
                    path.add(File(p))
                }

                val roots = File.listRoots()
                for (r in roots) {
                    path.add(r)
                }

                val jars = HashSet<String>()
                val visitedDirectories = HashSet<String>()
                for (r in path) {
                    scanContext.ensureActive()
                    if (r.isDirectory) {
                        BiometricLoggerImpl.d("Scan4Apis.check path $r")
                        scanRecursively(r, jars, visitedDirectories, scanContext)
                    } else
                        if (r.isFile)
                            jars.add(r.absolutePath)
                }
                val stringBuilder = StringBuilder("\n\n")
                val budget = DiagnosticScanBudget(MAX_SCAN_BYTES)
                var limited = false
                for (s in jars) {
                    scanContext.ensureActive()
                    val input = File(cache, "input")
                    try {
                        if (File(s).length() > MAX_ARCHIVE_BYTES) throw DiagnosticScanLimit(false)
                        FileInputStream(s).use { source ->
                            FileOutputStream(input).use { destination ->
                                budget.copy(source, destination, MAX_ARCHIVE_BYTES, scanContext::ensureActive)
                            }
                        }
                        val sb = StringBuilder()
                        val incomplete = visitDexFiles(input, cache, budget, scanContext) { f ->
                            val dexBackedDexFile =
                                DexFileFactory.loadDexFile(f, Opcodes.getDefault())
                            for (d in dexBackedDexFile.classes) {
                                scanContext.ensureActive()
                                val type = d.type
                                val typeCopy = type.lowercase(Locale.ROOT)
                                if (typeCopy.contains("/fingerprint") || typeCopy.contains("/biometric") ||
                                    typeCopy.contains("/face") || typeCopy.contains("/iris")
                                /*|| typeCopy.contains("/voice") || typeCopy.contains("/heart")*/
                                ) {
                                    if (!typeCopy.contains("/facebook") && !typeCopy.contains("androidx/") && !typeCopy.contains(
                                            "/support/"
                                        )
                                    ) {
                                        try {
                                            val clzName =
                                                type.substring(1, type.length - 1).replace("/", ".")
                                            Class.forName(clzName, false, javaClass.classLoader)
                                            sb.append(type).append("\n")
                                        } catch (ignore: Throwable) {

                                        }

                                    }
                                }
                            }
                        }
                        limited = limited || incomplete
                        if (sb.isNotEmpty()) {
                            stringBuilder.append("\n-------------------------\n")
                            stringBuilder.append(s)
                            stringBuilder.append("\n")
                            stringBuilder.append(sb.toString())
                            stringBuilder.append("\n")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (limit: DiagnosticScanLimit) {
                        limited = true
                        if (limit.total) break
                    } catch (e: Exception) {
                        e.printStackTrace()
                    } finally {
                        input.delete()
                    }
                }
                if (limited) stringBuilder.append("\nScan incomplete. Diagnostic size limit reached.\n")
                scanContext.ensureActive()
                return stringBuilder.toString().takeIf { it.isNotBlank() }
            } finally {
                deleteRecursive(cache)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    private fun visitDexFiles(
        input: File, cache: File, budget: DiagnosticScanBudget, scope: CoroutineContext,
        visit: (File) -> Unit
    ): Boolean {
        val zip = try { ZipFile(input) } catch (_: ZipException) { null }
        if (zip == null) {
            if (input.length() > MAX_DEX_BYTES) throw DiagnosticScanLimit(false)
            visit(input)
            return false
        }
        var limited = false
        zip.use { archive ->
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                scope.ensureActive()
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.endsWith(".dex", ignoreCase = true)) continue
                if (entry.size > MAX_DEX_BYTES) {
                    limited = true
                    continue
                }
                val dex = File.createTempFile("classes-", ".dex", cache)
                try {
                    archive.getInputStream(entry).use { source ->
                        FileOutputStream(dex).use { destination ->
                            budget.copy(source, destination, MAX_DEX_BYTES, scope::ensureActive)
                        }
                    }
                    scope.ensureActive()
                    visit(dex)
                } catch (limit: DiagnosticScanLimit) {
                    if (limit.total) throw limit
                    limited = true
                } finally {
                    dex.delete()
                }
            }
        }
        return limited
    }

    private fun scanRecursively(
        fileOrDirectory: File?,
        filesOut: HashSet<String>,
        visitedDirectories: HashSet<String>,
        scanContext: CoroutineContext
    ) {
        scanContext.ensureActive()
        try {
            if (fileOrDirectory == null || !fileOrDirectory.exists() || fileOrDirectory.name.contains(
                    BuildConfig.APPLICATION_ID
                ) || fileOrDirectory.absolutePath.startsWith(
                    "/proc/"
                )
            ) return
            if (fileOrDirectory.isDirectory) {
                val canonicalPath = fileOrDirectory.canonicalPath
                if (canonicalPath == "/proc" || canonicalPath.startsWith("/proc/") ||
                    !visitedDirectories.add(canonicalPath)
                ) return
                val files = fileOrDirectory.listFiles()
                if (files != null && files.isNotEmpty()) {
                    for (child in files) {
                        scanRecursively(child, filesOut, visitedDirectories, scanContext)
                    }
                }
            } else {
                val name = fileOrDirectory.name.lowercase(Locale.ROOT)
                if (name.endsWith(".odex") ||
                    //name.endsWith(".vdex") ||//??????
                    name.endsWith(".dex") ||
                    name.endsWith(".aot") ||
                    name.endsWith(".apk") ||
                    name.endsWith(".zip") ||
                    name.endsWith(".jar")
                ) filesOut.add(fileOrDirectory.absolutePath)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun deleteRecursive(fileOrDirectory: File?) {
        if (fileOrDirectory == null || !fileOrDirectory.exists()) return
        if (fileOrDirectory.isDirectory) {
            val files = fileOrDirectory.listFiles()
            if (files != null && files.isNotEmpty()) {
                for (child in files) {
                    deleteRecursive(child)
                }
            }
        }
        safeDelete(fileOrDirectory)
    }

    private fun safeDelete(fileOrDirectory: File?): Boolean {
        try {
            if (fileOrDirectory == null || !fileOrDirectory.exists()) {
                return true
            }
            try {
                if (fileOrDirectory.isFile) {
                    val size = fileOrDirectory.length()
                    if (size > 0) {
                        //When you delete a file using file.delete(), only the reference to the file is removed from the filesystem table.
                        // The file still exists on disk until other data overwrites it, leaving it vulnerable to recover
                        val data = ByteArray(
                            Math.min((2 * 1024 * 1024).toLong(), size).toInt()
                        )
                        Arrays.fill(data, 0x00.toByte())
                        val fileOutputStream: OutputStream =
                            FileOutputStream(fileOrDirectory, false)
                        val bufferedOutputStream = BufferedOutputStream(fileOutputStream, data.size)
                        var total = 0
                        while (total < size) {
                            bufferedOutputStream.write(data)
                            total += data.size
                        }
                        bufferedOutputStream.flush()
                        bufferedOutputStream.close()
                        fileOutputStream.close()
                    }
                }
            } catch (e: Throwable) {
                e(e)
            }
            if (fileOrDirectory.delete()) {
                return true
            }
        } catch (e: Throwable) {
            e(e)
        }

        //fallback
        try {
            val p = Runtime.getRuntime().exec(findPathForBinary("sh") + " -")
            val os = DataOutputStream(p.outputStream)
            try {
                if (fileOrDirectory?.isDirectory == true) os.writeBytes(
                    """
    rm -f ${fileOrDirectory.absolutePath}
    
    """.trimIndent()
                ) //remove file
                else os.writeBytes(
                    """
    rm -f -d ${fileOrDirectory?.absolutePath}
    
    """.trimIndent()
                ) //remove empty dir
            } catch (ignored: Exception) {
            }
            os.writeBytes("exit\n")
            os.close()
            p.destroy()
            return fileOrDirectory?.exists() == false
        } catch (e: Throwable) {
            e(e)
        }
        return false
    }

    private fun findPathForBinary(binaryName: String): String? {
        val places = arrayOf(
            "/sbin/",
            "/system/bin/",
            "/system/xbin/",
            "/data/local/xbin/",
            "/data/local/bin/",
            "/system/sd/xbin/",
            "/system/bin/failsafe/",
            "/data/local/"
        )
        for (where in places) {
            val target = File(where + binaryName)
            if (target.exists() && !target.isDirectory && target.canExecute()) {
                return where + binaryName
            }
        }
        return null
    }

    private fun splitString(str: String?, delimiter: String?): Array<String> {
        if (str.isNullOrEmpty()) {
            return arrayOf()
        }
        if (delimiter.isNullOrEmpty()) {
            return arrayOf(str)
        }
        val list = ArrayList<String>()
        var start = 0
        var end = str.indexOf(delimiter, start)
        while (end != -1) {
            list.add(str.substring(start, end))
            start = end + delimiter.length
            end = str.indexOf(delimiter, start)
        }
        list.add(str.substring(start))
        return list.toTypedArray()
    }

}
