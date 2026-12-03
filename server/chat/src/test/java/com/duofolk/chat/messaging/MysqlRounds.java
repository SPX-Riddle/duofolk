package com.duofolk.chat.messaging;

import com.mysql.cj.MysqlConnection;
import com.mysql.cj.Query;
import com.mysql.cj.interceptors.QueryInterceptor;
import com.mysql.cj.log.Log;
import com.mysql.cj.protocol.Resultset;
import com.mysql.cj.protocol.ServerSession;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Counts the requests the driver sends to MySQL: several statements sent together are one round trip, while the
 * server's {@code Questions} counts each of them. Installed with the {@code queryInterceptors} URL parameter; the
 * access counter's own status queries are left out.
 */
public final class MysqlRounds implements QueryInterceptor {
    private static final AtomicLong SENT = new AtomicLong();

    static long count() {
        return SENT.get();
    }

    @Override
    public QueryInterceptor init(MysqlConnection connection, Properties properties, Log log) {
        return this;
    }

    @Override
    public <T extends Resultset> T preProcess(Supplier<String> sql, Query interceptedQuery) {
        String text = sql.get();
        if (text == null || !text.startsWith("SHOW GLOBAL STATUS")) {
            SENT.incrementAndGet();
        }
        return null;
    }

    @Override
    public boolean executeTopLevelOnly() {
        return true;
    }

    @Override
    public void destroy() {}

    @Override
    public <T extends Resultset> T postProcess(
            Supplier<String> sql, Query interceptedQuery, T originalResultSet, ServerSession serverSession) {
        return null;
    }
}
