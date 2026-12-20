package com.finflow.events;

public final class Topics {

    /** Commands to the account service. Key: accountId (keeps one account's commands in order). */
    public static final String ACCOUNT_COMMANDS = "account.commands";

    /** Results from the account service. Key: transferId. */
    public static final String ACCOUNT_EVENTS = "account.events";

    /** Outcome of transfers, consumed by ledger, fraud and notification. Key: transferId. */
    public static final String TRANSFER_EVENTS = "transfer.events";
    
    public static final String FRAUD_EVENTS = "fraud.events";

    private Topics() {
    }
}
