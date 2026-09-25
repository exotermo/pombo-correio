package io.messager.core.application;

/** Port the use cases use to report operational counters without depending on a metrics library. */
public interface OperationalEvents {
    void tokenIssued(String tokenUse);
    void tokenFailed(String reason);
    void webhookDelivery(String status);
    void webhookFailure(String reason);
    void webhookRetry();
    void messageReceived(String channel);
    void messageSent(String channel);
    void messageFailed(String channel);
    void heartbeat();
    void channelStatusChange(String channel, String status);
    void rateLimited(String scope);

    OperationalEvents NOOP = new OperationalEvents() {
        public void tokenIssued(String tokenUse) { }
        public void tokenFailed(String reason) { }
        public void webhookDelivery(String status) { }
        public void webhookFailure(String reason) { }
        public void webhookRetry() { }
        public void messageReceived(String channel) { }
        public void messageSent(String channel) { }
        public void messageFailed(String channel) { }
        public void heartbeat() { }
        public void channelStatusChange(String channel, String status) { }
        public void rateLimited(String scope) { }
    };
}
