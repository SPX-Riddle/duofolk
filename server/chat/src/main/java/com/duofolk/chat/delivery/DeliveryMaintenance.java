package com.duofolk.chat.delivery;

import com.duofolk.chat.ChatSchedules;
import com.duofolk.common.redis.TaskLeases;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The delivery scan runs on the replica holding its lease, so its wakeups and stop requests go out once. */
@Component
public class DeliveryMaintenance {
    private final DeliveryWorker worker;
    private final TaskLeases leases;

    public DeliveryMaintenance(DeliveryWorker worker, TaskLeases leases) {
        this.worker = worker;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = ChatSchedules.DELIVERY_DELAY_MS,
            initialDelay = ChatSchedules.DELIVERY_DELAY_MS,
            scheduler = "chatDeliveryScheduler")
    public void scan() {
        leases.run(ChatSchedules.DELIVERY_LEASE, worker::scan);
    }
}
