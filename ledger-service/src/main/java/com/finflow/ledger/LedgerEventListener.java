package com.finflow.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.Topics;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferReversed;

@Component
public class LedgerEventListener {

    private static final Logger log = LoggerFactory.getLogger(LedgerEventListener.class);

    private final ObjectMapper mapper;
    private final LedgerService ledger;

    public LedgerEventListener(ObjectMapper mapper, LedgerService ledger) {
        this.mapper = mapper;
        this.ledger = ledger;
    }

    @KafkaListener(topics = Topics.TRANSFER_EVENTS, groupId = "ledger-service")
    void onMessage(String payload) throws JsonProcessingException {
        FinflowMessage message = mapper.readValue(payload, FinflowMessage.class);
        if (message instanceof TransferCompleted completed) {
            boolean posted = ledger.postTransfer(completed.transferId(), completed.fromAccountId(),
                    completed.toAccountId(), completed.amount(), completed.currency());
            if (posted) {
                log.info("Recorded transfer {} in the ledger", completed.transferId());
            } else {
                log.debug("Transfer {} already in the ledger; ignoring duplicate", completed.transferId());
            }
        } else if (message instanceof TransferReversed reversed) {
            // Same topic and same key as TransferCompleted, so the original is always posted first.
            boolean posted = ledger.postReversal(reversed.transferId());
            if (posted) {
                log.info("Recorded the reversal of transfer {} in the ledger", reversed.transferId());
            } else {
                log.debug("Transfer {} already reversed in the ledger; ignoring duplicate", reversed.transferId());
            }
        }
        // TransferFailed and other events need no ledger entry: no money moved, or it was refunded.
    }
}
