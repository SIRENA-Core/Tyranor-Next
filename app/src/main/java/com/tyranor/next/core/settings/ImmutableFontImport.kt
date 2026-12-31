package com.tyranor.next.core.settings

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Bounded, write-once font import shared by private and external font stores. */
internal object ImmutableFontImport {
    enum class Format { OUTLINE, FNL }

    const val MAX_BYTES = 64L * 1024 * 1024
    private val EXTENSIONS = setOf("ttf", "ttc", "otf", "otc")

    fun import(
        directory: File,
        displayName: String,
        input: () -> InputStream?,
        checkCancelled: () -> Unit = {
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
        },
        format: Format = Format.OUTLINE,
        validate: (File) -> Boolean = { true },
    ): String? {
        val extension = displayName.substringAfterLast('.').lowercase(Locale.ROOT)
        val allowed = if (format == Format.FNL) extension == "fnl" else extension in EXTENSIONS
        if (!allowed) return null
        checkCancelled()
        if (!directory.isDirectory && !directory.mkdirs()) return null
        // Never open a provider-controlled name: each unreferenced staging file is exclusively ours.
        val target = File.createTempFile("font-", ".$extension", directory)
        var complete = false
        try {
            input()?.use { source ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        checkCancelled()
                        val read = source.read(buffer, 0, minOf(buffer.size.toLong(), MAX_BYTES - total + 1).toInt())
                        checkCancelled()
                        if (read < 0) break
                        if (read == 0) {
                            val byte = source.read()
                            checkCancelled()
                            if (byte < 0) break
                            if (++total > MAX_BYTES) throw IOException("font size limit")
                            output.write(byte)
                        } else {
                            total += read
                            if (total > MAX_BYTES) throw IOException("font size limit")
                            output.write(buffer, 0, read)
                        }
                    }
                }
            } ?: return null
            checkCancelled()
            if (!hasSignature(target, format)) return null
            if (!validate(target)) return null
            checkCancelled()
            complete = true
            return target.absolutePath
        } finally {
            if (!complete) target.delete()
        }
    }

    fun isSingleOutline(file: File): Boolean =
        file.extension in setOf("ttf", "otf") && file.length() in 12..MAX_BYTES &&
            DataInputStream(file.inputStream()).use { input ->
                input.readInt() in setOf(0x00010000, 0x4f54544f) &&
                    input.readUnsignedShort() in 1..((file.length() - 12) / 16)
            }

    fun validatedWgpu3Font(filesDir: File, path: String): String? {
        if (path.isEmpty()) return null
        return try {
            val root = File(filesDir.canonicalFile, "fonts")
            if (root.canonicalFile != root) return null
            val file = File(path).canonicalFile
            file.takeIf { it.parentFile == root && it.isFile && isSingleOutline(it) }?.absolutePath
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun hasSignature(target: File, format: Format): Boolean = DataInputStream(target.inputStream()).use { source ->
        val headerLength = if (format == Format.FNL) 20 else 4
        if (target.length() < headerLength) return@use false
        val header = ByteArray(headerLength)
        source.readFully(header)
        if (format == Format.FNL) {
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val indexSize = buffer.getInt(12)
            val fontCount = buffer.getInt(16)
            return@use buffer.getInt(0) == 0x00414e46 && indexSize in 4..(target.length() - 16).toInt() &&
                fontCount in 1..(indexSize - 4) / 4
        }
        header.contentEquals(byteArrayOf(0, 1, 0, 0)) ||
            String(header, Charsets.US_ASCII) in setOf("OTTO", "ttcf", "true", "typ1")
    }

}
