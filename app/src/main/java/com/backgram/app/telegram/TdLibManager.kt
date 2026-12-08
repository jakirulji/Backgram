package com.backgram.app.telegram

import android.content.Context
import android.os.Build
import android.util.Base64
import com.backgram.app.BuildConfig
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream
import java.security.Key
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TelegramAuthStep { INITIALIZING, PHONE, CODE, PASSWORD, EMAIL, EMAIL_CODE, REGISTRATION, OTHER_DEVICE, READY, ERROR, CLOSED }

data class TelegramAuthUiState(
    val step: TelegramAuthStep = TelegramAuthStep.INITIALIZING,
    val message: String = "Connecting to Telegram…",
    val error: String? = null,
    val otherDeviceLink: String? = null,
    val displayName: String? = null,
)

class TdLibManager(context: Context) {
    private val app = context.applicationContext
    private val mutableState = MutableStateFlow(TelegramAuthUiState())
    val state: StateFlow<TelegramAuthUiState> = mutableState.asStateFlow()
    @Volatile private var client: Client? = null
    @Volatile private var started = false

    @Synchronized fun start() {
        if (started) return
        started = true
        if (BuildConfig.TELEGRAM_API_ID <= 0 || BuildConfig.TELEGRAM_API_HASH.isBlank()) {
            fatal("Telegram API credentials are missing. Configure TELEGRAM_API_ID and TELEGRAM_API_HASH.")
            return
        }
        try {
            System.loadLibrary("tdjni")
            client = Client.create(object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    if (result is TdApi.UpdateAuthorizationState) onAuthorizationState(result.authorizationState)
                }
            }, null, null)
            client?.send(TdApi.GetAuthorizationState(), resultHandler("Checking saved Telegram session"))
        } catch (t: Throwable) {
            fatal("TDLib initialization failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun submitPhone(value: String) {
        val phone = value.trim().replace(" ", "")
        if (!phone.startsWith("+") || phone.length < 8) { error("Use international phone format, e.g. +8801XXXXXXXXX."); return }
        send(TdApi.SetAuthenticationPhoneNumber(phone, null), "Sending login request…")
    }
    fun submitCode(value: String) {
        if (value.isBlank()) { error("Enter the code sent by Telegram."); return }
        send(TdApi.CheckAuthenticationCode(value.trim()), "Verifying login code…")
    }
    fun submitPassword(value: String) {
        if (value.isBlank()) { error("Enter your Telegram two-step verification password."); return }
        send(TdApi.CheckAuthenticationPassword(value), "Verifying password…")
    }
    fun submitEmail(value: String) {
        val email = value.trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) { error("Enter a valid email address."); return }
        send(TdApi.SetAuthenticationEmailAddress(email), "Submitting email address…")
    }
    fun submitEmailCode(value: String) {
        if (value.isBlank()) { error("Enter the email verification code."); return }
        send(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(value.trim())), "Verifying email code…")
    }
    fun register(first: String, last: String) {
        if (first.isBlank()) { error("First name is required."); return }
        send(TdApi.RegisterUser(first.trim(), last.trim(), false), "Registering Telegram account…")
    }
    fun resendCode() = send(TdApi.ResendAuthenticationCode(), "Requesting another code…")
    fun logOut() = send(TdApi.LogOut(), "Signing out…")

    private fun onAuthorizationState(auth: TdApi.AuthorizationState) {
        when (auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                mutableState.value = TelegramAuthUiState(message = "Preparing Telegram database…")
                val request = TdApi.SetTdlibParameters().apply {
                    databaseDirectory = File(app.filesDir, "tdlib").absolutePath
                    filesDirectory = File(app.filesDir, "tdlib/files").absolutePath
                    useFileDatabase = true
                    useChatInfoDatabase = true
                    useMessageDatabase = true
                    useSecretChats = false
                    apiId = BuildConfig.TELEGRAM_API_ID
                    apiHash = BuildConfig.TELEGRAM_API_HASH
                    systemLanguageCode = Locale.getDefault().toLanguageTag()
                    deviceModel = Build.MODEL ?: "Android"
                    systemVersion = Build.VERSION.RELEASE ?: "Android"
                    applicationVersion = BuildConfig.VERSION_NAME
                }
                send(request, "Initializing TDLib…")
            }
            is TdApi.AuthorizationStateWaitEncryptionKey -> {
                try {
                    send(TdApi.CheckDatabaseEncryptionKey(DatabaseKeyStore(app).getOrCreate()), "Unlocking encrypted Telegram database…")
                } catch (t: Throwable) {
                    fatal("Could not unlock local Telegram database: ${t.message}")
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.PHONE, "Enter your Telegram phone number")
            is TdApi.AuthorizationStateWaitCode -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.CODE, "Enter the login code sent by Telegram")
            is TdApi.AuthorizationStateWaitPassword -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.PASSWORD, "Enter your Telegram two-step verification password")
            is TdApi.AuthorizationStateWaitEmailAddress -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.EMAIL, "Enter the email address requested by Telegram")
            is TdApi.AuthorizationStateWaitEmailCode -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.EMAIL_CODE, "Enter the email verification code")
            is TdApi.AuthorizationStateWaitRegistration -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.REGISTRATION, "Complete Telegram account registration")
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation ->
                mutableState.value = TelegramAuthUiState(TelegramAuthStep.OTHER_DEVICE, "Confirm this login on another Telegram device", otherDeviceLink = auth.link)
            is TdApi.AuthorizationStateWaitPremiumPurchase -> fatal("Telegram says a Premium purchase is required for this account.")
            is TdApi.AuthorizationStateReady -> {
                mutableState.value = TelegramAuthUiState(TelegramAuthStep.READY, "Telegram account connected")
                client?.send(TdApi.GetMe(), object : Client.ResultHandler {
                    override fun onResult(result: TdApi.Object) {
                        if (result is TdApi.User) {
                            val name = listOf(result.firstName, result.lastName).filter { it.isNotBlank() }.joinToString(" ")
                            mutableState.value = mutableState.value.copy(displayName = name.ifBlank { null })
                        }
                    }
                })
            }
            is TdApi.AuthorizationStateLoggingOut -> mutableState.value = TelegramAuthUiState(message = "Signing out…")
            is TdApi.AuthorizationStateClosing -> mutableState.value = TelegramAuthUiState(message = "Closing Telegram session…")
            is TdApi.AuthorizationStateClosed -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.CLOSED, "Telegram session closed")
            else -> fatal("Unsupported TDLib authorization state: ${auth.javaClass.simpleName}")
        }
    }

    private fun send(function: TdApi.Function, label: String) {
        val active = client
        if (active == null) { error("Telegram client is not ready. Restart Backgram and try again."); return }
        mutableState.value = mutableState.value.copy(message = label, error = null)
        try {
            active.send(function, object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    if (result is TdApi.Error) error("Telegram error ${result.code}: ${result.message}")
                }
            })
        } catch (t: Throwable) { error(t.message ?: "Telegram request failed.") }
    }
    private fun resultHandler(label: String) = object : Client.ResultHandler {
        override fun onResult(result: TdApi.Object) {
            if (result is TdApi.Error) error("Telegram error ${result.code}: ${result.message}")
            else mutableState.value = mutableState.value.copy(message = label, error = null)
        }
    }
    private fun error(message: String) { mutableState.value = mutableState.value.copy(error = message) }
    private fun fatal(message: String) {
        mutableState.value = TelegramAuthUiState(TelegramAuthStep.ERROR, "Telegram connection needs attention", message)
    }
}

/** A random TDLib database key encrypted at rest with an Android Keystore AES-GCM key. */
private class DatabaseKeyStore(context: Context) {
    private val file = File(context.filesDir, "tdlib/database-key.enc")
    private val alias = "backgram.tdlib.database-key.v1"

    @Synchronized fun getOrCreate(): String {
        if (file.exists()) return decrypt(file.readBytes())
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val payload = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(raw)
        file.parentFile?.mkdirs()
        val pending = File(file.parentFile, file.name + ".pending")
        FileOutputStream(pending).use { it.write(payload); it.flush(); it.fd.sync() }
        if (!pending.renameTo(file)) { pending.delete(); throw IllegalStateException("Unable to save encrypted database key") }
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun decrypt(data: ByteArray): String {
        require(data.isNotEmpty())
        val size = data[0].toInt() and 0xff
        require(size in 12..16 && data.size > size + 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, data.copyOfRange(1, size + 1)))
        val raw = cipher.doFinal(data.copyOfRange(size + 1, data.size))
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun keystoreKey(): Key {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}
