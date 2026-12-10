package krxoid.memories.openbackrooms.world;

public record WorldPosition(double x, double y, double z) {

    public WorldPosition add(double x, double y, double z) {
        return new WorldPosition(
                this.x + x,
                this.y + y,
                this.z + z
        );
    }
}