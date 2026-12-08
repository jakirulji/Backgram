package com.backgram.app.telegram

import kotlinx.coroutines.flow.StateFlow

/**
 * TDLib boundary. The concrete implementation follows the native-library build spike.
 * Never log or persist verification codes or 2-step verification passwords.
 */
interface TelegramClient {
    val authorizationState: StateFlow<TelegramAuthState>
    suspend fun submitPhoneNumber(phoneNumber: String)
    suspend fun submitVerificationCode(code: String)
    suspend fun submitTwoStepPassword(password: String)
    suspend fun requestNextCodeDelivery()
    suspend fun logOut()
}
