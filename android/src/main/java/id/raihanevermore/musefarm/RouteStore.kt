package id.raihanevermore.musefarm

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Nama ini ikut tersimpan, jadi jangan diganti. */
enum class Kind { Inherit, Direct, Proxy, WireGuard }

/** [value] berisi alamat proxy atau seluruh isi berkas WireGuard. */
data class RouteConfig(val kind: Kind = Kind.Inherit, val value: String = "", val user: String = "",
    val password: String = "", val country: String = "") {
    // Kunci WireGuard dan password tidak boleh ikut tercetak di log.
    override fun toString() = "RouteConfig($kind)"
}

/** [open] menghasilkan `null` atau melempar galat bila isinya rusak atau kuncinya hilang. */
interface Vault {
    fun seal(text: String): String
    fun open(sealed: String): String?
}

/** AES-GCM dengan kunci yang tidak pernah keluar dari Android Keystore. */
object KeystoreVault : Vault {
    private const val NAME = "routes"
    private const val AES = "AES/GCM/NoPadding"
    private const val IV = 12

    @Synchronized private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    override fun seal(text: String): String {
        val cipher = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
        check(cipher.iv.size == IV)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    override fun open(sealed: String): String {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
        return String(cipher.doFinal(bytes, IV, bytes.size - IV))
    }
}

/** Jalur satu akun, atau jalur umum untuk id `global`. `null` berarti rusak: jalurnya harus tetap tertutup. */
fun SharedPreferences.route(id: String, vault: Vault = KeystoreVault): RouteConfig? {
    if (!contains("route-$id")) return RouteConfig()
    return runCatching {
        val (kind, value, user, password, country) = vault.open(getString("route-$id", null)!!)!!.split('.')
            .also { check(it.size == 5) }.map { String(Base64.getDecoder().decode(it)) }
        RouteConfig(Kind.valueOf(kind), value, user, password, country)
    }.getOrNull()
}

/** `false` berarti tidak tersimpan dan jalur lama masih berlaku. Menulis ke disk, jadi panggil di luar utas utama. */
fun SharedPreferences.saveRoute(id: String, route: RouteConfig, vault: Vault = KeystoreVault): Boolean = runCatching {
    val editor = edit()
    if (route.kind == Kind.Inherit) editor.remove("route-$id")
    else editor.putString("route-$id", vault.seal(
        listOf(route.kind.name, route.value, route.user, route.password, route.country)
            .joinToString(".") { Base64.getEncoder().encodeToString(it.toByteArray()) }))
    editor.commit()
}.getOrDefault(false)
