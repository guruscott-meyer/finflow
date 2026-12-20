package com.finflow.transfer;

public enum TransferStatus {
    /** Accepted; waiting for the sender to be debited. */
    PENDING,
    /** Sender debited; waiting for the receiver to be credited. */
    DEBITED,
    /** Receiver could not be credited; refunding the sender. */
    COMPENSATING,
    COMPLETED,
    FAILED,
    REVERSING,
    REVERSED,
    REVERSAL_FAILED;
}
