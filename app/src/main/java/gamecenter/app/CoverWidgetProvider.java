package gamecenter.app;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

/** Samsung Flex Window entry point; only opens UI, never starts root or changes policy. */
public final class CoverWidgetProvider extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids){
        for(int id:ids){
            RemoteViews view=new RemoteViews(context.getPackageName(),R.layout.gc_cover_widget);
            Intent intent=new Intent(context,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            // Samsung's documented Z Flip5 Flex Window ID is 1; do not assume it on other models.
            if(Build.MANUFACTURER.equalsIgnoreCase("samsung")&&Build.MODEL.startsWith("SM-F731")){
                ActivityOptions options=ActivityOptions.makeBasic().setLaunchDisplayId(1);
                PendingIntent pi=PendingIntent.getActivity(context,id,intent,
                    PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE,options.toBundle());
                view.setOnClickPendingIntent(R.id.gc_cover_open,pi);
            }else{
                view.setTextViewText(R.id.gc_cover_open,"请通过系统应用入口打开");
            }
            manager.updateAppWidget(id,view);
        }
    }
}
