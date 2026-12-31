package ca.artemis.engine.render.scene;

/** Draw/instance/triangle counters returned by scene geometry recording. */
public class RecordStats {

    public long draws;
    public long tris;
    public long alphaTris;
    public long instances;
    public final long[] lodDraws = new long[3];
    public final long[] lodTris = new long[3];
    public final long[] lodInstances = new long[3];
    public static final int TREE_LEVELS = 5;
    public final long[] treeDraws = new long[TREE_LEVELS];
    public final long[] treeTris = new long[TREE_LEVELS];
    public final long[] treeInstances = new long[TREE_LEVELS];

    public void add(RecordStats other) {
        draws += other.draws;
        tris += other.tris;
        alphaTris += other.alphaTris;
        instances += other.instances;
        for (int i = 0; i < 3; i++) {
            lodDraws[i] += other.lodDraws[i];
            lodTris[i] += other.lodTris[i];
            lodInstances[i] += other.lodInstances[i];
        }
        for (int i = 0; i < TREE_LEVELS; i++) {
            treeDraws[i] += other.treeDraws[i];
            treeTris[i] += other.treeTris[i];
            treeInstances[i] += other.treeInstances[i];
        }
    }

    public void clear() {
        draws = tris = alphaTris = instances = 0;
        for (int i = 0; i < 3; i++) lodDraws[i] = lodTris[i] = lodInstances[i] = 0;
        for (int i = 0; i < TREE_LEVELS; i++) treeDraws[i] = treeTris[i] = treeInstances[i] = 0;
    }
}
