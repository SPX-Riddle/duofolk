package com.duofolk.admin;

import com.duofolk.admin.dto.AdminView;
import com.duofolk.admin.entity.AdminAccountDO;
import com.duofolk.admin.model.AdminRole;
import com.duofolk.admin.model.AdminStatus;

record AdminAccount(
        long id,
        String username,
        String passwordHash,
        AdminRole role,
        AdminStatus status,
        boolean mustChangePassword,
        long version) {
    static AdminAccount from(AdminAccountDO row) {
        return new AdminAccount(
                row.getId(),
                row.getUsername(),
                row.getPasswordHash(),
                row.getRole(),
                row.getStatus(),
                row.isMustChangePassword(),
                row.getAuthVersion());
    }

    AdminView view() {
        return new AdminView(Long.toString(id), username, role.value(), status.value(), mustChangePassword);
    }

    // Avoid accidentally exposing password hashes through logging.
    @Override
    public String toString() {
        return "AdminAccount[id=" + id + "]";
    }
}
