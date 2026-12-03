package com.duofolk.chat.messaging;

import com.duofolk.chat.attachment.AttachmentObjects;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.JacksonDefaults;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public final class ChatTestSupport {
    /** Change streams kept in memory; each appended event is also pushed to {@code push} as an inboxEvent frame. */
    public static class MemoryInbox extends Inbox {
        public final Map<Long, List<Map<String, Object>>> streams = new ConcurrentHashMap<>();
        /** The pushed event data, with content, by receiver. */
        public final Map<Long, List<Map<String, Object>>> pushed = new ConcurrentHashMap<>();
        /** Makes every append fail, as an unavailable Redis would. */
        public volatile boolean fail;
        /** The account records an append reads, by user; a missing one reads as empty. */
        public final Map<Long, Map<String, String>> records = new ConcurrentHashMap<>();

        private final ConnectionPush push;

        public MemoryInbox(ConnectionPush push) {
            super(null, push);
            this.push = push;
        }

        @Override
        public synchronized void append(List<Event> events) {
            if (fail) {
                throw new IllegalStateException("Injected Redis failure");
            }
            for (var event : events) {
                var stream = streams.computeIfAbsent(event.user(), user -> new CopyOnWriteArrayList<>());
                stream.add(java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(event.stored())));
                var data = new java.util.LinkedHashMap<String, Object>();
                data.put("inboxSeq", Long.toString(stream.size()));
                data.putAll(event.stored());
                data.putAll(event.content());
                pushed.computeIfAbsent(event.user(), user -> new CopyOnWriteArrayList<>())
                        .add(data);
                push.user(event.user(), Map.of("type", "inboxEvent", "data", data));
            }
        }

        @Override
        public synchronized Map<Long, Map<String, String>> append(
                List<Event> events, java.util.Collection<Long> users) {
            append(events);
            var read = new java.util.LinkedHashMap<Long, Map<String, String>>();
            for (long user : users) {
                read.put(user, records.getOrDefault(user, Map.of()));
            }
            return read;
        }

        @Override
        public int size(Map<String, Object> event) {
            return JacksonDefaults.mapper().writeValueAsBytes(event).length;
        }

        @Override
        public long current(long user) {
            return streams.getOrDefault(user, List.of()).size();
        }

        @Override
        public Page read(long user, long after, int limit) {
            var stream = streams.getOrDefault(user, List.of());
            if (after > stream.size() || stream.size() - after > KEPT) {
                return new Page(stream.size(), List.of(), false, true);
            }
            var events = new java.util.ArrayList<Map<String, Object>>();
            for (int i = (int) after; i < Math.min(stream.size(), after + limit); i++) {
                var numbered = new java.util.LinkedHashMap<String, Object>();
                numbered.put("inboxSeq", Long.toString(i + 1));
                numbered.putAll(stream.get(i));
                events.add(numbered);
            }
            return new Page(stream.size(), events, after + events.size() < stream.size(), false);
        }

        /** The events of one kind this user received, in order. */
        public List<Map<String, Object>> of(long user, String kind) {
            return streams.getOrDefault(user, List.of()).stream()
                    .filter(e -> kind.equals(e.get("kind")))
                    .toList();
        }

        /** The pushed events of one kind this user received, with their content, in order. */
        public List<Map<String, Object>> pushed(long user, String kind) {
            return pushed.getOrDefault(user, List.of()).stream()
                    .filter(e -> kind.equals(e.get("kind")))
                    .toList();
        }

        public void clear() {
            streams.clear();
            pushed.clear();
        }
    }

    public static void inject(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /**
     * The account service in memory; a remark is "Private " and the peer's ID. {@link #profiles} and
     * {@link #friendsAmong} go through {@link #profile} and {@link #friends(long, long)}, so a fake that overrides
     * those sees every user they ask about; the other batch reads answer from memory.
     */
    public static class Accounts implements ChatAccounts {
        public final Map<Long, UserProfile> users = new ConcurrentHashMap<>();
        public final Set<String> relations = ConcurrentHashMap.newKeySet();
        /** Calls of {@link #remarks}, however many pairs each asked for. */
        public final AtomicInteger remarkReads = new AtomicInteger();

        @Override
        public Map<Long, String> remarks(Map<Long, Long> peers) {
            remarkReads.incrementAndGet();
            var result = new HashMap<Long, String>();
            peers.forEach((user, peer) -> {
                if (related(user, peer)) {
                    result.put(user, "Private " + peer);
                }
            });
            return result;
        }

        @Override
        public Map<Long, String> remarksOf(long user, Collection<Long> peers) {
            var result = new HashMap<Long, String>();
            peers.stream().filter(peer -> related(user, peer)).forEach(peer -> result.put(peer, "Private " + peer));
            return result;
        }

        @Override
        public Map<Long, List<Long>> friendIds(Collection<Long> ids) {
            var result = new LinkedHashMap<Long, List<Long>>();
            ids.forEach(user -> result.put(
                    user,
                    users.keySet().stream()
                            .filter(peer -> related(user, peer))
                            .sorted()
                            .toList()));
            return result;
        }

        @Override
        public Set<Long> friendsAmong(long user, Collection<Long> peers) {
            return peers.stream().filter(peer -> friends(user, peer)).collect(Collectors.toSet());
        }

        @Override
        public Map<Long, UserProfile> profiles(Collection<Long> ids) {
            var result = new LinkedHashMap<Long, UserProfile>();
            ids.forEach(id -> result.put(id, profile(id)));
            return result;
        }

        public UserProfile profile(long id) {
            var p = users.get(id);
            if (p == null) {
                throw ChatValues.fail("NOT_FOUND");
            }
            return p;
        }

        public boolean friends(long a, long b) {
            return relations.contains(Math.min(a, b) + ":" + Math.max(a, b));
        }

        /** As the user service lists friends: only peers it knows. */
        private boolean related(long user, long peer) {
            return users.containsKey(peer) && relations.contains(Math.min(user, peer) + ":" + Math.max(user, peer));
        }

        public void add(long id, String type, Long owner) {
            users.put(
                    id,
                    new UserProfile(
                            "" + id,
                            UserType.from(type),
                            "User " + id,
                            "en",
                            null,
                            "",
                            owner == null ? null : new UserProfile.Owner("" + owner, "Owner"),
                            AccountStatus.ACTIVE));
        }

        public void friend(long a, long b) {
            relations.add(Math.min(a, b) + ":" + Math.max(a, b));
        }
    }

    public static class Objects implements AttachmentObjects {
        public final Map<String, byte[]> files = new ConcurrentHashMap<>();

        public void put(String key, Path file) {
            try {
                if (files.putIfAbsent(key, Files.readAllBytes(file)) != null) {
                    throw new IllegalStateException("Object overwritten");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public InputStream get(String key) {
            return new ByteArrayInputStream(files.get(key));
        }

        public void delete(String key) {
            files.remove(key);
        }
    }

    public static class Turns implements TurnBridge {
        public final List<Hello> hellos = new CopyOnWriteArrayList<>();

        public void agentOpened(Hello hello) {
            effect("opened:" + hello.session().connectionId());
            hellos.add(hello);
        }

        public void agentReady(Session session) {
            effect("ready:" + session.connectionId());
        }

        public void agentDisconnected(Session session) {
            effect("disconnected:" + session.connectionId());
        }

        public boolean fail;
        public final List<String> effects = new CopyOnWriteArrayList<>();

        void effect(String text) {
            if (fail) {
                throw new IllegalStateException("Injected delivery failure");
            }
            effects.add(text);
        }

        public void fanout(long c, MessageDO m, List<ConversationMemberDO> members) {
            effect("fanout:" + m.getId());
        }

        public void cancelMessage(long c, long m, String r) {
            effect("message:" + m);
        }

        public void cancelMember(long c, long u, long m, String r) {
            effect("member:" + m);
        }

        public void cancelConversation(long c, String r) {
            effect("conversation:" + c);
        }

        public void cancelOwnedBy(long owner, String r) {
            effect("owner:" + owner);
        }

        public List<Map<String, Object>> states(long c, long u, List<String> turns, List<String> messages) {
            return List.of();
        }

        public Map<String, Object> cancel(ChatActor a, Map<String, Object> r) {
            effect("cancel");
            return Map.of();
        }

        public Map<String, Object> reset(ChatActor a, long c, String r) {
            effect("reset");
            return Map.of();
        }

        public Map<String, Object> agentFrame(long a, String c, String t, Map<String, Object> d) {
            effect(t);
            return Map.of();
        }

        public void validateFullText(long c, long a, long t) {
            effect("full");
        }

        public void validateUpload(long c, long a, long t, String purpose) {
            effect("upload");
        }

        public String currentModel(long a) {
            return "test";
        }
    }

    public static class Push implements ConnectionPush {
        public final List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        public final Set<Long> online = ConcurrentHashMap.newKeySet();
        public final List<String> closed = new CopyOnWriteArrayList<>();
        public final List<Map<String, Object>> revocations = new CopyOnWriteArrayList<>();

        public void user(long user, Map<String, Object> frame) {
            frames.add(frame);
        }

        public void connection(long user, String connection, Map<String, Object> frame) {
            frames.add(frame);
        }

        public void closeConnection(long user, String connection, int code) {
            closed.add(connection + ":" + code);
        }

        public void close(long user, String credential, Long version, String except, int code) {
            revocations.add(ChatValues.map(
                    "user", user, "credential", credential, "maximumVersion", version, "except", except, "code", code));
        }

        public void deliveryAvailable(long agent) {}

        /** Wakeups sent along known routes, as {@code agent:conversation:connection}. */
        public final List<String> wakes = new CopyOnWriteArrayList<>();

        @Override
        public void deliveryAvailable(long agent, long conversation, List<ConnectionRoutes.Route> routes) {
            routes.forEach(route -> wakes.add(agent + ":" + conversation + ":" + route.connection()));
        }

        public boolean online(long user) {
            return online.contains(user);
        }

        public List<String> connections(long user) {
            return online(user) ? List.of("connection") : List.of();
        }
    }
}
