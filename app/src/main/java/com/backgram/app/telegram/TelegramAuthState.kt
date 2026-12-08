package com.backgram.app.telegram

/**
 * UI-independent states emitted by the Telegram client adapter.
 * Map TDLib authorization updates here; never infer code delivery methods.
 */
sealed interface TelegramAuthState {
    data object Initializing : TelegramAuthState
    data object WaitingForPhoneNumber : TelegramAuthState
    data class WaitingForCode(val deliveryDescription: String, val canResend: Boolean) : TelegramAuthState
    data object WaitingForPassword : TelegramAuthState
    data object Ready : TelegramAuthState
    data class Failed(val message: String, val retryable: Boolean) : TelegramAuthState
}
