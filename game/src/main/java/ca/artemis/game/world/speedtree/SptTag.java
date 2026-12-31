package ca.artemis.game.world.speedtree;

/**
 * .spt tag table: the payload shape that follows each tag word.
 * Ported from the ByroRedux spt crate; shapes validated against all Gothic 3
 * vanilla files (they walk to exactly their last byte).
 */
final class SptTag {

    /** On-wire payload shape of a tag. */
    sealed interface Shape {
        /** No payload: section markers. */
        enum Bare implements Shape { INSTANCE }
        /** 1 byte (u8/bool). */
        enum U8 implements Shape { INSTANCE }
        /** 4 bytes, int or float depending on the tag. */
        enum U32 implements Shape { INSTANCE }
        /** 12 bytes: three floats. */
        enum Vec3 implements Shape { INSTANCE }
        /** u32 length then bytes: texture paths, curve text. */
        enum Str implements Shape { INSTANCE }
        /** Fixed-size bytes whose layout is not decoded. */
        record Fixed(int size) implements Shape { }
        /** u32 count then count*stride bytes. */
        record Arr(int stride) implements Shape { }
        /** Not in the table: the walk stops here. */
        enum Unknown implements Shape { INSTANCE }
    }

    private SptTag() { }

    /** The payload shape of a tag word. */
    static Shape dispatch(long tag) {
        int t = (int) tag;
        if ((t >= 1001 && t <= 1005) || (t >= 1007 && t <= 1012) || (t >= 1015 && t <= 1017)
                || t == 8000 || t == 8001 || t == 9000 || t == 9001 || t == 9005 || t == 9006
                || t == 10000 || t == 10001 || t == 11000 || t == 11001 || t == 12000 || t == 12001
                || t == 13000 || t == 13001 || t == 14000 || t == 14001 || t == 15000 || t == 15001
                || t == 16000 || t == 16001 || t == 18000 || t == 18001 || t == 19000 || t == 19001
                || t == 20000 || t == 20001) {
            return Shape.Bare.INSTANCE;
        }
        switch (t) {
            case 2002, 3003, 3006, 3009, 4000, 5006, 6015, 6016, 13007, 15002, 20003, 20004, 22000 -> {
                return Shape.U8.INSTANCE;
            }
        }
        if (t == 1006 || t == 1014 || t == 2001 || t == 2003 || (t >= 2005 && t <= 2007)
                || (t >= 3000 && t <= 3002) || t == 3004 || t == 3005 || t == 3007 || t == 3008 || t == 3010
                || t == 4002 || t == 4007 || t == 5005 || (t >= 6008 && t <= 6014)
                || t == 8002 || t == 8004 || (t >= 8006 && t <= 8008)
                || (t >= 9002 && t <= 9004) || (t >= 9007 && t <= 9014)
                || t == 11002 || (t >= 13002 && t <= 13004) || t == 13006 || (t >= 13008 && t <= 13013)
                || (t >= 14003 && t <= 14008) || t == 15003 || (t >= 16002 && t <= 16014)
                || t == 19002 || t == 21000 || t == 21001) {
            return Shape.U32.INSTANCE;
        }
        if (t == 4001 || (t >= 4004 && t <= 4006) || (t >= 5000 && t <= 5004) || (t >= 18002 && t <= 18004)) {
            return Shape.Vec3.INSTANCE;
        }
        switch (t) {
            case 12002 -> { return new Shape.Fixed(16); }
            case 12003 -> { return new Shape.Fixed(20); }
            case 12004 -> { return new Shape.Fixed(24); }
            case 20005 -> { return new Shape.Fixed(32); }
            case 8003, 8005, 8009 -> { return new Shape.Fixed(52); }
        }
        if (t == 1000 || t == 2000 || t == 4003 || (t >= 6000 && t <= 6007) || t == 6017
                || t == 13005 || t == 14002 || t == 18005 || t == 20002) {
            return Shape.Str.INSTANCE;
        }
        if (t >= 10002 && t <= 10004) {
            return new Shape.Arr(32);
        }
        return Shape.Unknown.INSTANCE;
    }
}
