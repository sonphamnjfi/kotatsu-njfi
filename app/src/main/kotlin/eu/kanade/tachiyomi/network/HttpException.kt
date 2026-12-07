package eu.kanade.tachiyomi.network

/**
 * Exception that handles HTTP codes considered not successful by OkHttp.
 */
class HttpException(val code: Int) : IllegalStateException("HTTP error $code")
