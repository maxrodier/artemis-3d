package ca.artemis.game.world.speedtree;

/** Decode-time parameter dump for the tree preview's numeric oracle. */
public final class SptDebug {

    public static void dumpDefinition(byte[] sptBytes) {
        try {
            SptScene scene = SptScene.parse(sptBytes);
            SptDefinition def = SptDefinition.read(scene);
            for(int li = 0; li < def.levels.size(); li++) {
                SptDefinition.BranchLevel lv = def.levels.get(li);
                System.out.println("[tree] level " + li + ": ringSides=" + lv.ringSides
                    + " segments=" + lv.segments + " sectionSpacing=" + lv.sectionSpacing
                    + " leafLevel=" + lv.leafLevel);
            }
        } catch(Exception ex) {
            System.out.println("[tree] definition dump failed: " + ex.getMessage());
        }
    }

    private SptDebug() {}
}
