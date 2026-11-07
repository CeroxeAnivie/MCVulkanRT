package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Writer-thread-only output of owner-thread API boundary snapshots. */
final class NativeDiagnosticWriter implements AutoCloseable {
    private final RotatingCsv events, status, boundaryEvents, boundaryStatus;
    private long session = -1, poll;
    private final StringBuilder row = new StringBuilder(256);

    NativeDiagnosticWriter(Path directory) throws IOException {
        events = csv(directory.resolve("rtxpt-api-events.csv"));
        status = csv(directory.resolve("rtxpt-api-status.csv"));
        boundaryEvents = csv(directory.resolve("rtxpt-boundary-events.csv"));
        boundaryStatus = csv(directory.resolve("rtxpt-boundary-status.csv"));
        events.write("schema,session,poll,host_sequence,host_revision,ordinal,sequence,scene_revision,stage,begin_java_ns,duration_wall_ns,items,bytes,failed,measurement,upstream_internals_expanded\n");
        status.write("schema,session,poll,host_sequence,host_revision,level,next_ordinal,lost_events,event_count,upstream_internals_expanded,frame_measurement\n");
        boundaryEvents.write("schema,session,poll,host_sequence,host_revision,generation,ordinal,sequence,scene_revision,thread,stage,begin_native_ns,inclusive_wall_ns,self_wall_ns,thread_cpu_ns,thread_cpu_self_ns,scope_id,parent_scope_id,items,bytes,flags,measurement,upstream_internals_expanded\n");
        boundaryStatus.write("schema,session,poll,host_sequence,host_revision,generation,next_ordinal,lost_events,event_count,measurement,upstream_internals_expanded\n");
    }

    private static RotatingCsv csv(Path path) throws IOException {
        return new RotatingCsv(path, Math.clamp(Long.getLong("mcvulkanrt.costCsvMiB", 8), 1, 64) * 1024 * 1024,
                Math.clamp(Integer.getInteger("mcvulkanrt.costCsvSegments", 4), 1, 16));
    }

    void write(RenderCosts.NativeSnapshot value) throws IOException {
        var snapshot = value.snapshot();
        if (snapshot.level() == RtxptDiagnostics.Level.OFF) return;
        if (session != value.session()) { session = value.session(); poll = 0; }
        ++poll;
        for (var event : snapshot.events()) {
            row.setLength(0);
            row.append(3).append(',').append(session).append(',').append(poll)
                .append(',').append(value.sequence()).append(',').append(value.revision())
                .append(',').append(event.ordinal()).append(',').append(event.sequence())
                .append(',').append(event.sceneRevision()).append(',').append(event.stage())
                .append(',').append(event.beginNanos()).append(',').append(event.durationNanos())
                .append(',').append(event.items()).append(',').append(event.bytes())
                .append(',').append(event.failed()).append(",wall_boundary,")
                .append(snapshot.upstreamInternalsExpanded()).append('\n');
            events.write(row);
        }
        status.write("3," + session + "," + poll + "," + value.sequence() + "," + value.revision() + ","
                + snapshot.level() + "," + snapshot.nextOrdinal() + "," + snapshot.lostEvents() + ","
                + snapshot.events().size() + "," + snapshot.upstreamInternalsExpanded()
                + ",JNI_boundary_wall_including_waits_not_GPU_busy\n");
        var boundary = value.boundary();
        if (boundary == null) return;
        for (var event : boundary.events()) {
            row.setLength(0);
            row.append(1).append(',').append(session).append(',').append(poll)
                .append(',').append(value.sequence()).append(',').append(value.revision())
                .append(',').append(boundary.generation()).append(',').append(event.ordinal())
                .append(',').append(event.sequence()).append(',').append(event.sceneRevision())
                .append(',').append(event.thread()).append(',').append(event.stage())
                .append(',').append(event.beginNanos()).append(',').append(event.inclusiveNanos())
                .append(',').append(event.selfNanos()).append(',').append(event.threadCpuNanos())
                .append(',').append(event.threadCpuSelfNanos()).append(',').append(event.scopeId())
                .append(',').append(event.parentScopeId()).append(',').append(event.items())
                .append(',').append(event.bytes()).append(',').append(event.flags())
                .append(",adapter_boundary_wall_including_waits_not_GPU_busy,false\n");
            boundaryEvents.write(row);
        }
        boundaryStatus.write("1," + session + "," + poll + "," + value.sequence() + "," + value.revision()
                + "," + boundary.generation() + "," + boundary.nextOrdinal() + "," + boundary.lostEvents()
                + "," + boundary.events().size() + ",adapter_boundary_wall_including_waits_not_GPU_busy,false\n");
    }

    void flush() throws IOException { events.flush(); status.flush(); boundaryEvents.flush(); boundaryStatus.flush(); }
    @Override public void close() throws IOException {
        IOException failure = null;
        for (var file : new RotatingCsv[]{events, status, boundaryEvents, boundaryStatus}) {
            try { file.close(); } catch (IOException e) {
                if (failure == null) failure = e; else failure.addSuppressed(e);
            }
        }
        if (failure != null) throw failure;
    }
}
