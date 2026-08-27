package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/**
 * Linked vertex-output to fragment-input facts.  The source API does not
 * expose these as a separate object, so G2 records the conservative source
 * proof used to accept the linked GL endpoint reflection.  An unknown or
 * mismatched varying is never silently assigned a location.
 */
public record SemanticStageInterfaceFacts(String[] names, String[] types,
        int[] locations, int[] interpolation) {
    public SemanticStageInterfaceFacts {
        names = names == null ? new String[0] : names.clone();
        types = types == null ? new String[0] : types.clone();
        locations = locations == null ? new int[0] : locations.clone();
        interpolation = interpolation == null ? new int[0] : interpolation.clone();
    }

    public static SemanticStageInterfaceFacts empty() {
        return new SemanticStageInterfaceFacts(new String[0], new String[0], new int[0], new int[0]);
    }

    @Override public String[] names() { return names.clone(); }
    @Override public String[] types() { return types.clone(); }
    @Override public int[] locations() { return locations.clone(); }
    @Override public int[] interpolation() { return interpolation.clone(); }

    public boolean complete() {
        if (names.length != types.length || names.length != locations.length
                || names.length != interpolation.length) return false;
        for (int index = 0; index < names.length; index++) {
            if (names[index] == null || names[index].isBlank()
                    || types[index] == null || types[index].isBlank()
                    || locations[index] < -1 || interpolation[index] < 0) return false;
            for (int previous = 0; previous < index; previous++) {
                if (names[previous].equals(names[index])) return false;
                if (locations[index] >= 0 && locations[index] == locations[previous]) return false;
            }
        }
        return true;
    }

    public long stableHash() {
        long value = Arrays.hashCode(names) ^ Arrays.hashCode(types)
                ^ Arrays.hashCode(locations) ^ Arrays.hashCode(interpolation);
        return value ^ (value >>> 29);
    }
}
