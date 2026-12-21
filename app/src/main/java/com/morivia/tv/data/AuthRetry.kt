package com.morivia.tv.data

/**
 * Server trouble on a sign-in call is asked once more at once, as Nuvio TV does (it asks its second address; Morivia
 * has one server, so it asks that one again): a gateway or server error, or a connection that could not be made.
 * A plain timeout and any other answer are not asked again here.
 */
object AuthRetry {
    fun status(code: Int): Boolean = code == 408 || code in 500..504 || code in 520..526 || code == 530

    fun error(e: Throwable): Boolean = e is java.net.UnknownHostException || e is java.net.ConnectException ||
        e is java.net.NoRouteToHostException || e is javax.net.ssl.SSLException
}
