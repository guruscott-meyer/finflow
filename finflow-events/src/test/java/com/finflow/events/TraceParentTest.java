package com.finflow.events;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TraceParentTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN = "00f067aa0ba902b7";

    @Test
    void formatsAndParsesBackToTheSameValues() {
        String text = TraceParent.format(TRACE, SPAN, true);

        assertThat(text).isEqualTo("00-" + TRACE + "-" + SPAN + "-01");
        assertThat(TraceParent.parse(text)).isEqualTo(new TraceParent(TRACE, SPAN, true));
    }

    @Test
    void remembersWhenATraceIsNotSampled() {
        String text = TraceParent.format(TRACE, SPAN, false);

        assertThat(text).endsWith("-00");
        assertThat(TraceParent.parse(text).sampled()).isFalse();
    }

    @Test
    void upperCaseIdsAreAccepted() {
        assertThat(TraceParent.format(TRACE.toUpperCase(), SPAN.toUpperCase(), true))
                .isEqualTo("00-" + TRACE + "-" + SPAN + "-01");
    }

    @Test
    void invalidIdsProduceNoTraceParent() {
        assertThat(TraceParent.format(null, SPAN, true)).isNull();
        assertThat(TraceParent.format(TRACE, null, true)).isNull();
        assertThat(TraceParent.format("", "", true)).isNull();
        assertThat(TraceParent.format("abc", SPAN, true)).isNull();
        assertThat(TraceParent.format(TRACE, "xyz", true)).isNull();
        assertThat(TraceParent.format("0".repeat(32), SPAN, true)).isNull();
        assertThat(TraceParent.format(TRACE, "0".repeat(16), true)).isNull();
    }

    @Test
    void malformedTextParsesToNull() {
        assertThat(TraceParent.parse(null)).isNull();
        assertThat(TraceParent.parse("")).isNull();
        assertThat(TraceParent.parse("   ")).isNull();
        assertThat(TraceParent.parse("not a trace")).isNull();
        assertThat(TraceParent.parse("01-" + TRACE + "-" + SPAN + "-01")).isNull();
        assertThat(TraceParent.parse("00-" + TRACE + "-" + SPAN)).isNull();
        assertThat(TraceParent.parse("00-" + "0".repeat(32) + "-" + SPAN + "-01")).isNull();
    }
}
