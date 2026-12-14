package de.marcely.testauto.install

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Calendar
import javax.security.auth.x500.X500Principal

/**
 * Signs generated APKs with APK Signature Scheme v2, using an RSA key that lives in the Android
 * Keystore (created once, never leaves the device). All generated car apps share it, so they can
 * be updated in place.
 */
object ApkSigner {
    private const val ALIAS = "testauto-car-apps"
    private const val SIG_RSA_PKCS1_SHA256 = 0x0103
    private const val V2_BLOCK_ID = 0x7109871a
    private const val CHUNK = 1024 * 1024

    private fun key(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val start = Calendar.getInstance()
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .setCertificateSubject(X500Principal("CN=Car Media generated apps"))
                        .setCertificateSerialNumber(BigInteger.ONE)
                        .setCertificateNotBefore(start.time)
                        .setCertificateNotAfter(end.time)
                        .build()
                )
            }.generateKeyPair()
        }
        return (ks.getKey(ALIAS, null) as PrivateKey) to (ks.getCertificate(ALIAS) as X509Certificate)
    }

    /** Returns [zip] with a v2 signing block inserted before its central directory. */
    fun sign(zip: ByteArray): ByteArray {
        val (privateKey, cert) = key()
        val eocd = zip.size - 22
        require(u32(zip, eocd) == 0x06054b50L) { "zip comment not supported" }
        val cdOffset = u32(zip, eocd + 16).toInt()

        val digest = contentDigest(listOf(
            zip.copyOfRange(0, cdOffset),
            zip.copyOfRange(cdOffset, eocd),
            zip.copyOfRange(eocd, zip.size),
        ))

        val digests = lp(lp(u32le(SIG_RSA_PKCS1_SHA256) + lp(digest)))
        val certs = lp(lp(cert.encoded))
        val signedData = digests + certs + lp(ByteArray(0))
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(signedData)
            sign()
        }
        val signer = lp(signedData) + lp(lp(u32le(SIG_RSA_PKCS1_SHA256) + lp(signature))) + lp(cert.publicKey.encoded)
        val v2Value = lp(lp(signer))

        val pair = u64le(4L + v2Value.size) + u32le(V2_BLOCK_ID) + v2Value
        val sizeField = pair.size + 8L + 16
        val block = u64le(sizeField) + pair + u64le(sizeField) + "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

        val out = ByteArrayOutputStream(zip.size + block.size)
        out.write(zip, 0, cdOffset)
        out.write(block)
        out.write(zip, cdOffset, eocd - cdOffset)
        val newEocd = zip.copyOfRange(eocd, zip.size)
        ByteBuffer.wrap(newEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOffset + block.size)
        out.write(newEocd)
        return out.toByteArray()
    }

    /** v2 "chunked SHA-256" over the zip sections. */
    private fun contentDigest(sections: List<ByteArray>): ByteArray {
        val chunkDigests = ByteArrayOutputStream()
        var count = 0
        for (s in sections) {
            var off = 0
            while (off < s.size) {
                val len = minOf(CHUNK, s.size - off)
                val md = MessageDigest.getInstance("SHA-256")
                md.update(0xa5.toByte())
                md.update(u32le(len))
                md.update(s, off, len)
                chunkDigests.write(md.digest())
                count++
                off += len
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(0x5a.toByte())
        md.update(u32le(count))
        md.update(chunkDigests.toByteArray())
        return md.digest()
    }

    private fun lp(b: ByteArray) = u32le(b.size) + b
    private fun u32le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun u64le(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun u32(b: ByteArray, off: Int) = ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
}
