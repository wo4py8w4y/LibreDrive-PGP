package org.libredrive.app.domain.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.libredrive.app.domain.model.OAuthClientCredentials

sealed interface CredentialsParseResult {
    data class Success(val credentials: OAuthClientCredentials) : CredentialsParseResult
    data class Error(val userMessage: String) : CredentialsParseResult
}

object CredentialsJsonParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val clientIdSuffix = ".apps.googleusercontent.com"

    fun isValidClientId(clientId: String): Boolean {
        val trimmed = clientId.trim()
        return trimmed.endsWith(clientIdSuffix) &&
            trimmed.length > clientIdSuffix.length + 3 &&
            !trimmed.contains(' ') &&
            !trimmed.contains('\n')
    }

    fun parse(rawJson: String): CredentialsParseResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return CredentialsParseResult.Error("The selected file is empty. Please choose the JSON file downloaded from Google Cloud Console.")
        }

        val root: JsonObject = try {
            json.parseToJsonElement(trimmed).jsonObject
        } catch (_: Exception) {
            return CredentialsParseResult.Error(
                "This file is not valid JSON. Download the OAuth client JSON directly from Google Cloud Console (Clients -> Download JSON).",
            )
        }

        if (root.containsKey("web") && !root.containsKey("installed")) {
            return CredentialsParseResult.Error(
                "You selected a 'Web application' OAuth client. LibreDrive needs a 'Desktop app' OAuth client so Google accepts the secure local loopback redirect. Create a new client in Google Cloud Console with Application type set to 'Desktop app'.",
            )
        }

        val installed = root["installed"] as? JsonObject
            ?: return CredentialsParseResult.Error(
                "Missing 'installed' section. Make sure you created an OAuth 2.0 client with Application type 'Desktop app' and downloaded its JSON file.",
            )

        val clientId = installed["client_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!isValidClientId(clientId)) {
            return CredentialsParseResult.Error(
                "Invalid client_id found. Expected a Google OAuth Client ID ending in '.apps.googleusercontent.com'.",
            )
        }

        val clientSecret = installed["client_secret"]?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        return CredentialsParseResult.Success(
            OAuthClientCredentials(
                clientId = clientId,
                clientSecret = clientSecret,
            ),
        )
    }
}
