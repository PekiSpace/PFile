package com.pekispace.pfile

import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

/** Balení do ZIP (i s heslem AES-256), 7z, TAR.GZ a TAR. */
object Packer {
    enum class Format(val ext: String, val label: String) {
        ZIP(".zip", "ZIP"),
        SEVENZ(".7z", "7z"),
        TGZ(".tar.gz", "TAR.GZ"),
        TAR(".tar", "TAR")
    }

    fun pack(sources: List<File>, out: File, format: Format, password: CharArray?, p: Progress) {
        p.update("Počítám velikost…", 0, 0, true)
        val c = FileOps.Counter(FileOps.measure(sources, p))
        try {
            when (format) {
                Format.ZIP -> zip(sources, out, password, p, c)
                Format.SEVENZ -> sevenZ(sources, out, p, c)
                Format.TGZ -> tar(sources, out, true, p, c)
                Format.TAR -> tar(sources, out, false, p, c)
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }

    /** Projde zdroje do hloubky, name = cesta v archivu. */
    fun walk(sources: List<File>, action: (File, String) -> Unit) {
        fun rec(f: File, name: String) {
            action(f, name)
            if (f.isDirectory && !FileOps.isLink(f)) f.listFiles()?.forEach { rec(it, "$name/${it.name}") }
        }
        sources.forEach { rec(it, it.name) }
    }

    private fun zip(sources: List<File>, out: File, password: CharArray?, p: Progress, c: FileOps.Counter) {
        val base = BufferedOutputStream(FileOutputStream(out), FileOps.BUF)
        val zos = if (password != null) ZipOutputStream(base, password) else ZipOutputStream(base)
        zos.use { z ->
            walk(sources) { f, name ->
                p.check()
                val params = ZipParameters()
                params.lastModifiedFileTime = f.lastModified()
                if (f.isDirectory) {
                    params.fileNameInZip = "$name/"
                    params.compressionMethod = CompressionMethod.STORE
                    params.entrySize = 0
                    z.putNextEntry(params)
                    z.closeEntry()
                } else {
                    params.fileNameInZip = name
                    params.compressionMethod = CompressionMethod.DEFLATE
                    if (password != null) {
                        params.isEncryptFiles = true
                        params.encryptionMethod = EncryptionMethod.AES
                        params.aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                    z.putNextEntry(params)
                    FileInputStream(f).use { FileOps.pump(it, z, f.name, p, c) }
                    z.closeEntry()
                }
            }
        }
    }

    private fun sevenZ(sources: List<File>, out: File, p: Progress, c: FileOps.Counter) {
        SevenZOutputFile(out).use { o ->
            val buf = ByteArray(FileOps.BUF)
            walk(sources) { f, name ->
                p.check()
                o.putArchiveEntry(o.createArchiveEntry(f, name))
                if (f.isFile) {
                    FileInputStream(f).use { input ->
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r)
                            c.done += r
                            p.update(f.name, c.done, c.total)
                            p.check()
                        }
                    }
                }
                o.closeArchiveEntry()
            }
        }
    }

    private fun tar(sources: List<File>, out: File, gz: Boolean, p: Progress, c: FileOps.Counter) {
        val base = BufferedOutputStream(FileOutputStream(out), FileOps.BUF)
        (if (gz) GZIPOutputStream(base, FileOps.BUF) else base).use { writeTar(sources, it, p, c) }
    }

    /** Zapíše zdroje jako TAR do [out]; [out] nezavírá (jen dokončí TAR). */
    fun writeTar(sources: List<File>, out: OutputStream, p: Progress, c: FileOps.Counter) {
        val t = TarArchiveOutputStream(out)
        t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
        t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
        walk(sources) { f, name ->
            p.check()
            t.putArchiveEntry(TarArchiveEntry(f, name))
            if (f.isFile) FileInputStream(f).use { FileOps.pump(it, t, f.name, p, c) }
            t.closeArchiveEntry()
        }
        t.finish()
        t.flush()
    }
}
