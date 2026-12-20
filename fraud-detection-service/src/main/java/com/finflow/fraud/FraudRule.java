package com.finflow.fraud;

import java.math.BigDecimal;

/**
 * AMOUNT_THRESHOLD uses amountThreshold; VELOCITY uses maxTransfers and windowSeconds.
 * The unused fields of a rule are null.
 */
public record FraudRule(String code, boolean enabled, BigDecimal amountThreshold,
                        Integer maxTransfers, Integer windowSeconds) {
}
