package io.messager.core.domain;

public class InvalidChannelTransitionException extends RuntimeException {
    public InvalidChannelTransitionException(ChannelStatus from, ChannelStatus to) {
        super("cannot transition channel identity from " + from + " to " + to);
    }
}
