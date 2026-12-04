package com.robot.mes;

import org.springframework.http.HttpStatus;

public class FeishuIntegrationException extends IllegalStateException {
    public final HttpStatus status;

    public FeishuIntegrationException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public FeishuIntegrationException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }
}
