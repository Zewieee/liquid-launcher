package local.launcherfix;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.LruCache;
import com.gathin.tvhome.AppAdapter;
import com.gathin.tvhome.Shamsi;
import com.gathin.tvhome.IconPacks;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** ConstantState only: never retains View callbacks. Returned Drawables are independent. */
public final class ImageCache {
    private static final int LIMIT=3*1024*1024;
    private static final class Stored {final Drawable.ConstantState state;final int bytes;Stored(Drawable.ConstantState s,int b){state=s;bytes=b;}}
    private static final LruCache<String,Stored> IMAGES=new LruCache<String,Stored>(LIMIT){@Override protected int sizeOf(String key,Stored value){return value.bytes;}};
    private static final LruCache<String,String> LABELS=new LruCache<>(96);
    private static final Map<Drawable,String> TOKENS=new WeakHashMap<>();
    private static final Map<String,Long> VERSIONS=new HashMap<>();
    private static long serial;
    private ImageCache(){}
    public static String configuration(Context c){return c.getResources().getConfiguration().toString();}
    private static synchronized long version(String pkg){
        Long value=VERSIONS.get(pkg);
        if(value==null){if(VERSIONS.size()>512){IMAGES.evictAll();LABELS.evictAll();VERSIONS.clear();}value=++serial;VERSIONS.put(pkg,value);}
        return value;
    }
    private static String key(Context c,ResolveInfo info){
        if(c==null||info==null||info.activityInfo==null)return null;
        String pkg=info.activityInfo.packageName;
        String srcDir=info.activityInfo.applicationInfo!=null?info.activityInfo.applicationInfo.sourceDir:"";
        return pkg+"|"+version(pkg)+"|"+info.activityInfo.name+"|"+srcDir+"|"+configuration(c);
    }
    private static int weight(Drawable d){
        if(d==null)return 0;
        if(d instanceof BitmapDrawable){Bitmap b=((BitmapDrawable)d).getBitmap();return b==null?16384:Math.max(16384,b.getAllocationByteCount());}
        if(d instanceof AdaptiveIconDrawable){AdaptiveIconDrawable a=(AdaptiveIconDrawable)d;return Math.max(16384,weight(a.getBackground())+weight(a.getForeground()));}
        if(d instanceof LayerDrawable){int total=0;LayerDrawable l=(LayerDrawable)d;for(int n=0;n<l.getNumberOfLayers();n++)total+=weight(l.getDrawable(n));return Math.max(16384,total);}
        return 65536;
    }
    private static Drawable hit(Context c,String key){
        return hit(c.getResources(),key);
    }
    private static Drawable hit(android.content.res.Resources resources,String key){
        Stored stored=IMAGES.get(key);if(stored==null)return null;
        Drawable d=stored.state.newDrawable(resources).mutate();synchronized(TOKENS){TOKENS.put(d,key);}return d;
    }
    private static Drawable keep(android.content.res.Resources resources,String key,Drawable d){
        if(d==null)return null;
        Drawable.ConstantState state=d.getConstantState();int bytes=weight(d);
        Drawable out=d;
        if(state!=null && bytes<=1024*1024){
            IMAGES.put(key,new Stored(state,bytes));
            Drawable fresh=resources!=null?state.newDrawable(resources):state.newDrawable();
            if(fresh!=null)out=fresh.mutate();
        }
        synchronized(TOKENS){TOKENS.put(out,key);}return out;
    }
    public static Drawable icon(Context c,ResolveInfo info,PackageManager pm){
        String key=key(c,info);if(key==null)return null;
        key=key+"|icon";Drawable d=hit(c,key);return d!=null?d:keep(c.getResources(),key,info.loadIcon(pm));
    }
    public static Drawable resource(Context c,int id){
        if(c==null)return null;
        String key="@resource|"+c.getPackageName()+"|"+id+"|"+configuration(c);Drawable d=hit(c,key);return d!=null?d:keep(c.getResources(),key,c.getDrawable(id));
    }
    public static Drawable packForApp(Context c,String pack,android.content.ComponentName component){
        if(c==null||pack==null||component==null)return null;
        String key=pack+"|"+version(pack)+"|packApp|"+component.flattenToString()+"|"+configuration(c);
        Drawable d=hit(c,key);return d!=null?d:keep(c.getResources(),key,IconPacks.forApp(c,pack,component));
    }
    public static Drawable packDrawable(IconPacks.Data data,String name){
        if(data==null)return null;
        String key=data.packageName+"|"+version(data.packageName)+"|packDrawable|"+data.updated+"|"+name+"|"+data.resources.getConfiguration();
        Drawable d=hit(data.resources,key);return d!=null?d:keep(data.resources,key,IconPacks.drawable(data,name));
    }
    public static Drawable banner(AppAdapter adapter,PackageManager pm,ResolveInfo info){
        if(adapter==null)return null;
        String key=key(adapter.ctx,info);if(key==null)return null;
        key=key+"|banner";Drawable d=hit(adapter.ctx,key);return d!=null?d:keep(adapter.ctx.getResources(),key,adapter.loadBanner(pm,info));
    }
    public static CharSequence label(Context c,ResolveInfo info,PackageManager pm){
        String key=key(c,info);if(key==null)return "";
        key=key+"|label";String value=LABELS.get(key);
        if(value==null){value=String.valueOf(info.loadLabel(pm));LABELS.put(key,value);}return value;
    }
    public static String token(Drawable d){
        if(d==null)return "null";
        synchronized(TOKENS){String token=TOKENS.get(d);if(token!=null)return token;}
        if(d instanceof BitmapDrawable){Bitmap b=((BitmapDrawable)d).getBitmap();if(b!=null)return "bitmap:"+System.identityHashCode(b)+":"+b.getGenerationId();}
        if(d instanceof ColorDrawable)return "color:"+((ColorDrawable)d).getColor();
        Drawable.ConstantState state=d.getConstantState();return "state:"+System.identityHashCode(state==null?d:state);
    }
    public static Drawable transform(Context c,Drawable source,int color,String material){
        if(c==null||source==null||color==0)return source;
        String key="transform|"+token(source)+"|"+color+"|"+material+"|"+configuration(c);
        Drawable d=hit(c,key);return d!=null?d:keep(c.getResources(),key,Shamsi.transform(c,source,color,material));
    }
    public static synchronized void invalidate(String pkg){
        if(pkg==null||pkg.isEmpty())return;
        VERSIONS.put(pkg,++serial);
        String prefix=pkg+"|",mid="|"+pkg+"|",packApp="|packApp|"+pkg+"/";
        for(String key:IMAGES.snapshot().keySet())if(key.startsWith(prefix)||key.contains(mid)||key.contains(packApp))IMAGES.remove(key);
        for(String key:LABELS.snapshot().keySet())if(key.startsWith(prefix))LABELS.remove(key);
    }
    public static void trim(int level){if(level>=20||level==10||level==15){IMAGES.evictAll();LABELS.evictAll();}else if(level>=5)IMAGES.trimToSize(LIMIT/2);}
}
