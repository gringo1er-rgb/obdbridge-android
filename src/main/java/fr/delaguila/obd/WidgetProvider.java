package fr.delaguila.obd;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.widget.RemoteViews;

/** Widget d'accueil : vitesse, régime, température liquide. */
public class WidgetProvider extends android.appwidget.AppWidgetProvider {

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) render(ctx, mgr, id);
    }

    static void pushAll(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, WidgetProvider.class));
        for (int id : ids) render(ctx, mgr, id);
    }

    private static void render(Context ctx, AppWidgetManager mgr, int id) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);
        Double sp = Bus.values.get("speed");
        Double rpm = Bus.values.get("rpm");
        Double cool = Bus.values.get("coolant");
        v.setTextViewText(R.id.w_speed, sp == null ? "—" : String.valueOf(sp.intValue()));
        v.setTextViewText(R.id.w_rpm, rpm == null ? "—" : String.valueOf(rpm.intValue()) + " tr/min");
        v.setTextViewText(R.id.w_sub, Bus.state.equals("ready")
                ? (cool == null ? "OK" : ("Eau " + cool.intValue() + " °C")) +
                  " · " + Bus.transport + " · " + Bus.deviceName
                : "OBD " + Bus.state);
        mgr.updateAppWidget(id, v);
    }
}
