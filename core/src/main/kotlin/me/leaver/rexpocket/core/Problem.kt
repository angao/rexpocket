package me.leaver.rexpocket.core

/** Where something went wrong, so the UI can say it in the user's words instead of the exception's. */
enum class Trouble {
    /** The host could not be reached at all: refused, no route, unknown name. */
    Unreachable,

    /** The host took the connection, or the request, and did not answer in time. */
    TimedOut,

    /** A connection that was up went away. */
    Dropped,

    /** Rex answered with an error; [Problem.detail] is its message. */
    Rejected,

    /** The action needs a connection or a session that is not there yet. */
    NotReady,

    /** The host is on a tailnet and the phone has not joined one. */
    TailnetNotJoined,

    /** The app's own Tailscale node could not start. */
    Tailnet,

    /** The machine's SSH key has not been confirmed yet; [Problem.detail] is its fingerprint. */
    SshHostKeyUnknown,

    /** The machine's SSH key is not the one that was trusted; [Problem.detail] is the new one. */
    SshHostKeyChanged,

    /** SSH refused the key, or the key could not be read. */
    SshAuth,

    /** SSH reached the machine, but Rex is not installed or cannot run there. */
    SshCommand,

    Other,
}

data class Problem(val trouble: Trouble, val detail: String?)

/** An action failed while the connection itself is fine. [id] tells two equal failures apart. */
data class Notice(val id: Long, val problem: Problem)

/** Rex took the request, or the connection, and did not answer in time. Not a cancellation. */
internal class RexTimeoutException(message: String) : Exception(message)

/** The control connection closed after it was up. */
internal class ConnectionDroppedException(message: String, cause: Throwable?) : Exception(message, cause)

/** An action that needs a connection, a session or a pane before there is one. */
class NotReadyException(message: String) : IllegalStateException(message)

/**
 * OkHttp can reduce a failure under a socket it was given to "exhausted all routes", dropping the
 * reason. When the transport knows what happened, and the generic failure says nothing specific,
 * the transport's exception is the one the person needs to see.
 */
internal fun Throwable.explainedBy(transport: Throwable?): Throwable {
    if (transport == null) return this
    return when (toProblem().trouble) {
        Trouble.Other, Trouble.Unreachable, Trouble.TimedOut -> transport
        else -> this
    }
}

/** Classifies by exception type along the cause chain; the message is kept as detail. */
fun Throwable.toProblem(): Problem {
    var sshHostKey: SshHostKeyException? = null
    var sshAuth: SshAuthException? = null
    var sshCommand: SshCommandException? = null
    var rexCall: RexCallException? = null
    var timedOut = false
    var unreachable = false

    var cur: Throwable? = this
    while (cur != null) {
        when (cur) {
            is SshHostKeyException -> if (sshHostKey == null) sshHostKey = cur

            is SshAuthException -> if (sshAuth == null) sshAuth = cur

            is SshCommandException -> if (sshCommand == null) sshCommand = cur

            is RexCallException -> if (rexCall == null) rexCall = cur

            is RexTimeoutException, is java.net.SocketTimeoutException -> timedOut = true

            // EOF during the handshake: the port took the connection and closed it, nothing is listening.
            is java.net.ConnectException,
            is java.net.UnknownHostException,
            is java.net.NoRouteToHostException,
            is java.io.EOFException,
            -> unreachable = true
        }
        cur = cur.cause
    }

    sshHostKey?.let { ssh ->
        return Problem(
            if (ssh.changed) Trouble.SshHostKeyChanged else Trouble.SshHostKeyUnknown,
            ssh.fingerprint,
        )
    }
    sshAuth?.let { return Problem(Trouble.SshAuth, it.message) }
    sshCommand?.let { return Problem(Trouble.SshCommand, it.message) }

    val trouble = when {
        this is ConnectionDroppedException -> Trouble.Dropped
        this is NotReadyException -> Trouble.NotReady
        rexCall != null -> Trouble.Rejected
        timedOut -> Trouble.TimedOut
        unreachable -> Trouble.Unreachable
        else -> Trouble.Other
    }
    return Problem(trouble, (rexCall ?: this).message)
}
