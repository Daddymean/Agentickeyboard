package io.github.daddymean.agentickeyboard.provenance

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Proof of Thought keys in the Android Keystore (spec §7): EC P-256, sign-only,
 * non-exportable, StrongBox where the device has it and the TEE otherwise, with a key
 * attestation chain. One key per destination app (alias derived from a hash of the
 * package name, so the alias list does not spell out which apps were used).
 *
 * Device IDs are never requested, so the chain states security level, OS version and
 * patch level, verified-boot state and this app's package and signing digest, but not
 * the model, serial or IMEI. Keystore keys are never part of a backup.
 */
class KeystoreReceiptSigner : ReceiptSigner {
    // Calls are serialized so key creation and "new identity" can't interleave mid-call.

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun alias(app: String): String =
        ALIAS_PREFIX + ReceiptFormat.sha256(app.toByteArray(Charsets.UTF_8)).copyOf(8).joinToString("") { "%02x".format(it) }

    private fun ensureKey(alias: String) {
        if (keyStore().containsAlias(alias)) return
        val challenge = ReceiptFormat.sha256("pot1-keycard|$alias".toByteArray(Charsets.UTF_8))
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .setUserAuthenticationRequired(false) // signing is already an explicit tap
            .apply { if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true) }
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        try {
            generator.initialize(spec(strongBox = true))
            generator.generateKeyPair()
        } catch (e: ProviderException) {
            // StrongBoxUnavailableException, or a StrongBox that fails attestation on some devices:
            // fall back to the TEE rather than fail.
            generator.initialize(spec(strongBox = false))
            generator.generateKeyPair()
        }
    }

    @Synchronized
    override fun publicKey(app: String): ByteArray {
        val alias = alias(app)
        ensureKey(alias)
        return keyStore().getCertificate(alias).publicKey.encoded
    }

    @Synchronized
    override fun sign(app: String, data: ByteArray): ByteArray {
        val alias = alias(app)
        ensureKey(alias)
        val key = keyStore().getKey(alias, null) as PrivateKey
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }
    }

    @Synchronized
    override fun attestationChain(app: String): List<ByteArray> {
        val alias = alias(app)
        ensureKey(alias)
        return keyStore().getCertificateChain(alias)?.map { it.encoded }.orEmpty()
    }

    @Synchronized
    override fun rotateAll() {
        val store = keyStore()
        store.aliases().toList().filter { it.startsWith(ALIAS_PREFIX) }.forEach { store.deleteEntry(it) }
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS_PREFIX = "pot1_"
    }
}
