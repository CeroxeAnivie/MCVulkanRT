package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeatureIdentityTest {
    @AfterEach void clear() {FeatureIdentity.clear();}
    private static Object key(Object owner,Object model,Object pass,Object geometry) {
        var previous=FeatureIdentity.begin(owner,model,pass);
        try {return FeatureIdentity.part(geometry);}
        finally {FeatureIdentity.restore(previous);}
    }
    @Test void reorderOtherEntitiesDoesNotChangeTheSourceKey() {
        Object a=new String("owner"),b=new String("owner"),model=new Object(),pass=new Object(),mesh=new Object();
        Object firstA=key(a,model,pass,mesh),firstB=key(b,model,pass,mesh);
        assertNotEquals(firstA,firstB,"Shared ModelPart geometry must not identify different entities");
        FeatureIdentity.clear();
        assertEquals(firstB,key(b,model,pass,mesh));
        assertEquals(firstA,key(a,model,pass,mesh));
    }
    @Test void repeatedPassesAndRepeatedModelPartsRemainDistinct() {
        Object owner=new Object(),model=new Object(),pass=new Object(),mesh=new Object();
        var previous=FeatureIdentity.begin(owner,model,pass);
        Object first=FeatureIdentity.part(mesh),second=FeatureIdentity.part(mesh);
        FeatureIdentity.restore(previous);
        Object nextPass=key(owner,model,pass,mesh);
        assertNotEquals(first,second);assertNotEquals(first,nextPass);assertNotEquals(second,nextPass);
        FeatureIdentity.clear();
        previous=FeatureIdentity.begin(owner,model,pass);
        FeatureIdentity.part(new Object());
        assertEquals(first,FeatureIdentity.part(mesh),"An unrelated preceding ModelPart cannot shift this part's identity");
        FeatureIdentity.restore(previous);
    }
    @Test void unknownOwnerDoesNotInventAnIdentityAndNestedScopeIsRestored() {
        Object owner=new Object(),model=new Object(),pass=new Object(),mesh=new Object();
        var outer=FeatureIdentity.begin(owner,model,pass);
        Object first=FeatureIdentity.part(mesh);
        var inner=FeatureIdentity.begin(null,model,pass);assertNull(FeatureIdentity.part(mesh));
        FeatureIdentity.restore(inner);assertNotNull(FeatureIdentity.part(new Object()));
        FeatureIdentity.restore(outer);assertNull(FeatureIdentity.part(mesh));
        FeatureIdentity.clear();assertEquals(first,key(owner,model,pass,mesh));
    }
}
