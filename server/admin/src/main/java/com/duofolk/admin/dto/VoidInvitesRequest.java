package com.duofolk.admin.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Voids one batch or an explicit list of codes, never both. */
public record VoidInvitesRequest(
        String operationId,
        String batchId,
        @Size(min = 1, max = 1000) List<String> codes) {
    @AssertTrue public boolean isSingleTarget() {
        return (batchId == null) != (codes == null);
    }
}
