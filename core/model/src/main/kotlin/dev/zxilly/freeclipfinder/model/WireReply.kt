package dev.zxilly.freeclipfinder.model

enum class Problem { LOGIN, REAUTH, VERIFICATION, THROTTLED, ACCOUNT, TOKEN, ACCESS, MISSING, OWNED, NETWORK, OFFLINE, FORMAT, PROTOCOL }

class ProtocolException(val code: String, val problem: Problem, val detail: String? = null) : Exception(code)

data class WireReply<out U>(val url: U, val status: Int, val body: String, val setCookies: List<String> = emptyList()) {
    fun requireSuccess(): WireReply<U> {
        if (status !in 200..299) throw ProtocolException(status.toString(), Problem.NETWORK)
        return this
    }
}
