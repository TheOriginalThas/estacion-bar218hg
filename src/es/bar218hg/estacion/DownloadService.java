package es.bar218hg.estacion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * v4.19: servicio en primer plano SOLO mientras baja el
 * histórico, para que minimizar la app no corte la descarga
 * (Android no mata el proceso y la conexión Bluetooth sigue).
 * No hace trabajo propio: la cola sigue en MainActivity, que
 * lo arranca al empezar la descarga y lo para al terminar o
 * cancelarse. Tipo connectedDevice, el de una conexión
 * Bluetooth activa; los permisos declarados son normales
 * (sin diálogo) y no se pide permiso de notificaciones: si el
 * usuario no lo concede, la notificación puede no verse en la
 * cortina, pero el servicio y la descarga siguen igual.
 */
public class DownloadService extends Service {

    private static final String CHANNEL_ID = "descarga_historico";
    private static final int NOTIFICATION_ID = 1;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Descarga de histórico",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                    "Aviso mientras se descarga el histórico "
                            + "de la estación");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(
                this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(
                this, CHANNEL_ID)
                .setContentTitle("Estación BAR218HG")
                .setContentText(
                        "Descargando el histórico de la estación…")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
