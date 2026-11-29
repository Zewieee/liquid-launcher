package local.launcherfix;
import com.gathin.tvhome.MainActivity;
import com.gathin.tvhome.AppAdapter;
import java.util.*;
public final class TileUpdates {
    private static boolean same(AppAdapter.Entry a,AppAdapter.Entry b){
        if(a==b)return true;
        if(a==null||b==null)return false;
        return a.kind==b.kind && Objects.equals(a.name,b.name)&&Objects.equals(a.label,b.label)&&Objects.equals(a.material,b.material)
            && a.iconColor==b.iconColor && a.centeredIcon==b.centeredIcon && a.seedAccent==b.seedAccent
            && ImageCache.token(a.banner).equals(ImageCache.token(b.banner))&&ImageCache.token(a.icon).equals(ImageCache.token(b.icon));
    }
    @SuppressWarnings("unchecked")
    public static void apply(MainActivity a,AppAdapter snapshot,List entries,List cards,int sequence){
        if(a==null||a.adapter==null||snapshot==null)return;
        AppAdapter live=a.adapter;boolean layout=live.docked!=snapshot.docked || live.emptySlots!=snapshot.emptySlots;
        FolderTiles.publish(live,snapshot);
        live.leanbackPackages=snapshot.leanbackPackages;live.docked=snapshot.docked;live.emptySlots=snapshot.emptySlots;a.cards=cards;
        List<AppAdapter.Entry> desired=entries==null?Collections.emptyList():(List<AppAdapter.Entry>)entries;
        int edits=ListDelta.apply(live.items,desired,row->row==null||row.component==null?"":row.component.flattenToString(),TileUpdates::same,new ListDelta.Sink(){
            public void inserted(int at){live.tileInserted(at);}public void removed(int at){live.tileRemoved(at);}
            public void moved(int from,int to){live.tileMoved(from,to);}public void changed(int at){live.tileChanged(at);}
        });
        if(layout)for(int i=0;i<live.items.size();i++)live.tileChanged(i);
        if(edits>0||layout){if(a.heroArtCache!=null)a.heroArtCache.clear();a.heroArtKey=null;}
        a.packageSequence=sequence;
    }
}
