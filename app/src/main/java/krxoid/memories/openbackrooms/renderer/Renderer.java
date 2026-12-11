
package krxoid.memories.openbackrooms.renderer;

public interface Renderer extends AutoCloseable {

    void initialize();

    boolean drawFrame();

    @Override
    void close();
}
