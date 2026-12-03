package com.duofolk.user.account.dto;

import java.time.Instant;

public record InvitationView(String code, String batchId, String status, String usedEmail, Instant usedAt) {}
