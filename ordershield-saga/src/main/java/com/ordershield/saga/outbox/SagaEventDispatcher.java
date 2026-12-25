package com.ordershield.saga.outbox;

import com.ordershield.saga.domain.SagaEventRecord;

public interface SagaEventDispatcher {
    void dispatch(SagaEventRecord event);
}
