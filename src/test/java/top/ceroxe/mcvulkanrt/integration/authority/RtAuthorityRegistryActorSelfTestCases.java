package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;
import static top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRegistryChunkSelfTestCases.required;

final class RtAuthorityRegistryActorSelfTestCases {
    private RtAuthorityRegistryActorSelfTestCases() {
    }

    static void runAll() {
        entityMovementVisibilityAndSameIdReplacementRemainDistinct();
        worldTransitionInvalidatesEveryOldStamp();
    }

    private static void entityMovementVisibilityAndSameIdReplacementRemainDistinct() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long sectionA = SectionPos.asLong(1, 2, 3);
        long sectionB = SectionPos.asLong(2, 2, 3);
        events.level(true);
        events.entityStart(41, 9, sectionA, 1001L, 2001L);
        RtAuthorityRecordView initial = required(registry, RtAuthorityRecordKind.ENTITY, 41L);

        // No visible-list event exists here. Membership must remain active by tracking authority.
        check(initial.state() == RtAuthorityRecordState.ACTIVE, "tracked invisible entity disappeared");
        events.entityMove(41, sectionB, 1001L, 2001L);
        RtAuthorityRecordView moved = required(registry, RtAuthorityRecordKind.ENTITY, 41L);
        check(moved.generation() == initial.generation(), "cross-section move changed entity identity");
        check(moved.spatialKey() == sectionB, "cross-section move did not update ownership");

        events.entityStart(41, 9, sectionB, 1002L, 2002L);
        RtAuthorityRecordView replacement = required(registry, RtAuthorityRecordKind.ENTITY, 41L);
        check(replacement.generation() > initial.generation(), "same entity ID reused generation");
        events.entityEnd(41, sectionB, 1001L, 2001L);
        check(required(registry, RtAuthorityRecordKind.ENTITY, 41L).state()
                        == RtAuthorityRecordState.ACTIVE,
                "old UUID end event retired same-ID replacement");
        events.entityMove(41, sectionA, 1001L, 2001L);
        check(required(registry, RtAuthorityRecordKind.ENTITY, 41L).spatialKey() == sectionB,
                "old UUID move event moved replacement");

        events.entityEnd(41, sectionB, 1002L, 2002L);
        RtAuthorityRecordView retiring = required(registry, RtAuthorityRecordKind.ENTITY, 41L);
        check(retiring.state() == RtAuthorityRecordState.RETIRING, "matching end did not retire entity");
        check(registry.completeRetirement(
                RtAuthorityRecordKind.ENTITY,
                41L,
                retiring.levelEpoch(),
                retiring.generation()
        ), "matching entity retirement acknowledgement failed");
        RtAuthorityRegistrySnapshot snapshot = registry.snapshot();
        check(snapshot.entityReplacements() == 1L, "entity replacement diagnostic mismatch");
        check(snapshot.entitySectionMoves() == 1L, "entity move diagnostic mismatch");
        check(snapshot.staleEvents() == 2L
                        && snapshot.entityTrackingEndStaleEvents() == 1L
                        && snapshot.entitySectionStaleEvents() == 1L
                        && snapshot.firstStaleReason()
                        == RtAuthorityStaleReason.ENTITY_TRACKING_END_MISMATCH,
                "stale entity callback diagnostic mismatch");
    }

    private static void worldTransitionInvalidatesEveryOldStamp() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        RtAuthorityRegistryTestDriver events = new RtAuthorityRegistryTestDriver(registry);
        long section = SectionPos.asLong(0, 0, 0);
        events.level(true);
        events.entityStart(7, 3, section, 71L, 72L);
        RtAuthorityRecordView old = required(registry, RtAuthorityRecordKind.ENTITY, 7L);
        events.level(false);
        check(!registry.isCurrent(
                RtAuthorityRecordKind.ENTITY, 7L, old.levelEpoch(), old.generation()
        ), "old epoch entity stamp remained current after disconnect");
        check(registry.recordView(RtAuthorityRecordKind.ENTITY, 7L) == null,
                "world transition retained old entity record");

        events.entityEnd(7, section, 71L, 72L);
        RtAuthorityRegistrySnapshot stale = registry.snapshot();
        check(stale.staleEvents() == 1L
                        && stale.inactiveLevelStaleEvents() == 1L
                        && stale.firstStaleReason() == RtAuthorityStaleReason.INACTIVE_LEVEL,
                "old-world callback after disconnect was not classified stale");
        events.level(true);
        events.entityStart(7, 3, section, 71L, 72L);
        RtAuthorityRecordView fresh = required(registry, RtAuthorityRecordKind.ENTITY, 7L);
        check(fresh.levelEpoch() > old.levelEpoch() && fresh.generation() > old.generation(),
                "new world reused old entity stamp");
        check(registry.snapshot().worldTransitions() == 3L, "world transition ledger mismatch");
    }
}
