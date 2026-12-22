package app.pmosinbox

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.spec.ECGenParameterSpec

/**
 * The key this phone signs an email send with (Switchboard 2.0.0, rt-7a982e06ed4a). It is made in the phone's secure
 * hardware and can't leave it. Each use needs a fingerprint or face of the strong kind: the PIN doesn't open it, and
 * neither does unlocking the app. Adding a fingerprint to the phone ends the key. The laptop takes nothing from a new
 * key until he has told CoS that its code (SendLogic.code) is right.
 *
 * P-384 with SHA-384. The StrongBox chip only makes P-256 keys, so this one lives in the phone's trusted hardware
 * instead, and a phone that would keep it in software gets no key.
 */
object SendKey {
    private const val ALIAS = "switchboard-send-v1"

    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** The public half for the laptop, made the first time. Throws when the phone has no strong fingerprint or face. */
    fun public(): String {
        return existing() ?: java.util.Base64.getEncoder().encodeToString(make().encoded)
    }

    /** The public half of the key this phone has and can still use, or null. It never makes one. */
    fun existing(): String? = store().getCertificate(ALIAS)?.takeIf { signer() != null && hard(store().getKey(ALIAS, null) as PrivateKey) }
        ?.let { java.util.Base64.getEncoder().encodeToString(it.publicKey.encoded) }

    /** Ready to sign once BiometricPrompt opens it, or null when the key is gone and a new one is needed. */
    fun signer(): Signature? = try {
        (store().getKey(ALIAS, null) as? PrivateKey)?.let { key -> Signature.getInstance("SHA384withECDSA").apply { initSign(key) } }
    } catch (e: KeyPermanentlyInvalidatedException) { null } catch (e: UnrecoverableKeyException) { null }

    private fun make(): PublicKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp384r1"))
            .setDigests(KeyProperties.DIGEST_SHA384)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .setUnlockedDeviceRequired(true)
        // Before Android 11 a key with no validity time already needs a strong fingerprint for each use.
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec.build()) }
            .generateKeyPair()
        if (!hard(pair.private)) {
            store().deleteEntry(ALIAS)
            throw IllegalStateException("no secure hardware for the key")
        }
        return pair.public
    }

    /** Kept in secure hardware, which also checks the fingerprint. Asked each time, so a key that was made but never
     *  checked is no use. An emulator has only software keys, and a debug build never sends (SendActivity.real). */
    private fun hard(key: PrivateKey): Boolean = BuildConfig.DEBUG || try {
        val info = KeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)
        @Suppress("DEPRECATION")
        info.isInsideSecureHardware && info.isUserAuthenticationRequirementEnforcedBySecureHardware
    } catch (e: java.security.GeneralSecurityException) { false }
}
