package app.freefall.mobile.data

/** A failure to show the user: what happened, whether retrying can help, and what to do. */
class ApiException(
    val code: String,
    override val message: String,
    val retryable: Boolean = false,
    val nextStep: String? = null,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    companion object {
        fun fromBody(body: ErrorBody, status: Int? = null) =
            ApiException(body.code, body.message, body.retryable, body.nextStep, status)

        fun network(cause: Throwable) = ApiException(
            code = "network",
            message = "Can't reach the Freefall server.",
            retryable = true,
            nextStep = "Check that the server is running and, on USB, that `adb reverse tcp:8000 tcp:8000` is set.",
            cause = cause,
        )

        fun unexpected(status: Int) = ApiException(
            code = "http_$status",
            message = "The server answered with an unexpected error ($status).",
            retryable = status >= 500,
        )

        fun badResponse(cause: Throwable) = ApiException(
            code = "bad_response",
            message = "The server's answer could not be read. Is this a Freefall server?",
            cause = cause,
        )
    }
}
