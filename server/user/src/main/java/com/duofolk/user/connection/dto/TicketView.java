package com.duofolk.user.connection.dto;

import java.time.Instant;

public record TicketView(String ticket, Instant expiresAt, String url) {}
