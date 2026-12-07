package app.pixelshade;

import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Gives the shade the list of notifications and lets it dismiss them. */
public class NotifService extends NotificationListenerService {
    static NotifService instance;
    static Runnable onChange;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Runnable FIRE = () -> {
        if (onChange != null) {
            onChange.run();
        }
    };

    private static void changed() {
        H.removeCallbacks(FIRE);
        H.postDelayed(FIRE, 50);
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        changed();
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
        changed();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
        changed();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap) {
        changed();
    }

    @Override
    public void onNotificationRankingUpdate(RankingMap rankingMap) {
        changed();
    }
}
