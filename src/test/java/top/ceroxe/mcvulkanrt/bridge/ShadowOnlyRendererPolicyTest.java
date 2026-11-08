package top.ceroxe.mcvulkanrt.bridge;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowOnlyRendererPolicyTest {
    static class Base {}
    static class KnownSubmit extends Base {void submit(){}}
    static class Inherited extends KnownSubmit {}
    static class CustomSubmit extends KnownSubmit {void submit(){}}
    static class CustomFinalize extends KnownSubmit {void finalizeRenderState(){}}
    @Test void acceptsOnlyVerifiedNativeSubmitOwnersAndTheirUnchangedDescendants(){
        var owners=Set.of(KnownSubmit.class.getName());
        assertTrue(ShadowOnlyRendererPolicy.verifiedHierarchy(Inherited.class,Base.class,type->true,owners));
        assertFalse(ShadowOnlyRendererPolicy.verifiedHierarchy(CustomSubmit.class,Base.class,type->true,owners));
        assertFalse(ShadowOnlyRendererPolicy.verifiedHierarchy(CustomFinalize.class,Base.class,type->true,owners));
    }
    @Test void unknownClassesAndWrongBaseFailClosed(){
        var owners=Set.of(KnownSubmit.class.getName());
        assertFalse(ShadowOnlyRendererPolicy.verifiedHierarchy(Inherited.class,Base.class,type->type!=Inherited.class,owners));
        assertFalse(ShadowOnlyRendererPolicy.verifiedHierarchy(Inherited.class,String.class,type->true,owners));
    }
}
