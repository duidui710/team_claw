package vip.mate.tool.search;

/** Stable, non-sensitive failure category for company-search user messages. */
public class CiicSearchException extends RuntimeException {
    public enum Reason { CONFIGURATION, TIMEOUT, AUTHENTICATION, RATE_LIMIT, NETWORK, SERVICE, INVALID_RESPONSE, INTERRUPTED }
    private final Reason reason;

    public CiicSearchException(Reason reason) {
        super("Company search failed: " + reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static CiicSearchException httpStatus(int status) {
        return new CiicSearchException(status == 401 || status == 403 ? Reason.AUTHENTICATION
                : status == 429 ? Reason.RATE_LIMIT
                : status == 408 || status == 504 ? Reason.TIMEOUT : Reason.SERVICE);
    }
}
