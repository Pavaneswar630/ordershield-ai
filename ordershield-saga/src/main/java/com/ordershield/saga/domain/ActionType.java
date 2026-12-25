package com.ordershield.saga.domain;

public enum ActionType {
    STANDARD_REFUND,
    NO_RETURN_REFUND,
    HIGH_VALUE_REFUND,
    SAGA_COMPENSATION
}
