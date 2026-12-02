package top.ceroxe.mcvulkanrt.bridge;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.RandomAccess;

/** Compare in submission order, allocating backing storage only after the first changed command. */
public final class SectionDrawList<T> extends AbstractList<T> implements RandomAccess {
    private final List<T> previous;
    private ArrayList<T> changed;
    private int count;

    public SectionDrawList(List<T> previous) { this.previous = previous == null ? List.of() : previous; }

    @Override public int size() { return count; }
    @Override public T get(int index) {
        java.util.Objects.checkIndex(index, count);
        return (changed == null ? previous : changed).get(index);
    }

    @Override public boolean add(T command) {
        if (changed == null && (count >= previous.size() || previous.get(count) != command)) {
            changed = new ArrayList<>(Math.max(count + 1, previous.size()));
            for (int i = 0; i < count; i++) changed.add(previous.get(i));
        }
        if (changed != null) changed.add(command);
        count++;
        return true;
    }

    /** Published lists are never used as next frame's mutable builder. */
    public List<T> snapshot() {
        if (changed != null) return changed;
        if (count == previous.size()) return previous;
        var prefix = new ArrayList<T>(count);
        for (int i = 0; i < count; i++) prefix.add(previous.get(i));
        return prefix;
    }
}
