package app.ridesync.core

import java.math.BigInteger
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

object DashboardAuth {
    /** Only the observed 1024-bit dashboard research profile is supported. */
    fun response(ssid: String, modulus: ByteArray, exponent: ByteArray): ByteArray {
        val n = BigInteger(1, modulus); val e = BigInteger(1, exponent)
        require(n.bitLength() == 1024 && e >= BigInteger.valueOf(3) && e.testBit(0) && e.bitLength() <= 32) { "Unsupported dashboard RSA profile" }
        val identity = ssid.toByteArray(Charsets.UTF_8)
        require(identity.isNotEmpty() && identity.size <= 32) { "Invalid Wi-Fi name" }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val plain = identity + key
        return try {
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
            Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
                init(Cipher.ENCRYPT_MODE, publicKey)
                doFinal(plain).also { require(it.size == 128) }
            }
        } finally { key.fill(0); plain.fill(0) }
    }
}
