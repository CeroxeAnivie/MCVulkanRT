package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McCompileLane;
import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionDependency;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Converts CFR dirty-region facts into versioned compile requests on the world owner thread. */
public final class McTerrainSourceAdmission {
    private McTerrainSourceAdmission() {
    }

    public static <S> McTerrainSourceAdmissionResult<S> admit(
            McTerrainSourceBatch<S> batch,
            McWorldLedger ledger
    ) {
        McTerrainSourceBatch<S> checked = Objects.requireNonNull(batch, "batch");
        McWorldLedger authority = Objects.requireNonNull(ledger, "ledger");
        ArrayList<McSectionCompileRequest<S>> requests = new ArrayList<>(checked.sections().size());
        Set<SectionKey> skipped = new LinkedHashSet<>();
        for (McTerrainSourceFact<S> fact : checked.sections()) {
            if (!authority.containsSection(fact.sectionKey())) {
                // Vanilla may keep a visible empty RenderSection dirty. Geometry authority is the
                // ClientChunkCache final-state membership, so this is not a synthetic retirement.
                skipped.add(fact.sectionKey());
                continue;
            }
            McDirtyReason reason = fact.playerChanged()
                    ? McDirtyReason.PLAYER_MUTATION
                    : McDirtyReason.VANILLA_RENDER_DIRTY;
            authority.invalidateSection(fact.sectionKey(), McSectionDependency.ALL, reason);
            McSectionCompileTicket ticket = authority.issueCompileTicket(
                    fact.sectionKey(),
                    McCompileLane.FULL_SECTION,
                    reason.bit(),
                    checked.capturedNanos()
            );
            requests.add(new McSectionCompileRequest<>(ticket, fact.source(), fact.playerChanged()));
        }
        return new McTerrainSourceAdmissionResult<>(requests, skipped);
    }
}
