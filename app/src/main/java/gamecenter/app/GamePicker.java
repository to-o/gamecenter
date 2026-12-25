package gamecenter.app;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import gamecenter.core.SystemObservation;
import java.util.*;
import java.util.function.Consumer;

/** Only launcher activities visible to the normal app. Never forward a component to root. */
final class GamePicker {
    record Entry(ComponentName component,String label,boolean game) {}
    private static Intent launcher(){
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    }
    static List<Entry> load(Activity a){
        PackageManager pm=a.getPackageManager();
        String recent=a.getPreferences(0).getString("lastChoice","");
        Map<ComponentName,Entry> found=new LinkedHashMap<>();
        for(var row:pm.queryIntentActivities(launcher(),0)){
            var info=row.activityInfo;
            if(info==null || !info.exported || !info.enabled || !info.applicationInfo.enabled
                    || info.packageName.equals(a.getPackageName()) || info.packageName.equals(SystemObservation.PACKAGE)
                    || (info.permission!=null && a.checkSelfPermission(info.permission)!=PackageManager.PERMISSION_GRANTED))continue;
            var key=new ComponentName(info.packageName,info.name);
            boolean game=info.applicationInfo.category==ApplicationInfo.CATEGORY_GAME
                || (info.applicationInfo.flags & ApplicationInfo.FLAG_IS_GAME)!=0;
            String label=row.loadLabel(pm).toString().replace('\n',' ').trim();
            found.put(key,new Entry(key,label,game));
        }
        var entries=new ArrayList<>(found.values());
        entries.sort(Comparator.comparingInt((Entry e)->e.component().flattenToString().equals(recent)?0:e.game()?1:2)
            .thenComparing(Entry::label,String.CASE_INSENSITIVE_ORDER));
        return entries;
    }
    static void show(Activity a,List<Entry> all,Consumer<Entry> choose){
        var box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        var search=new EditText(a);
        search.setSingleLine(true);
        search.setHint("搜索游戏、模拟器或包名");
        search.setTextSize(15);
        box.addView(search);
        var list=new ListView(a);
        var rows=new ArrayList<>(all);
        var adapter=new ArrayAdapter<Entry>(a,android.R.layout.simple_list_item_2,android.R.id.text1,rows){
            @Override public View getView(int pos,View recycled,ViewGroup parent){
                View v=super.getView(pos,recycled,parent);
                Entry item=getItem(pos);
                TextView title=v.findViewById(android.R.id.text1), sub=v.findViewById(android.R.id.text2);
                title.setText(item.label());title.setSingleLine(true);
                sub.setText((item.game()?"游戏 · ":"")+item.component().getPackageName());
                sub.setSingleLine(true);
                return v;
            }
        };
        list.setAdapter(adapter);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){
                String q=s.toString().trim().toLowerCase(Locale.ROOT);
                rows.clear();
                for(Entry e:all)if((e.label()+" "+e.component().getPackageName()).toLowerCase(Locale.ROOT).contains(q))rows.add(e);
                adapter.notifyDataSetChanged();
                list.setSelection(0);
            }
        });
        box.addView(list,new LinearLayout.LayoutParams(-1,0,1f));
        var dialog=new AlertDialog.Builder(a).setTitle("选择应用 · 游戏优先").setView(box)
            .setNegativeButton("取消",null).create();
        list.setOnItemClickListener((parent,v,pos,id)->{
            Entry entry=rows.get(pos);
            dialog.dismiss();
            choose.accept(entry);
        });
        list.setFocusableInTouchMode(true);
        list.requestFocus();
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
    }
    static void open(Activity a,Entry e,int display){
        var d=a.getSystemService(DisplayManager.class).getDisplay(display);
        if(display<=1 || d==null || !d.isValid() || !a.hasWindowFocus()
            || a.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked())
            throw new IllegalStateException("display unavailable");
        Intent intent=launcher().setComponent(e.component()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if(!a.getSystemService(android.app.ActivityManager.class).isActivityStartAllowedOnDisplay(a,display,intent))
            throw new SecurityException("display denied");
        a.startActivity(intent,ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle());
    }
}
