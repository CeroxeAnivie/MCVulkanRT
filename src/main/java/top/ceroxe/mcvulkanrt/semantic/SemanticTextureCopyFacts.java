package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;
import java.util.ArrayList;

/** Exact texture copy dependency and subresource facts. */
public record SemanticTextureCopyFacts(long sourceResourceId, long sourceGeneration,
        long destinationResourceId, long destinationGeneration,
        int sourceMip, int sourceLayer, int sourceX, int sourceY, int width, int height,
        int destinationMip, int destinationLayer, int destinationX, int destinationY,
        NativeReadLease[] sourceLeases, SemanticTextureCoverage[] sourceCoverage,
        SemanticBufferRange sourceBufferRange, SemanticBufferRange destinationBufferRange,
        Direction direction, SemanticTextureDescription sourceDescription,
        SemanticTextureDescription destinationDescription) {
    public enum Direction { BUFFER_TO_TEXTURE, TEXTURE_TO_BUFFER, TEXTURE_TO_TEXTURE }
    public SemanticTextureCopyFacts {
        sourceLeases = sourceLeases == null ? new NativeReadLease[0] : sourceLeases.clone();
        sourceCoverage = sourceCoverage == null ? new SemanticTextureCoverage[0] : sourceCoverage.clone();
    }

    /** Package-local immutable array view used by the worker reducer. */
    NativeReadLease[] sourceLeasesView() { return sourceLeases; }

    /** Package-local immutable array view used by the replay oracle. */
    SemanticTextureCoverage[] sourceCoverageView() { return sourceCoverage; }

    public boolean complete() {
        if (sourceResourceId <= 0L || sourceGeneration <= 0L || destinationResourceId <= 0L
                || destinationGeneration <= 0L || sourceMip < 0 || sourceLayer < 0 || sourceX < 0
                || sourceY < 0 || width <= 0 || height <= 0 || destinationMip < 0 || destinationLayer < 0
                || destinationX < 0 || destinationY < 0 || direction == null) return false;
        for (NativeReadLease lease : sourceLeases) if (lease == null || !lease.readable()) return false;
        for (SemanticTextureCoverage coverage : sourceCoverage) if (coverage == null || coverage.width() <= 0
                || coverage.height() <= 0 || coverage.mip() < 0 || coverage.layer() < 0) return false;
        if (sourceBufferRange != null && (sourceBufferRange.bufferId() != sourceResourceId
                || sourceBufferRange.generation() != sourceGeneration || sourceBufferRange.length() <= 0L)) return false;
        if (destinationBufferRange != null && (destinationBufferRange.bufferId() != destinationResourceId
                || destinationBufferRange.generation() != destinationGeneration
                || destinationBufferRange.length() <= 0L)) return false;
        if (direction == Direction.BUFFER_TO_TEXTURE) {
            if (sourceBufferRange == null || sourceLeases.length == 0 || destinationDescription == null
                    || !destinationDescription.complete()
                    || !validRegion(destinationDescription, destinationMip, destinationLayer,
                    destinationX, destinationY, width, height)) return false;
        } else {
            if (sourceCoverage.length == 0 || sourceLeases.length != sourceCoverage.length
                    || sourceDescription == null || !sourceDescription.complete()
                    || !validRegion(sourceDescription, sourceMip, sourceLayer, sourceX, sourceY, width, height)
                    || !coverageContains(sourceCoverage, sourceMip, sourceLayer, sourceX, sourceY, width, height)) return false;
            if (direction == Direction.TEXTURE_TO_TEXTURE
                    && (destinationDescription == null || !destinationDescription.complete())) return false;
            if (direction == Direction.TEXTURE_TO_TEXTURE
                    && !validRegion(destinationDescription, destinationMip, destinationLayer,
                    destinationX, destinationY, width, height)) return false;
            if (direction == Direction.TEXTURE_TO_BUFFER && destinationBufferRange == null) return false;
        }
        return true;
    }

    public long stableHash() {
        long value = sourceResourceId ^ sourceGeneration ^ destinationResourceId ^ destinationGeneration
                ^ sourceMip ^ sourceLayer ^ sourceX ^ sourceY ^ width ^ height ^ destinationMip ^ destinationLayer
                ^ destinationX ^ destinationY ^ Arrays.hashCode(sourceCoverage);
        if (sourceBufferRange != null) value ^= sourceBufferRange.stableHash();
        if (destinationBufferRange != null) value ^= destinationBufferRange.stableHash();
        value ^= direction.ordinal();
        if (sourceDescription != null) value ^= sourceDescription.stableHash();
        if (destinationDescription != null) value ^= destinationDescription.stableHash();
        for (NativeReadLease lease : sourceLeases) {
            long identity = lease == null ? 0L : lease.ownershipId() ^ lease.length();
            value = Long.rotateLeft(value ^ identity, 7);
        }
        return value ^ (value >>> 29);
    }

    private static boolean validRegion(SemanticTextureDescription description, int mip, int layer,
            int x, int y, int width, int height) {
        if (description == null || mip < 0 || mip >= description.mipLevels()
                || layer < 0 || layer >= description.depthOrLayers()
                || x < 0 || y < 0 || width <= 0 || height <= 0) return false;
        long mipWidth = Math.max(1L, ((long)description.width()) >> Math.min(mip, 62));
        long mipHeight = Math.max(1L, ((long)description.height()) >> Math.min(mip, 62));
        try {
            return Math.addExact(x, width) <= mipWidth && Math.addExact(y, height) <= mipHeight;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean coverageContains(SemanticTextureCoverage[] coverage, int mip, int layer,
            int x, int y, int width, int height) {
        ArrayList<Integer> xs = new ArrayList<>();
        ArrayList<Integer> ys = new ArrayList<>();
        xs.add(x); xs.add(x + width); ys.add(y); ys.add(y + height);
        for (SemanticTextureCoverage rectangle : coverage) {
            if (rectangle == null || rectangle.mip() != mip || rectangle.layer() != layer) continue;
            int left = Math.max(x, rectangle.x());
            int right = (int)Math.min((long)x + width, (long)rectangle.x() + rectangle.width());
            int top = Math.max(y, rectangle.y());
            int bottom = (int)Math.min((long)y + height, (long)rectangle.y() + rectangle.height());
            if (right > left && bottom > top) {
                xs.add(left); xs.add(right); ys.add(top); ys.add(bottom);
            }
        }
        xs.sort(Integer::compareTo); ys.sort(Integer::compareTo);
        for (int xi = 0; xi + 1 < xs.size(); xi++) for (int yi = 0; yi + 1 < ys.size(); yi++) {
            int cellX = xs.get(xi), cellWidth = xs.get(xi + 1) - cellX;
            int cellY = ys.get(yi), cellHeight = ys.get(yi + 1) - cellY;
            if (cellWidth <= 0 || cellHeight <= 0) continue;
            boolean covered = false;
            for (SemanticTextureCoverage rectangle : coverage) {
                if (rectangle != null && rectangle.mip() == mip && rectangle.layer() == layer
                        && rectangle.contains(cellX, cellY, cellWidth, cellHeight)) {
                    covered = true;
                    break;
                }
            }
            if (!covered) return false;
        }
        return true;
    }
}
