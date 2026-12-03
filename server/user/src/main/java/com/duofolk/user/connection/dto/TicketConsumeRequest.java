package com.duofolk.user.connection.dto;

public record TicketConsumeRequest(String ticket, String channel) {
    @Override
    public String toString() {
        return "ConsumeRequest[channel=" + channel + ", ticket=redacted]";
    }
}
