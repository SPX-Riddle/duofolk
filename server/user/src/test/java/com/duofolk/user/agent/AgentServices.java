package com.duofolk.user.agent;

import com.duofolk.common.test.TestMybatis;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import org.springframework.transaction.PlatformTransactionManager;

/** The Agent service as the application wires it, with the friend cache its redemptions fence. */
final class AgentServices {
    private AgentServices() {}

    static AgentService of(
            UserTestSupport db,
            PlatformTransactionManager manager,
            UserEvents events,
            UserIdGenerator userIds,
            FriendDirectory friends) {
        var transactions = new AgentTransactions(
                db.users, db.agents, db.credentials, db.onboarding, db.friends, userIds, events, 10);
        transactions.setFriendDirectory(friends);
        return new AgentService(
                db.agents,
                db.onboarding,
                TestMybatis.transactional(transactions, manager),
                "https://example.org",
                "",
                10);
    }
}
