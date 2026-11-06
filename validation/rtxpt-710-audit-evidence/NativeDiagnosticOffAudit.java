package top.ceroxe.rt.renderer.rtxpt;

import top.ceroxe.rt.renderer.api.*;

/** Tests the unified diagnostic OFF switch after native ray statistics were enabled. */
public final class NativeDiagnosticOffAudit {
    public static void main(String[] args)throws Exception {
        long before,after;
        try(var renderer=new RtxptRenderer(RtxptLightTreeNativeSelfTest.config(4),true)) {
            renderer.nativeLightingPlan(NativeLightingPlan.defaults(48,32));
            renderer.lightingWorkStatisticsEnabled(true);
            renderer.apply(RtxptNativeLightingNativeSelfTest.scene());
            renderer.submit(RtxptNativeLightingNativeSelfTest.frame(0,1));
            renderer.awaitIdle();
            before=renderer.lightingWorkStatistics().sequence();
            renderer.diagnosticLevel(RtxptDiagnostics.Level.OFF);
            for(int sequence=1;sequence<=6;sequence++) {
                renderer.submit(RtxptNativeLightingNativeSelfTest.frame(sequence,1));
                try(var lease=renderer.acquireLightingFrame().orElseThrow()) {}
                renderer.awaitIdle();
                renderer.lightingWorkStatistics();
            }
            var stats=renderer.lightingWorkStatistics();
            after=stats.sequence();
            System.out.println("DIAGNOSTIC_OFF_ACTUAL beforeSequence="+before+" afterSequence="+after
                +" primary="+stats.primaryRays()+" available="+stats.available());
        }
        if(after>before)throw new AssertionError("Unified diagnostic OFF continues new native per-ray statistics and GPU readbacks");
        System.out.println("NATIVE_DIAGNOSTIC_OFF_AUDIT PASS");
    }
}
