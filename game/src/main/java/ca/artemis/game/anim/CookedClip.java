package ca.artemis.game.anim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import ca.artemis.engine.anim.AnimationClip;
import ca.artemis.engine.anim.Skeleton;

/** Loader for cooked `.cxmot` clips written by AnimCook. */
public class CookedClip {

    public static final int CXMOT_MAGIC = 0x43584D31; // CXM1

    public static AnimationClip load(Path file, Skeleton skeleton) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file)) {
            bytes = in.readAllBytes();
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (buf.getInt() != CXMOT_MAGIC) {
            throw new IOException("not a cxmot file: " + file);
        }
        String actorName = readUtf(buf);
        float duration = buf.getFloat();
        int partCount = buf.getInt();
        int[] boneIndex = new int[partCount];
        float[] posePos = new float[partCount * 3];
        float[] poseRot = new float[partCount * 4];
        float[][] posTimes = new float[partCount][];
        float[][] posValues = new float[partCount][];
        float[][] rotTimes = new float[partCount][];
        float[][] rotValues = new float[partCount][];
        for (int p = 0; p < partCount; p++) {
            boneIndex[p] = buf.getInt();
            for (int k = 0; k < 3; k++) posePos[p * 3 + k] = buf.getFloat();
            for (int k = 0; k < 4; k++) poseRot[p * 4 + k] = buf.getFloat();
            int posKeys = buf.getInt();
            if (posKeys > 0) {
                posTimes[p] = new float[posKeys];
                posValues[p] = new float[posKeys * 3];
                for (int i = 0; i < posKeys; i++) {
                    posTimes[p][i] = buf.getFloat();
                    posValues[p][i * 3] = buf.getFloat();
                    posValues[p][i * 3 + 1] = buf.getFloat();
                    posValues[p][i * 3 + 2] = buf.getFloat();
                }
            }
            int rotKeys = buf.getInt();
            if (rotKeys > 0) {
                rotTimes[p] = new float[rotKeys];
                rotValues[p] = new float[rotKeys * 4];
                for (int i = 0; i < rotKeys; i++) {
                    rotTimes[p][i] = buf.getFloat();
                    rotValues[p][i * 4] = buf.getFloat();
                    rotValues[p][i * 4 + 1] = buf.getFloat();
                    rotValues[p][i * 4 + 2] = buf.getFloat();
                    rotValues[p][i * 4 + 3] = buf.getFloat();
                }
            }
        }
        if (buf.hasRemaining()) {
            // forward-compatible: trailing data ignored
        }
        return new AnimationClip(duration, skeleton.boneCount, boneIndex, posePos, poseRot, posTimes, posValues, rotTimes, rotValues);
    }

    private static String readUtf(ByteBuffer buf) {
        int len = buf.getInt();
        byte[] b = new byte[len];
        buf.get(b);
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }
}
