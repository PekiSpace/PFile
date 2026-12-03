package com.pekispace.pfile

import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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
 *   magie 8 B | sůl 16 B | IV 16 B | AES-256-CTR data | HMAC-SHA256 32 B
 * Magie "PEKIENC1" = soubor, "PEKIDIR1" = složka (data jsou TAR její celé).
 * Klíče: PBKDF2-HMAC-SHA256, 150 000 iterací, 512 bitů → 256 b AES + 256 b HMAC.
 * Encrypt-then-MAC, MAC se ověří celý ještě před dešifrováním.
 */
object Crypto {
    const val EXT = ".pekienc"
    private val MAGIC_FILE = "PEKIENC1".toByteArray(Charsets.US_ASCII)
    private val MAGIC_DIR = "PEKIDIR1".toByteArray(Charsets.US_ASCII)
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

    // ---------- šifrování ----------

    /** Soubory i složky; každá položka → „<název>.pekienc“ vedle ní. */
    fun encryptAll(items: List<File>, pass: CharArray, deleteOriginal: Boolean, p: Progress): Int {
        p.update("Počítám velikost…", 0, 0, true)
        val c = FileOps.Counter(FileOps.measure(items, p))
        var n = 0
        for (f in items) {
            p.check()
            val out = FileOps.uniqueTarget(f.parentFile!!, f.name + EXT, false)
            try {
                if (f.isDirectory) {
                    encrypt(out, MAGIC_DIR, pass, p, c) { Packer.writeTar(listOf(f), it, p, c) }
                } else {
                    encrypt(out, MAGIC_FILE, pass, p, c) { s -> FileInputStream(f).use { FileOps.pump(it, s, f.name, p, c) } }
                }
            } catch (e: Exception) {
                out.delete()
                throw e
            }
            if (deleteOriginal) FileOps.deleteRec(f, null)
            n++
        }
        return n
    }

    /** Zapíše hlavičku, pak to, co [body] pošle do proudu (šifruje se a počítá MAC), nakonec MAC. */
    private fun encrypt(
        dst: File,
        magic: ByteArray,
        pass: CharArray,
        p: Progress,
        c: FileOps.Counter,
        body: (OutputStream) -> Unit
    ) {
        val rnd = SecureRandom()
        val salt = ByteArray(SALT).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV).also { rnd.nextBytes(it) }
        p.update("Odvozuji klíč…", c.done, c.total, true)
        val (k, m) = keys(pass, salt)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, IvParameterSpec(iv)) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(m) }
        BufferedOutputStream(FileOutputStream(dst), FileOps.BUF).use { out ->
            for (part in arrayOf(magic, salt, iv)) {
                out.write(part)
                mac.update(part)
            }
            val enc = EncryptingStream(out, cipher, mac)
            body(enc)
            enc.finish()
            out.write(mac.doFinal())
        }
    }

    /** Šifruje a rovnou počítá MAC; close() nic nezavírá – konec řídí [encrypt]. */
    private class EncryptingStream(private val out: OutputStream, private val cipher: Cipher, private val mac: Mac) :
        OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            cipher.update(b, off, len)?.let { emit(it) }
        }

        fun finish() {
            cipher.doFinal()?.let { emit(it) }
        }

        private fun emit(data: ByteArray) {
            if (data.isEmpty()) return
            out.write(data)
            mac.update(data)
        }

        override fun flush() = out.flush()
        override fun close() {}
    }

    // ---------- dešifrování ----------

    fun decryptAll(files: List<File>, pass: CharArray, deleteOriginal: Boolean, p: Progress): Int {
        val c = FileOps.Counter(files.sumOf { maxOf(0L, it.length() - HEADER - MAC) * 2 })
        var n = 0
        for (f in files) {
            p.check()
            decrypt(f, pass, p, c)
            if (deleteOriginal) f.delete()
            n++
        }
        return n
    }

    private fun decrypt(src: File, pass: CharArray, p: Progress, c: FileOps.Counter) {
        val len = src.length()
        if (len < HEADER + MAC) throw IOException("${src.name}: není to soubor PFile")
        val header = ByteArray(HEADER)
        val stored = ByteArray(MAC)
        RandomAccessFile(src, "r").use { raf ->
            raf.readFully(header)
            raf.seek(len - MAC)
            raf.readFully(stored)
        }
        val magic = header.copyOfRange(0, 8)
        val isDir = magic.contentEquals(MAGIC_DIR)
        if (!isDir && !magic.contentEquals(MAGIC_FILE)) throw IOException("${src.name}: neznámý formát")
        val salt = header.copyOfRange(8, 8 + SALT)
        val iv = header.copyOfRange(8 + SALT, HEADER)
        p.update("Odvozuji klíč…", c.done, c.total, true)
        val (k, m) = keys(pass, salt)
        val body = len - HEADER - MAC

        // 1. průchod – ověření
        val mac = Mac.getInstance("HmacSHA256").apply { init(m) }
        mac.update(header)
        bodyStream(src, body, "Ověřuji ${src.name}", p, c).use { input ->
            val buf = ByteArray(FileOps.BUF)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                mac.update(buf, 0, r)
            }
        }
        if (!MessageDigest.isEqual(mac.doFinal(), stored)) {
            throw IOException("${src.name}: špatné heslo nebo poškozený soubor")
        }

        // 2. průchod – dešifrování
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, IvParameterSpec(iv)) }
        val parent = src.parentFile!!
        val name = src.name.removeSuffix(EXT).ifEmpty { "desifrovano" }
        bodyStream(src, body, src.name, p, c).use { raw ->
            val plain = DecryptingStream(raw, cipher)
            if (isDir) {
                val target = FileOps.uniqueTarget(parent, name, true)
                try {
                    untar(plain, target, p)
                } catch (e: Exception) {
                    FileOps.deleteRec(target, null)
                    throw e
                }
            } else {
                val out = FileOps.uniqueTarget(parent, name, false)
                try {
                    BufferedOutputStream(FileOutputStream(out), FileOps.BUF).use { plain.copyTo(it, FileOps.BUF) }
                } catch (e: Exception) {
                    out.delete()
                    throw e
                }
            }
        }
    }

    /** Šifrovaná data souboru (bez hlavičky a MAC); hlásí průběh a hlídá zrušení. */
    private fun bodyStream(src: File, body: Long, label: String, p: Progress, c: FileOps.Counter): InputStream {
        val input = FileInputStream(src)
        skipFully(input, HEADER.toLong())
        return object : InputStream() {
            private var left = body

            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                p.check()
                val r = input.read(b, off, minOf(len.toLong(), left).toInt())
                if (r < 0) throw EOFException()
                left -= r
                c.done += r
                p.update(label, c.done, c.total)
                return r
            }

            override fun close() = input.close()
        }
    }

    private class DecryptingStream(private val input: InputStream, private val cipher: Cipher) : InputStream() {
        private val inBuf = ByteArray(FileOps.BUF)
        private var out = ByteArray(0)
        private var pos = 0
        private var done = false

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (pos >= out.size) {
                if (done) return -1
                val r = input.read(inBuf)
                if (r < 0) {
                    done = true
                    out = cipher.doFinal() ?: ByteArray(0)
                } else {
                    out = cipher.update(inBuf, 0, r) ?: ByteArray(0)
                }
                pos = 0
            }
            val n = minOf(len, out.size - pos)
            System.arraycopy(out, pos, b, off, n)
            pos += n
            return n
        }
    }

    /** Rozbalí TAR složky do [target]; první úroveň cesty (původní název složky) se zahodí. */
    private fun untar(input: InputStream, target: File, p: Progress) {
        if (!target.mkdirs()) throw IOException("Nejde vytvořit ${target.path}")
        val root = target.canonicalPath
        val tar = TarReader(input)
        while (true) {
            p.check()
            val h = tar.next() ?: break
            val rel = normalizePath(h.name)?.substringAfter('/', "") ?: continue
            if (rel.isEmpty()) continue
            val out = File(target, rel).canonicalFile
            if (!out.path.startsWith("$root/")) throw IOException("Nebezpečná cesta: ${h.name}")
            when {
                h.isDir -> out.mkdirs()
                h.regular -> {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { tar.data().copyTo(it, FileOps.BUF) }
                    if (h.time > 0) out.setLastModified(h.time)
                }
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
}
