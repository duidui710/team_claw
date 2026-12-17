package vip.mate.llm.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class TestResult {
    private boolean success;
    private long latencyMs;
    private String message;
    private String errorMessage;

    @JsonIgnore private int httpStatus;
    @JsonIgnore private String gatewayRequestId;
    @JsonIgnore private boolean transportFailure;

    public TestResult(boolean success, long latencyMs, String message, String errorMessage) {
        this.success = success;
        this.latencyMs = latencyMs;
        this.message = message;
        this.errorMessage = errorMessage;
    }

    public static TestResult ok(long latencyMs, String message) {
        return new TestResult(true, latencyMs, message, null);
    }

    public static TestResult fail(long latencyMs, String errorMessage) {
        return new TestResult(false, latencyMs, null, errorMessage);
    }
}
