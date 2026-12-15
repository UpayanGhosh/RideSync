package app.ridesync.fixtures;

import btools.mapcreator.OsmFastCutter;
import btools.mapcreator.PosUnifier;
import btools.mapcreator.WayLinker;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Generates a small real routing graph from the pinned upstream OSM test extract. */
public final class OfflineRoutingFixture {
    private OfflineRoutingFixture() {}
    private static File directory(File root, String name) {
        File result=new File(root,name);
        if (!result.isDirectory() && !result.mkdirs()) throw new IllegalStateException("Fixture directory unavailable");
        return result;
    }
    private static File resource(File root,String name) throws Exception {
        File out=new File(root,name);
        if(out.getParentFile()!=null) out.getParentFile().mkdirs();
        try(InputStream in=OfflineRoutingFixture.class.getResourceAsStream("/"+name)) {
            if(in==null) throw new IllegalStateException("Missing fixture resource "+name);
            Files.copy(in,out.toPath(),StandardCopyOption.REPLACE_EXISTING);
        }
        return out;
    }
    public static File prepare(File root) throws Exception {
        System.setProperty("avoidMapPolling","true");
        directory(root,"profiles");
        for(String name:new String[]{"lookups.dat","all.brf","trekking.brf","softaccess.brf","car-vario.brf"}) resource(root,"profiles/"+name);
        File map=resource(root,"dreieich.pbf");
        resource(root,"srtm_38_02.bef");resource(root,"srtm_38_03.bef");
        File nodes=directory(root,"nodes"),ways=directory(root,"ways");
        File nodes55=directory(root,"nodes55"),ways55=directory(root,"ways55");
        File border=new File(root,"border.dat"),relations=new File(root,"relations.dat"),restrictions=new File(root,"restrictions.dat");
        File lookup=new File(root,"profiles/lookups.dat"),all=new File(root,"profiles/all.brf");
        OsmFastCutter.doCut(lookup,nodes,ways,nodes55,ways55,border,relations,restrictions,all,new File(root,"profiles/trekking.brf"),new File(root,"profiles/softaccess.brf"),map,null);
        File unified=directory(root,"unified"),borderNodes=new File(root,"border-nodes.dat");
        new PosUnifier().process(nodes55,unified,border,borderNodes,root.getAbsolutePath(),null);
        File segments=directory(root,"segments");
        new WayLinker().process(unified,ways55,borderNodes,restrictions,lookup,all,segments,"rd5");
        return segments;
    }
}
