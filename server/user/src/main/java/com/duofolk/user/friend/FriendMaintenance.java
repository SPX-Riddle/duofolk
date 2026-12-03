package com.duofolk.user.friend;

import com.duofolk.common.redis.TaskLeases;
import com.duofolk.user.UserSchedules;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes expired friend requests, on the replica holding the task's lease. */
@Component
public class FriendMaintenance {
    private final FriendService friends;
    private final TaskLeases leases;

    public FriendMaintenance(FriendService friends, TaskLeases leases) {
        this.friends = friends;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = UserSchedules.FRIEND_MAINTENANCE_DELAY_MS,
            initialDelay = UserSchedules.FRIEND_MAINTENANCE_DELAY_MS,
            scheduler = "friendMaintenanceScheduler")
    public void clean() {
        leases.run(UserSchedules.FRIEND_MAINTENANCE_LEASE, friends::clean);
    }
}
