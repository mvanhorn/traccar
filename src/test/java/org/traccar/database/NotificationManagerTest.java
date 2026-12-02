package org.traccar.database;

import com.google.inject.Guice;
import com.google.inject.Injector;
import org.junit.jupiter.api.Test;
import org.traccar.broadcast.NullBroadcastService;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.model.BaseModel;
import org.traccar.model.Device;
import org.traccar.model.Event;
import org.traccar.model.Notification;
import org.traccar.model.Position;
import org.traccar.model.User;
import org.traccar.notification.NotificatorManager;
import org.traccar.notificators.NotificatorMail;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.MemoryStorage;
import org.traccar.storage.StorageException;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NotificationManagerTest {

    private static final class TestNotificatorMail extends NotificatorMail {

        private int sentCount;
        private boolean failFirst;

        TestNotificatorMail() {
            super(null, null);
        }

        @Override
        public CompletableFuture<Void> sendAsync(
                Notification notification, User user, Event event, Position position) {
            sentCount++;
            if (failFirst && sentCount == 1) {
                return CompletableFuture.failedFuture(new IllegalStateException("Delivery failed"));
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class TestCacheManager extends CacheManager {

        private final Set<Notification> notifications;
        private final Set<User> users;
        private final Device device = new Device();

        TestCacheManager(Set<Notification> notifications, Set<User> users) throws StorageException {
            super(new Config(), new MemoryStorage(), new NullBroadcastService(), null);
            this.notifications = notifications;
            this.users = users;
        }

        @Override
        public <T extends BaseModel> T getObject(Class<T> clazz, long id) {
            return clazz.cast(device);
        }

        @Override
        public Set<Notification> getDeviceNotifications(long deviceId) {
            return notifications;
        }

        @Override
        public Set<User> getNotificationUsers(long notificationId, long deviceId) {
            return users;
        }

        @Override
        public <T> T withDevice(long deviceId, Callable<T> action) throws Exception {
            return action.call();
        }
    }

    private int updateAlarmEvents(Set<User> users, int eventCount, boolean failFirst, Notification... notifications)
            throws Exception {

        Config config = new Config();
        config.setString(Keys.NOTIFICATOR_TYPES, "mail");

        TestNotificatorMail mailNotificator = new TestNotificatorMail();
        mailNotificator.failFirst = failFirst;
        Injector injector = Guice.createInjector(
                binder -> binder.bind(NotificatorMail.class).toInstance(mailNotificator));

        NotificationManager notificationManager = new NotificationManager(
                config, new MemoryStorage(),
                new TestCacheManager(new LinkedHashSet<>(List.of(notifications)), users),
                null, new NotificatorManager(injector, config), null);

        Map<Event, Position> events = new LinkedHashMap<>();
        for (int i = 0; i < eventCount; i++) {
            Event event = new Event(Event.TYPE_ALARM, 1);
            event.setId(i + 1);
            event.set(Position.KEY_ALARM, "sos");
            events.put(event, new Position());
        }
        notificationManager.updateEvents(events);

        return mailNotificator.sentCount;
    }

    private Notification alarm(long id, String notificators) {
        Notification notification = new Notification() {
            @Override
            public Set<String> getNotificatorsTypes() {
                // Exercise the failed lookup before dispatching mail.
                var channels = new LinkedHashSet<>(super.getNotificatorsTypes());
                if (channels.remove("mail")) {
                    channels.add("mail");
                }
                return channels;
            }
        };
        notification.setId(id);
        notification.setType(Event.TYPE_ALARM);
        notification.setNotificators(notificators);
        notification.set("alarms", "sos");

        return notification;
    }

    @Test
    public void testUpdateEventsDisabledNotificator() throws Exception {

        User firstUser = new User();
        firstUser.setId(1);
        User secondUser = new User();
        secondUser.setId(2);

        assertEquals(2, updateAlarmEvents(Set.of(firstUser, secondUser), 1, false, alarm(1, "sms,mail")));
    }

    @Test
    public void testUpdateEventsNoAvailableNotificators() throws Exception {

        User user = new User();
        user.setId(1);

        assertEquals(0, updateAlarmEvents(Set.of(user), 1, false, alarm(1, "sms"), alarm(2, "unknown"), alarm(3, "")));
    }

    @Test
    public void testRemainingNotificationsAndEventsAfterFailure() throws Exception {
        assertEquals(4, updateAlarmEvents(Set.of(new User()), 2, true,
                alarm(1, "unknown,mail"), alarm(2, "mail")));
    }

}
