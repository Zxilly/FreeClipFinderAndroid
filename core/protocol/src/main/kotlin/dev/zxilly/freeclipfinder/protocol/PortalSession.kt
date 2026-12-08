package dev.zxilly.freeclipfinder.protocol

import io.ktor.http.Url
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

interface PortalSession {
    fun fields(url: Url = Url(PortalApi.BASE)): Map<String, String>
    fun records(): List<CookieRecord>

    companion object {
        private val csrfNames = listOf("CSRFToken", "hicloud_csrf", "csrf_token")

        // The portal sets the account cookie as USER_ID or userId depending on
        // the login path; both name the same field.
        private val userNames = listOf("USER_ID", "userId")

        fun csrf(fields: Map<String, String>): String? = csrfNames.firstNotNullOfOrNull { fields[it]?.takeIf(String::isNotBlank) }

        fun user(fields: Map<String, String>): String? = userNames.firstNotNullOfOrNull { fields[it]?.takeIf(String::isNotBlank) }

        fun valid(fields: Map<String, String>): Boolean = csrf(fields) != null && user(fields) != null &&
            (!fields["JSESSIONID"].isNullOrBlank() || !fields["hwwafsesid"].isNullOrBlank())
    }
}

@Serializable
class CookieRecord(@SerialName("host") val host: String, @SerialName("header") val header: String)
