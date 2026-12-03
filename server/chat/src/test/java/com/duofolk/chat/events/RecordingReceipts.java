package com.duofolk.chat.events;

import com.duofolk.common.web.InternalServiceClient;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Records the cleanup receipts chat sends; {@link #fail} makes the user service refuse them. */
public final class RecordingReceipts extends AccountEventReceiptClient {
    public final List<Receipt> sent = new CopyOnWriteArrayList<>();
    public volatile boolean fail;

    public RecordingReceipts() {
        super((InternalServiceClient) null);
    }

    @Override
    public void send(Receipt receipt) {
        if (fail) {
            throw new IllegalStateException("Injected receipt failure");
        }
        sent.add(receipt);
    }
}
