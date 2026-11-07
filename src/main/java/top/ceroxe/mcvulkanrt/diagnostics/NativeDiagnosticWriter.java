package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Writer-thread-only output of bounded API v5 snapshots. CPU wall and actual thread work stay separate. */
final class NativeDiagnosticWriter implements AutoCloseable {
    private final RotatingCsv cpu,slowCpu,gpu,status,submits,lighting,preparation,resources,stages,maintenance,pressure,arena,spatial,uploads;
    private final SlowFrameCsv slowGroups;
    private Set<RtxptDiagnostics.CpuEvent> previousCpu=Set.of();
    private Set<RtxptDiagnostics.GpuScope> previousGpu=Set.of();
    private Set<RtxptDiagnostics.SubmissionSample> previousSubmits=Set.of();
    private long session=-1,poll;
    private final StringBuilder cpuRow=new StringBuilder(1024);
    NativeDiagnosticWriter(Path directory) throws IOException {
        cpu=csv(directory.resolve("rtxpt-native-cpu.csv"));gpu=csv(directory.resolve("rtxpt-native-gpu.csv"));
        slowCpu=new RotatingCsv(directory.resolve("rtxpt-native-slow-cpu.csv"),32*1024*1024,8);
        slowGroups=new SlowFrameCsv(directory.resolve("rtxpt-native-slow-groups.csv"));
        status=csv(directory.resolve("rtxpt-native-status.csv"));submits=csv(directory.resolve("rtxpt-submits.csv"));
        lighting=csv(directory.resolve("rtxpt-lighting.csv"));
        preparation=csv(directory.resolve("rtxpt-preparation.csv"));
        resources=csv(directory.resolve("rtxpt-resources.csv"));
        stages=csv(directory.resolve("rtxpt-submit-stages.csv"));
        maintenance=csv(directory.resolve("rtxpt-maintenance.csv"));
        pressure=csv(directory.resolve("rtxpt-pressure.csv"));
        arena=csv(directory.resolve("rtxpt-arena.csv"));
        spatial=csv(directory.resolve("rtxpt-spatial.csv"));
        uploads=csv(directory.resolve("rtxpt-upload-memory.csv"));
        uploads.write("session,poll,host_sequence,host_revision,created_bytes,released_bytes,retained_bytes,peak_retained_bytes,created_chunks,released_chunks,fence_retired_bytes,fence_pending_bytes,transaction_allocated_bytes,transaction_peak_bytes,transaction_leased_bytes,transaction_peak_leased_bytes\n");
        spatial.write("session,poll,host_sequence,host_revision,query_supported,index_supported,work_available,work_sequence,work_revision,source_queries,indexed_queries,empty_cells,full_tree_fallbacks,visited_treelets,visited_global_treelets,index_builds_total,index_coverage_changes_total,resident_treelets,resident_cells,resident_links,resident_global_treelets,index_packed_bytes,index_hash_probe_overflows_total,index_uploaded_bytes_total\n");
        arena.write("session,poll,host_sequence,host_revision,budget_bytes,heap_bytes,leased_bytes,peak_leased_bytes,free_bytes,largest_free_bytes,heap_creates,heap_create_ns,reservations,deferrals,capacity_rejections,recycle_attempts,buffer_pool_hits,blas_pool_hits,payload_bytes,buffer_capacity_bytes,evictions,preparations,pool_rejections,pooled_buffers,pooled_blases\n");
        pressure.write("session,poll,host_sequence,host_revision,retired_generations,pending_releases,referenced_release_bytes,peak_releases,peak_referenced_release_bytes,rejected_transfers,pooled_mesh_bytes,pooled_blas_bytes,oldest_release_ns,oldest_generation_ns,pooled_tlas_bytes\n");
        maintenance.write("session,poll,host_sequence,host_revision,blas_builds,blas_refits,tlas_builds,gpu_texture_copy_bytes,release_pending,release_completed,release_wall_ns\n");
        resources.write("session,poll,host_sequence,host_revision,collecting,validation_records_total,index_hits_total,index_failures_total,geometry_visits_total,attribute_batches_total,texture_upload_bytes_total,device_drains_total,retired_generations_total,pending_generations,peak_pending_generations,geometry_upload_bytes_total,attribute_migration_bytes_total,attribute_table_visits_total,attribute_clears_total,resource_batches_total,exported_mesh_variants_total,affected_material_variants_total,changed_textures_total,built_blases_total,retained_blases_total,tlas_generations_total,synchronization_wait_ns_total,recording_ns_total,light_index_builds_total,light_index_build_ns_total,represented_lights,reused_texture_allocations_total,gpu_queue_interval_samples_total,gpu_queue_interval_ns_total\n");
        stages.write("session,poll,host_sequence,host_revision,validation_ns_total,translation_and_file_ns_total,native_resources_ns_total,native_lighting_ns_total,java_retirement_ns_total,importer_ns_total,texture_finalize_ns_total,material_sync_ns_total,acceleration_ns_total,native_retirement_ns_total,light_delta_records_total,light_tree_refits_total,pipeline_update_ns_total,pipeline_builds_total,shader_table_builds_total,maximum_window_poll_interval_ns\n");
        String cpuHeader="session,poll,source,sequence,revision,batch,thread,stage,start_native_ns,wall_inclusive_ns,wall_self_ns,thread_cpu_ns,thread_cpu_self_ns,items,tasks,parent,flags,scope_id,parent_scope_id,input_generation,output_generation,resource_identity,resource_generation,reason,bytes,attempt,diagnostic_level,ordinal,root_scope_id,native_frame_scope_id,trigger_id,trigger_root_scope_id\n";
        cpu.write(cpuHeader);slowCpu.write(cpuHeader);
        gpu.write("session,poll,native_frame,queue,event,parent,name,inclusive_ms,begin_tick,end_tick,frequency,sequence,revision,diagnostic_level,resource_identity,resource_generation,reason\n");
        status.write("session,poll,overwritten_cpu_events,slow_triggers,overwritten_slow_events,retained_frames,p50_ns,p95_ns,p99_ns,max_ns,over50ms,over100ms,over1s,active_scopes,overwritten_active,overwritten_submits,gpu_enabled,gpu_interval,gpu_pending,gpu_dropped,gpu_overwritten,first_ordinal,next_ordinal,recorded_level,generation,overwritten_slow_groups,missed_slow_groups,missed_submissions,gpu_monitor_missed_scopes\n");
        submits.write("session,poll,sequence,revision,kind,inclusive_ns,scope_id,failed,cancelled,truncated,entered_native_frame\n");
        preparation.write("session,poll,host_sequence,host_revision,java_collecting,submissions_total,item_reads_total,dependency_visits_total,map_nodes_inspected_total,model_exports_total,transform_items_total,attribute_instance_visits_total,submit_java_allocated_bytes_total,native_collecting,native_material_visits_total,native_mesh_visits_total,native_index_builds_total\n");
        lighting.write("session,poll,host_sequence,host_revision,work_available,work_sequence,work_revision,primary_rays,receivers,shadow_rays,bounce_rays,source_nodes,source_candidates,statistics_requested,statistics_effective,statistics_pending,statistics_copies,statistics_queries,statistics_polls,baseline_corners,color_corners,converted_mesh_variants,layout_builds,packed_corners,instance_writes,attribute_uploaded_bytes,local_geometry_writes,sources,index_nodes,source_patches,source_upserts,source_removals,updated_index_nodes,source_record_bytes,source_index_bytes,capacity_growths,rr_requested,rr_actual,rr_width,rr_height,rr_frames,rr_resets,rr_guides,native_active,grid_width,grid_height,signal_mask,lighting_frames,beauty_frames,attribute_uploads,attribute_generation\n");
    }
    private static RotatingCsv csv(Path path) throws IOException {
        return new RotatingCsv(path,Math.clamp(Long.getLong("mcvulkanrt.costCsvMiB",8),1,64)*1024*1024,
                Math.clamp(Integer.getInteger("mcvulkanrt.costCsvSegments",4),1,16));
    }
    void write(RenderCosts.NativeSnapshot value) throws IOException {write(value,null);}
    void write(RenderCosts.NativeSnapshot value,RtxptDiagnostics.Monitor monitor) throws IOException {
        if(session!=value.session()) {
            session=value.session();previousCpu=Set.of();previousGpu=Set.of();previousSubmits=Set.of();
        }
        poll++;
        var upload=value.uploadMemory();
        if(upload!=null)uploads.write(session+","+poll+","+value.sequence()+","+value.revision()+","+upload.createdBytes()+","+upload.releasedBytes()+","+upload.retainedBytes()+","+upload.peakRetainedBytes()+","+upload.createdChunks()+","+upload.releasedChunks()+","+upload.fenceRetiredBytes()+","+upload.fencePendingBytes()+","+upload.transactionAllocatedBytes()+","+upload.transactionPeakBytes()+","+upload.transactionLeasedBytes()+","+upload.transactionPeakLeasedBytes()+"\n");
        var m=value.maintenance();
        maintenance.write(session+","+poll+","+value.sequence()+","+value.revision()+","+m.blasBuilds()+","+m.blasRefits()+","+m.tlasBuilds()+","+m.gpuTextureCopyBytes()+","+m.releasePending()+","+m.releaseCompleted()+","+m.releaseWallNanos()+"\n");
        var pressureValue=value.pressure();
        pressure.write(session+","+poll+","+value.sequence()+","+value.revision()+","+pressureValue.retiredGenerations()+","+pressureValue.pendingReleases()+","+pressureValue.referencedReleaseBytes()+","+pressureValue.peakReleases()+","+pressureValue.peakReferencedReleaseBytes()+","+pressureValue.rejectedTransfers()+","+pressureValue.pooledMeshBytes()+","+pressureValue.pooledBlasBytes()+","+pressureValue.oldestReleaseNanos()+","+pressureValue.oldestGenerationNanos()+","+pressureValue.pooledTlasBytes()+"\n");
        var snapshot=monitor==null?value.cpu():monitor.poll();var commands=value.gpu();
        for(var event:snapshot.events())if(!previousCpu.contains(event))writeCpu("rolling",event);
        previousCpu=new HashSet<>(snapshot.events());
        slowGroups.write(session,poll,snapshot,(event,trigger,root)->writeCpu(slowCpu,"slow",event,trigger,root));
        for(var event:snapshot.activeScopes())writeCpu("incomplete",event);
        for(var event:snapshot.submissionSamples())if(!previousSubmits.contains(event))
            submits.write(session+","+poll+","+event.sequence()+","+event.revision()+","+event.kind()+","+event.inclusiveNanos()+","+event.scopeId()+","+event.failed()+","+event.cancelled()+","+event.truncated()+","+event.enteredNativeFrame()+"\n");
        previousSubmits=new HashSet<>(snapshot.submissionSamples());
        for(var scope:commands.scopes())if(!previousGpu.contains(scope))
            gpu.write(session+","+poll+","+scope.nativeFrame()+","+quote(scope.queue())+","+scope.event()+","+scope.parent()+","+quote(scope.name())+","+scope.inclusiveMillis()+","+scope.beginTick()+","+scope.endTick()+","+scope.frequency()+","+scope.sequence()+","+scope.revision()+","+scope.diagnosticLevel()+","+Long.toUnsignedString(scope.resourceIdentity())+","+scope.resourceGeneration()+","+scope.reason()+"\n");
        previousGpu=new HashSet<>(commands.scopes());
        var ar=value.arena();
        arena.write(session+","+poll+","+value.sequence()+","+value.revision()+","+ar.budgetBytes()+","+ar.heapBytes()+","+ar.leasedBytes()+","+ar.peakLeasedBytes()+","+ar.freeBytes()+","+ar.largestFreeBytes()+","+ar.heapCreates()+","+ar.heapCreateNanos()+","+ar.reservations()+","+ar.deferrals()+","+ar.capacityRejections()+","+ar.recycleAttempts()+","+ar.bufferPoolHits()+","+ar.blasPoolHits()+","+ar.payloadBytes()+","+ar.bufferCapacityBytes()+","+ar.evictions()+","+ar.preparations()+","+ar.poolRejections()+","+ar.pooledBuffers()+","+ar.pooledBlases()+"\n");
        var p=value.preparation();var n=value.nativePreparation();
        preparation.write(session+","+poll+","+value.sequence()+","+value.revision()+","+p.collecting()+","+p.submissions()+","+p.itemReads()+","+p.dependencyVisits()+","+p.inspectedMapNodes()+","+p.modelExports()+","+p.transformItems()+","+p.attributeInstanceVisits()+","+p.submitJavaAllocatedBytes()+","+n.collecting()+","+n.materialVisits()+","+n.meshVisits()+","+n.indexBuilds()+"\n");
        var d=value.resources();var u=value.retainedUpdates();var t=value.submitStages();
        resources.write(session+","+poll+","+value.sequence()+","+value.revision()+","+d.collecting()+","+d.validationRecords()+","+d.indexHits()+","+d.indexFailures()+","+d.geometryVisits()+","+d.attributeBatches()+","+d.textureUploadBytes()+","+d.deviceDrains()+","+d.retiredGenerations()+","+d.pendingGenerations()+","+d.peakPendingGenerations()+","+d.geometryUploadBytes()+","+d.attributeMigrationBytes()+","+d.attributeTableVisits()+","+d.attributeClears()+","+u.resourceBatches()+","+u.exportedMeshVariants()+","+u.affectedMaterialVariants()+","+u.changedTextures()+","+u.builtBlases()+","+u.retainedBlases()+","+u.tlasGenerations()+","+u.synchronizationWaitNanos()+","+u.recordingNanos()+","+u.lightIndexBuilds()+","+u.lightIndexBuildNanos()+","+u.representedLights()+","+u.reusedTextureAllocations()+","+u.gpuIntervalSamples()+","+u.gpuIntervalNanos()+"\n");
        stages.write(session+","+poll+","+value.sequence()+","+value.revision()+","+t.validationNanos()+","+t.translationAndFileNanos()+","+t.nativeResourcesNanos()+","+t.nativeLightingNanos()+","+t.retirementNanos()+","+t.importerNanos()+","+t.textureFinalizeNanos()+","+t.materialSyncNanos()+","+t.accelerationNanos()+","+t.nativeRetirementNanos()+","+t.lightDeltaRecords()+","+t.lightTreeRefits()+","+t.pipelineUpdateNanos()+","+t.pipelineBuilds()+","+t.shaderTableBuilds()+","+t.maximumWindowPollIntervalNanos()+"\n");
        var f=snapshot.frames();
        status.write(session+","+poll+","+snapshot.overwrittenEvents()+","+snapshot.slowFrameTriggers()+","+snapshot.overwrittenSlowFrameEvents()+","+f.samples()+","+f.p50Nanos()+","+f.p95Nanos()+","+f.p99Nanos()+","+f.maximumNanos()+","+f.over50Millis()+","+f.over100Millis()+","+f.over1Second()+","+snapshot.activeScopes().size()+","+snapshot.droppedActiveScopes()+","+snapshot.overwrittenSubmissionSamples()+","+commands.enabled()+","+commands.sampleInterval()+","+commands.pendingQueries()+","+commands.droppedQueries()+","+commands.overwrittenScopes()+","+snapshot.firstEventOrdinal()+","+snapshot.nextEventOrdinal()+","+snapshot.recordedLevel().map(Enum::name).orElse("UNKNOWN")+","+snapshot.generation()+","+snapshot.overwrittenSlowFrameGroups()+","+snapshot.missedSlowFrameGroups()+","+(monitor==null?-1:monitor.missedSubmissions())+","+value.gpuMissedScopes()+"\n");
        var spatialState=value.spatial();var query=spatialState.query();var index=spatialState.index();
        spatial.write(session+","+poll+","+value.sequence()+","+value.revision()+","+spatialState.querySupported()+","+spatialState.indexSupported()+","+query.available()+","+query.sequence()+","+query.revision()+","+query.queries()+","+query.indexedQueries()+","+query.emptyCells()+","+query.fullTreeFallbacks()+","+query.treelets()+","+query.globalTreelets()+","+index.builds()+","+index.coverageChanges()+","+index.treelets()+","+index.cells()+","+index.links()+","+index.globalTreelets()+","+index.packedBytes()+","+index.hashProbeOverflows()+","+index.uploadedBytes()+"\n");
        var w=value.work();var c=value.collection();var a=value.attributes();var s=value.sources();var r=value.reconstruction();var e=value.execution();
        lighting.write(session+","+poll+","+value.sequence()+","+value.revision()+","+w.available()+","+w.sequence()+","+w.sceneRevision()+","+w.primaryRays()+","+w.receivers()+","+w.shadowRays()+","+w.bounceRays()+","+w.sourceNodes()+","+w.sourceCandidates()+","+c.requested()+","+c.effective()+","+c.pending()+","+c.copies()+","+c.queries()+","+c.polls()+","+a.baselineCorners()+","+a.colorCorners()+","+a.convertedMeshVariants()+","+a.layoutBuilds()+","+a.packedCorners()+","+a.instanceWrites()+","+a.uploadedBytes()+","+a.localGeometryWrites()+","+s.representedSources()+","+s.indexNodes()+","+s.patches()+","+s.upserts()+","+s.removals()+","+s.updatedIndexNodes()+","+s.uploadedRecordBytes()+","+s.uploadedIndexBytes()+","+s.capacityGrowths()+","+r.requested()+","+r.actual()+","+r.width()+","+r.height()+","+r.evaluatedFrames()+","+r.historyResets()+","+r.guidesValid()+","+e.active()+","+e.gridWidth()+","+e.gridHeight()+","+e.actualSignalMask()+","+e.lightingFrames()+","+e.fullBeautyFrames()+","+e.attributeUploads()+","+e.attributeGeneration()+"\n");
    }
    private void writeCpu(String source,RtxptDiagnostics.CpuEvent e) throws IOException {
        writeCpu(cpu,source,e);
    }
    private void writeCpu(RotatingCsv target,String source,RtxptDiagnostics.CpuEvent e) throws IOException {
        writeCpu(target,source,e,0,0);
    }
    private void writeCpu(RotatingCsv target,String source,RtxptDiagnostics.CpuEvent e,long trigger,long root) throws IOException {
        cpuRow.setLength(0);
        cpuRow.append(session).append(',').append(poll).append(',').append(source).append(',').append(e.sequence()).append(',').append(e.revision())
            .append(',').append(e.batch()).append(',').append(e.thread()).append(',').append(e.stage()).append(',').append(e.startNanos())
            .append(',').append(e.inclusiveNanos()).append(',').append(e.selfNanos()).append(',').append(e.threadCpuNanos()).append(',').append(e.threadCpuSelfNanos())
            .append(',').append(e.items()).append(',').append(e.tasks()).append(',').append(e.parent()).append(',').append(e.flags()).append(',').append(e.scopeId())
            .append(',').append(e.parentScopeId()).append(',').append(e.inputGeneration()).append(',').append(e.outputGeneration()).append(',').append(Long.toUnsignedString(e.resourceIdentity()))
            .append(',').append(e.resourceGeneration()).append(',').append(e.reason()).append(',').append(e.bytes()).append(',').append(e.attempt())
            .append(',').append(e.diagnosticLevel()).append(',').append(e.ordinal()).append(',').append(e.rootScopeId()).append(',').append(e.nativeFrameScopeId())
            .append(',').append(trigger).append(',').append(root).append('\n');
        target.write(cpuRow);
    }
    private static String quote(String value){return "\""+value.replace("\"","\"\"")+"\"";}
    void flush() throws IOException {cpu.flush();slowCpu.flush();slowGroups.flush();gpu.flush();status.flush();submits.flush();lighting.flush();preparation.flush();resources.flush();stages.flush();maintenance.flush();pressure.flush();arena.flush();spatial.flush();uploads.flush();}
    @Override public void close() throws IOException {
        IOException failure=null;
        for(var file:new RotatingCsv[]{cpu,slowCpu,gpu,status,submits,lighting,preparation,resources,stages,maintenance,pressure,arena,spatial,uploads})try{file.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        try{slowGroups.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        if(failure!=null)throw failure;
    }
}
