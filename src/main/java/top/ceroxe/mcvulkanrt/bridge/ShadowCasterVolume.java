package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Conservative broad phase only: actual visibility and alpha remain the RT shader's decision. */
public final class ShadowCasterVolume {
    // V4 admits levels <=15 and emitter radii <=.5; 16 also covers the .003 normal bias.
    public static final double LOCAL_REACH = 16;
    public record Box(double minX,double minY,double minZ,double maxX,double maxY,double maxZ) {
        public boolean finite() {
            return Double.isFinite(minX)&&Double.isFinite(minY)&&Double.isFinite(minZ)
                    &&Double.isFinite(maxX)&&Double.isFinite(maxY)&&Double.isFinite(maxZ)
                    &&minX<=maxX&&minY<=maxY&&minZ<=maxZ;
        }
        public Box union(Box b) {
            return new Box(Math.min(minX,b.minX),Math.min(minY,b.minY),Math.min(minZ,b.minZ),
                    Math.max(maxX,b.maxX),Math.max(maxY,b.maxY),Math.max(maxZ,b.maxZ));
        }
        private double middle(int axis) {
            return axis==0?minX+maxX:axis==1?minY+maxY:minZ+maxZ;
        }
    }
    public record Direction(double x,double y,double z,boolean active) {
        private boolean known() { return Double.isFinite(x)&&Double.isFinite(y)&&Double.isFinite(z)
                &&x*x+y*y+z*z>0; }
    }
    private static final class Node {
        final Box bounds;
        final Node left,right;
        final int first,end;
        Node(Box bounds,Node left,Node right,int first,int end) {
            this.bounds=bounds;this.left=left;this.right=right;this.first=first;this.end=end;
        }
    }
    private final Box[] receivers;
    private final Node root;
    private Direction sun,moon;
    private boolean unknown;
    private final Map<Long,MutableNode> dynamicLeaves;
    private MutableNode dynamicRoot;
    private int unknownReceivers;
    private final ArrayList<MutableNode> addedReceivers=new ArrayList<>();
    private final ArrayList<Box> retiredReceiverBounds=new ArrayList<>();
    private final IdentityHashMap<Box,MutableNode> deltaLeaves=new IdentityHashMap<>();
    private ShadowCasterVolume deltaVolume;
    private long directionVersion,proofEpoch,lastBatchDirection=-1;
    private boolean proofBatch;
    private boolean batchDeltaComparable;
    private boolean batchResultsComparable,lastBatchUnknown=true;
    private long fastAccepted,fastRejected,fullQueries,deltaQueries,scopedRejected;

    /** Candidate geometry hierarchy. Reverse traversal uses possible(receiver,caster), unchanged. */
    public static final class CasterIndex {
        private final ShadowCasterVolume tree=new ShadowCasterVolume(new Direction(0,0,0,false),new Direction(0,0,0,false));
        private final Map<Long,ChangeScope> scopes=new HashMap<>();
        private ShadowCasterVolume preparedOwner;private long preparedEpoch,generation,nodeVisits;
        private boolean comparable,resultsComparable;private int affected,changed;
        public ChangeScope put(long key,Box bounds) {
            mutable();ChangeScope scope=scopes.get(key);
            if(scope==null){scope=new ChangeScope(this,bounds);scopes.put(key,scope);}else scope.bounds=bounds;
            tree.setReceiver(key,bounds);tree.addedReceivers.clear();tree.retiredReceiverBounds.clear();return scope;
        }
        public void remove(long key) {
            mutable();ChangeScope scope=scopes.remove(key);if(scope!=null)scope.active=false;
            tree.removeReceiver(key);tree.addedReceivers.clear();tree.retiredReceiverBounds.clear();
        }
        private void mutable() {
            if(preparedOwner!=null&&preparedOwner.proofBatch&&preparedEpoch==preparedOwner.proofEpoch)
                throw new IllegalStateException("Caster change snapshot is active");
        }
        public void prepare(ShadowCasterVolume receivers) {
            mutable();if(!receivers.proofBatch)throw new IllegalStateException("No current receiver snapshot");
            tree.directions(receivers.sun,receivers.moon);
            preparedOwner=receivers;preparedEpoch=receivers.proofEpoch;generation++;affected=changed=0;
            comparable=receivers.batchDeltaComparable&&!receivers.unknown;
            resultsComparable=receivers.batchResultsComparable;
            if(!comparable)return;
            for(var receiver:receivers.deltaLeaves.keySet()) {
                if(tree.dynamicRoot!=null)visit(tree.dynamicRoot,receiver,true);
                if(tree.unknownReceivers!=0)for(var scope:scopes.values())if(!scope.bounds.finite())mark(scope,true);
            }
            // Removing/moving an old receiver can invalidate a cached positive result.
            // Negative-proof delta scopes still need only the added receiver bounds.
            if(resultsComparable)for(var receiver:receivers.retiredReceiverBounds) {
                if(!receiver.finite()){resultsComparable=false;break;}
                if(tree.dynamicRoot!=null)visit(tree.dynamicRoot,receiver,false);
                if(tree.unknownReceivers!=0)for(var scope:scopes.values())if(!scope.bounds.finite())mark(scope,false);
            }
        }
        private void visit(MutableNode node,Box receiver,boolean added) {
            nodeVisits++;if(!tree.possible(receiver,node.bounds))return;
            if(node.leaf()){mark(scopes.get(node.key),added);return;}
            visit(node.left,receiver,added);visit(node.right,receiver,added);
        }
        private void mark(ChangeScope scope,boolean added) {
            if(added&&scope.affectedGeneration!=generation){scope.affectedGeneration=generation;affected++;}
            if(scope.changedGeneration!=generation){scope.changedGeneration=generation;changed++;}
        }
        public int affectedColumns(){return affected;}
        public int changedColumns(){return changed;}
        public long nodeVisits(){return nodeVisits;}
    }
    public static final class ChangeScope {
        private final CasterIndex index;private Box bounds;private boolean active=true;private long affectedGeneration,changedGeneration;
        private ChangeScope(CasterIndex index,Box bounds){this.index=index;this.bounds=bounds;}
        boolean unchangedSince(ShadowCasterVolume owner,long previousEpoch) {
            return active&&bounds.finite()&&owner.proofBatch&&index.resultsComparable&&index.preparedOwner==owner
                    &&index.preparedEpoch==owner.proofEpoch&&previousEpoch==owner.proofEpoch-1&&changedGeneration!=index.generation;
        }
        private boolean excludes(ShadowCasterVolume owner,Box candidate) {
            return active&&index.comparable&&index.preparedOwner==owner&&index.preparedEpoch==owner.proofEpoch
                    &&affectedGeneration!=index.generation&&bounds.minX<=candidate.minX&&bounds.minY<=candidate.minY
                    &&bounds.minZ<=candidate.minZ&&bounds.maxX>=candidate.maxX&&bounds.maxY>=candidate.maxY&&bounds.maxZ>=candidate.maxZ;
        }
    }

    /** A proof is tied to exact candidate bounds, exact light directions and actual receiver leaves. */
    public static final class Certificate {
        private ShadowCasterVolume owner;private Box candidate;
        private MutableNode witness;private long witnessVersion,directionVersion,epoch;
        private boolean accepted;
    }
    public record ProofStatistics(long fastAccepted,long fastRejected,long fullQueries,long deltaQueries,long directionChanges,long scopedRejected) {}
    public ProofStatistics proofStatistics(){return new ProofStatistics(fastAccepted,fastRejected,fullQueries,deltaQueries,directionVersion,scopedRejected);}

    /** Exact receiver geometry index, refit only on actual visible membership/origin changes. */
    public ShadowCasterVolume(Direction sun,Direction moon) {
        receivers=new Box[0];root=null;dynamicLeaves=new HashMap<>();
        directions(sun,moon);
    }

    public ShadowCasterVolume(List<Box> receivers,Direction sun,Direction moon) {
        this.receivers=receivers.toArray(Box[]::new);this.sun=sun;this.moon=moon;
        dynamicLeaves=null;
        boolean invalid=false;for(var box:this.receivers)invalid|=!box.finite();
        unknown=invalid||sun.active()&&!sun.known()||moon.active()&&!moon.known();
        root=unknown||this.receivers.length==0?null:build(0,this.receivers.length);
    }
    private Node build(int first,int end) {
        Box initial=receivers[first];
        double minX=initial.minX,minY=initial.minY,minZ=initial.minZ;
        double maxX=initial.maxX,maxY=initial.maxY,maxZ=initial.maxZ;
        for(int i=first+1;i<end;i++) {
            Box box=receivers[i];
            minX=Math.min(minX,box.minX);minY=Math.min(minY,box.minY);minZ=Math.min(minZ,box.minZ);
            maxX=Math.max(maxX,box.maxX);maxY=Math.max(maxY,box.maxY);maxZ=Math.max(maxZ,box.maxZ);
        }
        Box bounds=new Box(minX,minY,minZ,maxX,maxY,maxZ);
        if(end-first<=8)return new Node(bounds,null,null,first,end);
        double x=bounds.maxX-bounds.minX,y=bounds.maxY-bounds.minY,z=bounds.maxZ-bounds.minZ;
        int axis=x>=y&&x>=z?0:y>=z?1:2;
        int mid=(first+end)>>>1;
        partition(first,end,mid,axis);
        return new Node(bounds,build(first,mid),build(mid,end),first,end);
    }
    /** Only the median partition is needed: recursively sorting both halves repeats ordering work. */
    private void partition(int first,int end,int middle,int axis) {
        int low=first,high=end;
        while(high-low>1) {
            double pivot=receivers[(low+high)>>>1].middle(axis);
            int before=low,current=low,after=high;
            while(current<after) {
                int compare=Double.compare(receivers[current].middle(axis),pivot);
                if(compare<0){swap(before++,current++);}
                else if(compare>0){swap(current,--after);}
                else current++;
            }
            if(middle<before)high=before;
            else if(middle>=after)low=after;
            else return;
        }
    }
    private void swap(int a,int b){Box box=receivers[a];receivers[a]=receivers[b];receivers[b]=box;}
    public boolean mayCast(Box candidate) {
        // Unknown/custom non-finite bounds must never turn into a missing shadow.
        if(unknown||!candidate.finite())return true;
        return dynamicLeaves==null?root!=null&&query(root,candidate)
                :dynamicRoot!=null&&query(dynamicRoot,candidate);
    }
    public void directions(Direction sun,Direction moon) {
        if(dynamicLeaves==null)throw new IllegalStateException("Immutable receiver volume");
        if(proofBatch)throw new IllegalStateException("Receiver query snapshot is active");
        if(!sun.equals(this.sun)||!moon.equals(this.moon))directionVersion++;
        this.sun=sun;this.moon=moon;
        unknown=unknownReceivers!=0||sun.active()&&!sun.known()||moon.active()&&!moon.known();
    }
    public void setReceiver(long key,Box bounds) {
        if(dynamicLeaves==null)throw new IllegalStateException("Immutable receiver volume");
        if(proofBatch)throw new IllegalStateException("Receiver query snapshot is active");
        MutableNode leaf=dynamicLeaves.get(key);
        if(leaf!=null&&leaf.bounds.equals(bounds))return;
        if(leaf!=null)retiredReceiverBounds.add(leaf.bounds);
        if(leaf==null){leaf=new MutableNode(bounds);dynamicLeaves.put(key,leaf);}
        else {
            if(leaf.finite)removeLeaf(leaf);else unknownReceivers--;
            leaf.bounds=bounds;leaf.finite=bounds.finite();
        }
        leaf.key=key;leaf.active=true;leaf.version++;addedReceivers.add(leaf);
        if(leaf.finite)insertLeaf(leaf);else unknownReceivers++;
        directions(sun,moon);
    }
    public void removeReceiver(long key) {
        if(dynamicLeaves==null)throw new IllegalStateException("Immutable receiver volume");
        if(proofBatch)throw new IllegalStateException("Receiver query snapshot is active");
        MutableNode leaf=dynamicLeaves.remove(key);if(leaf==null)return;
        retiredReceiverBounds.add(leaf.bounds);
        leaf.active=false;leaf.version++;
        if(leaf.finite)removeLeaf(leaf);else unknownReceivers--;
        directions(sun,moon);
    }
    /** Commit all native/receiver changes before querying a single immutable current-frame snapshot. */
    public void beginQueries() {
        if(dynamicLeaves==null||proofBatch)throw new IllegalStateException("Invalid receiver query batch");
        proofBatch=true;proofEpoch++;deltaVolume=null;deltaLeaves.clear();
        batchDeltaComparable=!unknown&&lastBatchDirection==directionVersion;
        batchResultsComparable=batchDeltaComparable&&!lastBatchUnknown;
        // Old rejected proofs only need newly added/moved receivers; removals cannot add a hit.
        if(!unknown&&lastBatchDirection==directionVersion&&!addedReceivers.isEmpty()) {
            var boxes=new ArrayList<Box>(addedReceivers.size());
            for(var leaf:addedReceivers)if(leaf.active&&leaf.finite&&!deltaLeaves.containsKey(leaf.bounds)) {
                boxes.add(leaf.bounds);deltaLeaves.put(leaf.bounds,leaf);
            }
            if(!boxes.isEmpty())deltaVolume=new ShadowCasterVolume(boxes,sun,moon);
        }
        lastBatchDirection=directionVersion;
        lastBatchUnknown=unknown;
    }
    public void endQueries() {
        if(!proofBatch)throw new IllegalStateException("No current receiver snapshot");
        proofBatch=false;deltaVolume=null;deltaLeaves.clear();addedReceivers.clear();retiredReceiverBounds.clear();
    }
    long queryEpoch(){if(!proofBatch)throw new IllegalStateException("No current receiver snapshot");return proofEpoch;}
    public boolean mayCast(Box candidate,Certificate proof) {
        return mayCast(candidate,proof,null);
    }
    public boolean mayCast(Box candidate,Certificate proof,ChangeScope scope) {
        if(!proofBatch)throw new IllegalStateException("No current receiver snapshot");
        if(unknown||!candidate.finite()) {fastAccepted++;stamp(proof,candidate,true,null);return true;}
        if(currentCandidate(proof,candidate)&&proof.directionVersion==directionVersion) {
            MutableNode witness=proof.witness;
            if(proof.accepted&&witness!=null&&witness.active&&witness.finite&&witness.version==proof.witnessVersion) {
                fastAccepted++;stamp(proof,candidate,true,witness);return true;
            }
            if(!proof.accepted&&(proof.epoch==proofEpoch||proof.epoch==proofEpoch-1)) {
                if(proof.epoch==proofEpoch||deltaVolume==null) {fastRejected++;stamp(proof,candidate,false,null);return false;}
                if(scope!=null&&scope.excludes(this,candidate)) {scopedRejected++;fastRejected++;stamp(proof,candidate,false,null);return false;}
                deltaQueries++;Box receiver=deltaVolume.findBox(deltaVolume.root,candidate);
                if(receiver==null){fastRejected++;stamp(proof,candidate,false,null);return false;}
                fastAccepted++;stamp(proof,candidate,true,deltaLeaves.get(receiver));return true;
            }
        }
        fullQueries++;MutableNode witness=dynamicRoot==null?null:findWitness(dynamicRoot,candidate);
        stamp(proof,candidate,witness!=null,witness);return witness!=null;
    }
    private boolean currentCandidate(Certificate proof,Box candidate) {
        return proof.owner==this&&(proof.candidate==candidate||proof.candidate.equals(candidate));
    }
    private void stamp(Certificate proof,Box candidate,boolean accepted,MutableNode witness) {
        proof.owner=this;proof.candidate=candidate;proof.accepted=accepted;proof.witness=witness;
        proof.witnessVersion=witness==null?0:witness.version;proof.directionVersion=directionVersion;proof.epoch=proofEpoch;
    }
    private MutableNode findWitness(MutableNode node,Box candidate) {
        if(!possible(node.bounds,candidate))return null;
        if(node.leaf())return node;MutableNode found=findWitness(node.left,candidate);
        return found!=null?found:findWitness(node.right,candidate);
    }
    private Box findBox(Node node,Box candidate) {
        if(node==null||!possible(node.bounds,candidate))return null;
        if(node.left==null){for(int i=node.first;i<node.end;i++)if(possible(receivers[i],candidate))return receivers[i];return null;}
        Box found=findBox(node.left,candidate);return found!=null?found:findBox(node.right,candidate);
    }
    private boolean query(MutableNode node,Box candidate) {
        if(!possible(node.bounds,candidate))return false;
        return node.leaf()||query(node.left,candidate)||query(node.right,candidate);
    }
    private void insertLeaf(MutableNode leaf) {
        leaf.parent=null;leaf.height=0;
        if(dynamicRoot==null){dynamicRoot=leaf;return;}
        MutableNode sibling=dynamicRoot;
        while(!sibling.leaf()) {
            double leftCost=expansion(sibling.left.bounds,leaf.bounds);
            double rightCost=expansion(sibling.right.bounds,leaf.bounds);
            if(leftCost<rightCost)sibling=sibling.left;
            else if(rightCost<leftCost)sibling=sibling.right;
            else sibling=sibling.left.height<=sibling.right.height?sibling.left:sibling.right;
        }
        MutableNode previous=sibling.parent,parent=new MutableNode(sibling,leaf);
        parent.parent=previous;
        if(previous==null)dynamicRoot=parent;
        else if(previous.left==sibling)previous.left=parent;else previous.right=parent;
        refitUp(parent);
    }
    private void removeLeaf(MutableNode leaf) {
        if(leaf==dynamicRoot){dynamicRoot=null;leaf.parent=null;return;}
        MutableNode parent=leaf.parent,grandparent=parent.parent;
        MutableNode sibling=parent.left==leaf?parent.right:parent.left;
        if(grandparent==null){dynamicRoot=sibling;sibling.parent=null;}
        else {
            if(grandparent.left==parent)grandparent.left=sibling;else grandparent.right=sibling;
            sibling.parent=grandparent;refitUp(grandparent);
        }
        leaf.parent=null;
    }
    private void refitUp(MutableNode node) {
        while(node!=null){node=balance(node);node.refit();node=node.parent;}
    }
    /** Height rotations preserve exactly the same leaf set; all unions use actual geometry. */
    private MutableNode balance(MutableNode node) {
        if(node.leaf()||node.height<2)return node;
        int difference=node.right.height-node.left.height;
        if(difference>1) {
            MutableNode right=node.right,a=right.left,b=right.right,previous=node.parent;
            right.parent=previous;right.left=node;node.parent=right;
            replaceChild(previous,node,right);
            if(a.height>b.height){right.right=a;a.parent=right;node.right=b;b.parent=node;}
            else {right.right=b;b.parent=right;node.right=a;a.parent=node;}
            node.refit();right.refit();return right;
        }
        if(difference< -1) {
            MutableNode left=node.left,a=left.left,b=left.right,previous=node.parent;
            left.parent=previous;left.right=node;node.parent=left;
            replaceChild(previous,node,left);
            if(a.height>b.height){left.left=a;a.parent=left;node.left=b;b.parent=node;}
            else {left.left=b;b.parent=left;node.left=a;a.parent=node;}
            node.refit();left.refit();return left;
        }
        return node;
    }
    private void replaceChild(MutableNode parent,MutableNode previous,MutableNode next) {
        if(parent==null)dynamicRoot=next;
        else if(parent.left==previous)parent.left=next;else parent.right=next;
    }
    private static double expansion(Box bounds,Box added) {
        double x=bounds.maxX-bounds.minX,y=bounds.maxY-bounds.minY,z=bounds.maxZ-bounds.minZ;
        double a=Math.max(bounds.maxX,added.maxX)-Math.min(bounds.minX,added.minX);
        double b=Math.max(bounds.maxY,added.maxY)-Math.min(bounds.minY,added.minY);
        double c=Math.max(bounds.maxZ,added.maxZ)-Math.min(bounds.minZ,added.minZ);
        // Surface area handles flat meshes. Nonfinite cost ties use balanced height, never culling.
        return a*b+b*c+c*a-(x*y+y*z+z*x);
    }
    private static final class MutableNode {
        Box bounds;MutableNode parent,left,right;int height;boolean finite,active;long version,key;
        MutableNode(Box bounds){this.bounds=bounds;finite=bounds.finite();}
        MutableNode(MutableNode left,MutableNode right){this.left=left;this.right=right;left.parent=this;right.parent=this;refit();}
        boolean leaf(){return left==null;}
        void refit(){if(!leaf()){height=1+Math.max(left.height,right.height);bounds=left.bounds.union(right.bounds);}}
    }
    private boolean query(Node node,Box candidate) {
        if(!possible(node.bounds,candidate))return false;
        if(node.left==null) {
            for(int i=node.first;i<node.end;i++)if(possible(receivers[i],candidate))return true;
            return false;
        }
        return query(node.left,candidate)||query(node.right,candidate);
    }
    private boolean possible(Box receiver,Box candidate) {
        return nearby(receiver,candidate,LOCAL_REACH)
                ||sun.active()&&sweptKnown(receiver,candidate,sun)
                ||moon.active()&&sweptKnown(receiver,candidate,moon);
    }
    static boolean nearby(Box receiver,Box candidate,double reach) {
        return candidate.minX<=receiver.maxX+reach&&candidate.maxX>=receiver.minX-reach
                &&candidate.minY<=receiver.maxY+reach&&candidate.maxY>=receiver.minY-reach
                &&candidate.minZ<=receiver.maxZ+reach&&candidate.maxZ>=receiver.minZ-reach;
    }
    /** Exists p in receiver and t>=0 such that p+t*direction lies in candidate (Minkowski slabs). */
    public static boolean swept(Box receiver,Box candidate,Direction direction) {
        if(!receiver.finite()||!candidate.finite()||!direction.known())return true;
        return sweptKnown(receiver,candidate,direction);
    }
    private static boolean sweptKnown(Box receiver,Box candidate,Direction direction) {
        // Constructor validates every receiver/direction, mayCast validates each candidate once.
        // Repeating all finite checks in both active-light slab tests at every node is redundant.
        // Native sun/moon have z==0. Reject perpendicular misses before paying x/y divisions.
        // Zero-direction slabs are independent of the ray interval, so this is the same test.
        if(direction.x==0&&(candidate.minX-receiver.maxX-.004>0||candidate.maxX-receiver.minX+.004<0)
                ||direction.y==0&&(candidate.minY-receiver.maxY-.004>0||candidate.maxY-receiver.minY+.004<0)
                ||direction.z==0&&(candidate.minZ-receiver.maxZ-.004>0||candidate.maxZ-receiver.minZ+.004<0))return false;
        double near=0,far=Double.POSITIVE_INFINITY;
        for(int axis=0;axis<3;axis++) {
            double d=axis==0?direction.x:axis==1?direction.y:direction.z;
            if(d==0)continue;
            // Include the shader's receiver normal offset in the swept receiver box.
            double low=(axis==0?candidate.minX-receiver.maxX:axis==1?candidate.minY-receiver.maxY:candidate.minZ-receiver.maxZ)-.004;
            double high=(axis==0?candidate.maxX-receiver.minX:axis==1?candidate.maxY-receiver.minY:candidate.maxZ-receiver.minZ)+.004;
            double a=low/d,b=high/d;
            near=Math.max(near,Math.min(a,b));far=Math.min(far,Math.max(a,b));
            if(far<near)return false;
        }
        return far>=near;
    }
}
