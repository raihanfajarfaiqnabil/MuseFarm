package id.raihanevermore.musefarm

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import kotlinx.coroutines.CancellationException

@Composable
internal fun PasswordField(value: String, change: (String) -> Unit, label: String,
    isError: Boolean = false, hint: String? = null) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton({ shown = !shown }) {
                Icon(painterResource(if (shown) R.drawable.ic_eye_off else R.drawable.ic_eye),
                    if (shown) "Sembunyikan kata sandi" else "Lihat kata sandi")
            }
        },
        isError = isError, supportingText = hint?.let { { Text(it) } })
}

/** Menawarkan penyimpanan di Google Password Manager. Ditolak pun tidak apa-apa. */
internal suspend fun savePassword(context: Context, email: String, password: String) {
    try {
        CredentialManager.create(context).createCredential(context, CreatePasswordRequest(email, password))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}

/** `null` bila belum pernah disimpan atau pemiliknya membatalkan. */
internal suspend fun savedPassword(context: Context, email: String): String? = try {
    val request = GetCredentialRequest.Builder().addCredentialOption(GetPasswordOption(setOf(email))).build()
    (CredentialManager.create(context).getCredential(context, request).credential as? PasswordCredential)?.password
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
