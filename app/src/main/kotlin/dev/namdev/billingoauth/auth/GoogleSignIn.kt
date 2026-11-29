package dev.namdev.billingoauth.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/**
 * "Sign in with Google" through Credential Manager, the current Android API for it (the old Google Sign-In SDK is
 * deprecated). It returns an ID token for [serverClientId], the web client ID of the app's backend, which is where
 * the token should be verified. It grants no access to Google APIs; that is a separate authorization step.
 */
class GoogleSignIn(private val serverClientId: String) {

    suspend fun signIn(activity: Activity, nonce: String): SignInResult {
        val option = GetSignInWithGoogleOption.Builder(serverClientId).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (_: GetCredentialCancellationException) {
            return SignInResult.Cancelled
        } catch (e: GetCredentialException) {
            return SignInResult.Failed("Google sign-in failed: ${e.message ?: e.type}")
        }
        if (credential !is CustomCredential || credential.type !in GoogleTypes) {
            return SignInResult.Failed("Unexpected credential type")
        }
        return try {
            val google = GoogleIdTokenCredential.createFrom(credential.data)
            val claims = IdTokens.decode(google.idToken)
            when {
                serverClientId !in claims.audience -> SignInResult.Failed("ID token rejected: Issued for another app")
                claims.nonce != nonce -> SignInResult.Failed("ID token rejected: Nonce does not match this sign-in")
                else -> SignInResult.Success(
                    LinkedAccount(
                        provider = ProviderId.GOOGLE,
                        subject = claims.subject,
                        displayName = google.displayName ?: google.id,
                        email = google.id,
                    ),
                )
            }
        } catch (e: GoogleIdTokenParsingException) {
            SignInResult.Failed("Unreadable Google credential: ${e.message}")
        } catch (e: IllegalArgumentException) {
            SignInResult.Failed("Unreadable Google ID token: ${e.message}")
        }
    }

    private companion object {
        val GoogleTypes = setOf(
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
        )
    }

    /** Lets the account picker show again next time instead of signing straight back in. */
    suspend fun signOut(activity: Activity) {
        runCatching {
            CredentialManager.create(activity).clearCredentialState(androidx.credentials.ClearCredentialStateRequest())
        }
    }
}
