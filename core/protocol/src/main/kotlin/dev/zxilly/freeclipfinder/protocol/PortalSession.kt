package dev.zxilly.freeclipfinder.protocol

import io.ktor.http.Url
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

interface PortalSession {
    fun fields(url: Url = Url(PortalApi.BASE)): Map<String, String>
    fun records(): List<CookieRecord>

    companion object {
        private val csrfNames = listOf("CSRFToken", "hicloud_csrf", "csrf_token")

        fun csrf(fields: Map<String, String>): String? = csrfNames.firstNotNullOfOrNull { fields[it]?.takeIf(String::isNotBlank) }

        fun valid(fields: Map<String, String>): Boolean = csrf(fields) != null && !fields["USER_ID"].isNullOrBlank() &&
            (!fields["JSESSIONID"].isNullOrBlank() || !fields["hwwafsesid"].isNullOrBlank())
    }
}

@Serializable
class CookieRecord(@SerialName("host") val host: String, @SerialName("header") val header: String)
