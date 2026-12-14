package notification;

public class FailingNotificationService implements NotificationService {
    @Override
    public void sendNotification(String message) {
        throw new IllegalStateException("Notification service is unavailable");
    }
}
