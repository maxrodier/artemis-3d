package ca.artemis.game.world;

import ca.artemis.engine.maths.Matrix4f;

/**
 * Gothic 3 world -> renderer coordinate conversion for instance transforms.
 * Same convention verified in Blender: M = Scale(0.01) * RotX(90) * Mirror * M_g3 * Mirror
 */
public final class G3Transforms {

    private static final float[] SCALE = {
        0.01f,0,0,0,
        0,0.01f,0,0,
        0,0,0.01f,0,
        0,0,0,1
    };

    private static final float[] ROT_X_90 = {
        1,0,0,0,
        0,0,1,0,
        0,-1,0,0,
        0,0,0,1
    };

    private static final float[] MIRROR = {
        1,0,0,0,
        0,1,0,0,
        0,0,-1,0,
        0,0,0,1
    };

    /** Basis change for meshes whose vertices are already baked into Gothic world coordinates. */
    private static final float[] WORLD_BASIS = {
        1,0,0,0,
        0,0,1,0,
        0,1,0,0,
        0,0,0,1
    };

    private G3Transforms() {}

    /**
     * Build the instance matrix for an entity.
     * m12: the dumped G3 world matrix, 12 floats = [xAxis(3), yAxis(3), zAxis(3), translation(3)].
     */
    public static float[] instanceMatrix(float[] m12) {
        float[] g3 = new float[16];
        if (m12 != null && m12.length == 12) {
            // columns: xAxis, yAxis, zAxis, translation
            g3[0]=m12[0]; g3[1]=m12[1]; g3[2]=m12[2]; g3[3]=0;
            g3[4]=m12[3]; g3[5]=m12[4]; g3[6]=m12[5]; g3[7]=0;
            g3[8]=m12[6]; g3[9]=m12[7]; g3[10]=m12[8]; g3[11]=0;
            g3[12]=m12[9]; g3[13]=m12[10]; g3[14]=m12[11]; g3[15]=1;
        } else {
            g3 = Matrix4f.identity();
        }
        return Matrix4f.mul(SCALE, Matrix4f.mul(ROT_X_90, Matrix4f.mul(MIRROR, Matrix4f.mul(g3, MIRROR))));
    }

    /**
     * Build the matrix for a world-baked mesh (landscape cells, static xcmsh meshes,
     * and embedded painted vegetation). Unlike regular entity-local meshes, these
     * vertices already live in Gothic world space and must not receive the
     * local-mesh mirror correction.
     */
    public static float[] worldBakedMatrix(float[] m12) {
        float[] g3 = new float[16];
        if (m12 != null && m12.length == 12) {
            g3[0]=m12[0]; g3[1]=m12[1]; g3[2]=m12[2]; g3[3]=0;
            g3[4]=m12[3]; g3[5]=m12[4]; g3[6]=m12[5]; g3[7]=0;
            g3[8]=m12[6]; g3[9]=m12[7]; g3[10]=m12[8]; g3[11]=0;
            g3[12]=m12[9]; g3[13]=m12[10]; g3[14]=m12[11]; g3[15]=1;
        } else {
            g3[0]=1; g3[5]=1; g3[10]=1; g3[15]=1;
        }
        return Matrix4f.mul(SCALE, Matrix4f.mul(WORLD_BASIS, g3));
    }
}
