package krxoid.memories.openbackrooms.world.geometry;

@FunctionalInterface
public interface HeightFunction {
    double height(double worldX, double worldZ);
}