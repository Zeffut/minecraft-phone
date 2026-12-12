package fr.zeffut.mcphone.compat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import org.joml.Quaternionfc;

/** Rotations de PoseStack (rotate/rotateDegrees depuis 26.3, mulPose avant). */
public final class Pose {
    private Pose() {}

    public static void rot(PoseStack ps, Axis axis, float degrees) {
        //#if MC>=26.3
        ps.rotateDegrees(axis, degrees);
        //#else
        //$$ ps.mulPose(axis.rotationDegrees(degrees));
        //#endif
    }

    public static void rot(PoseStack ps, Quaternionfc q) {
        //#if MC>=26.3
        ps.rotate(q);
        //#else
        //$$ ps.mulPose(q);
        //#endif
    }
}
