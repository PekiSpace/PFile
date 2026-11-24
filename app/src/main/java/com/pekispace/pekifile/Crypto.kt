package com.pekispace.pekifile

import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Formát .pekienc:
 *   "PEKIENC1" | sůl 16 B | IV 16 B | AES-256-CTR data | HMAC-SHA256 32 B
 * Klíče: PBKDF2-HMAC-SHA256, 150 000 iterací, 512 bitů → 256 b AES + 256 b HMAC.
 * Encrypt-then-MAC, MAC se ověří celý ještě před dešifrováním.
 */
object Crypto {
    const val EXT = ".pekienc"
    private val MAGIC = "PEKIENC1".toByteArray(Charsets.US_ASCII)
    private const val ITER = 150_000
    private const val SALT = 16
    private const val IV = 16
    private const val MAC = 32
    private const val HEADER = 8 + SALT + IV

    private fun keys(pass: CharArray, salt: ByteArray): Pair<SecretKeySpec, SecretKeySpec> {
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pass, salt, ITER, 512)).encoded
        return SecretKeySpec(raw, 0, 32, "AES") to SecretKeySpec(raw, 32, 32, "HmacSHA256")
    }

    fun encryptAll(files: List<File>, pass: CharArray, deleteOriginal: Boolean, p: Progress): Int {
        val c = FileOps.Counter(files.sumOf { it.length() })
        var n = 0
        for (f in files) {
            p.check()
            val out = FileOps.uniqueTarget(f.parentFile!!, f.name + EXT, false)
            try {
                encrypt(f, out, pass, p, c)
            } catch (e: Exception) {
                out.delete()
                throw e
            }
            if (deleteOriginal) f.delete()
            n++
        }
        return n
    }

    fun decryptAll(files: List<File>, pass: CharArray, deleteOriginal: Boolean, p: Progress): Int {
        val c = FileOps.Counter(files.sumOf { maxOf(0L, it.length() - HEADER - MAC) * 2 })
        var n = 0
        for (f in files) {
            p.check()
            val name = f.name.removeSuffix(EXT).ifEmpty { "desifrovano" }
            val out = FileOps.uniqueTarget(f.parentFile!!, name, false)
            try {
                decrypt(f, out, pass, p, c)
            } catch (e: Exception) {
                out.delete()
                throw e
            }
            if (deleteOriginal) f.delete()
            n++
        }
        return n
    }

    private fun encrypt(src: File, dst: File, pass: CharArray, p: Progress, c: FileOps.Counter) {
        val rnd = SecureRandom()
        val salt = ByteArray(SALT).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV).also { rnd.nextBytes(it) }
        p.update("Odvozuji klíč…", c.done, c.total, true)
        val (k, m) = keys(pass, salt)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, IvParameterSpec(iv)) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(m) }
        FileInputStream(src).use { input ->
            BufferedOutputStream(FileOutputStream(dst), FileOps.BUF).use { out ->
                for (part in arrayOf(MAGIC, salt, iv)) {
                    out.write(part)
                    mac.update(part)
                }
                val buf = ByteArray(FileOps.BUF)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    cipher.update(buf, 0, r)?.let {
                        out.write(it)
                        mac.update(it)
                    }
                    c.done += r
                    p.update(src.name, c.done, c.total)
                    p.check()
                }
                cipher.doFinal()?.let {
                    if (it.isNotEmpty()) {
                        out.write(it)
                        mac.update(it)
                    }
                }
                out.write(mac.doFinal())
            }
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val s = input.skip(left)
            if (s <= 0) throw EOFException()
            left -= s
        }
    }

    private fun decrypt(src: File, dst: File, pass: CharArray, p: Progress, c: FileOps.Counter) {
        val len = src.length()
        if (len < HEADER + MAC) throw IOException("${src.name}: není to soubor PekiFile")
        val header = ByteArray(HEADER)
        val stored = ByteArray(MAC)
        RandomAccessFile(src, "r").use { raf ->
            raf.readFully(header)
            raf.seek(len - MAC)
            raf.readFully(stored)
        }
        if (!header.copyOfRange(0, 8).contentEquals(MAGIC)) throw IOException("${src.name}: neznámý formát")
        val salt = header.copyOfRange(8, 8 + SALT)
        val iv = header.copyOfRange(8 + SALT, HEADER)
        p.update("Odvozuji klíč…", c.done, c.total, true)
        val (k, m) = keys(pass, salt)
        val body = len - HEADER - MAC
        val buf = ByteArray(FileOps.BUF)

        // 1. průchod – ověření
        val mac = Mac.getInstance("HmacSHA256").apply { init(m) }
        mac.update(header)
        FileInputStream(src).use { input ->
            skipFully(input, HEADER.toLong())
            var left = body
            while (left > 0) {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (r < 0) throw EOFException()
                mac.update(buf, 0, r)
                left -= r
                c.done += r
                p.update("Ověřuji ${src.name}", c.done, c.total)
                p.check()
            }
        }
        if (!MessageDigest.isEqual(mac.doFinal(), stored)) {
            throw IOException("${src.name}: špatné heslo nebo poškozený soubor")
        }

        // 2. průchod – dešifrování
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, IvParameterSpec(iv)) }
        FileInputStream(src).use { input ->
            BufferedOutputStream(FileOutputStream(dst), FileOps.BUF).use { out ->
                skipFully(input, HEADER.toLong())
                var left = body
                while (left > 0) {
                    val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (r < 0) throw EOFException()
                    cipher.update(buf, 0, r)?.let { out.write(it) }
                    left -= r
                    c.done += r
                    p.update(src.name, c.done, c.total)
                    p.check()
                }
                cipher.doFinal()?.let { if (it.isNotEmpty()) out.write(it) }
            }
        }
    }
}
