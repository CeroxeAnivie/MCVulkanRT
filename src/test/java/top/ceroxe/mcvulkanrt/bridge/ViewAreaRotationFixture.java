package top.ceroxe.mcvulkanrt.bridge;

import java.util.Map;

/** Supplies chunk identity and slot results to the real departure tracker without a client world. */
public final class ViewAreaRotationFixture {
    private final ViewAreaDepartures tracker=new ViewAreaDepartures();
    private final Object chunk=new Object();
    public Map<Long,ViewAreaDepartures.Ticket> leave(long key){
        return leave(key,key+1);
    }
    public Map<Long,ViewAreaDepartures.Ticket> leave(long key,long destination){
        tracker.moving(key,destination,chunk,chunk);
        return tracker.advance(k->chunk,k->ViewAreaDepartures.Slot.ABSENT);
    }
    public Map<Long,ViewAreaDepartures.Ticket> complete(){return tracker.advance(k->chunk,k->ViewAreaDepartures.Slot.COMPLETE);}
    public Map<Long,ViewAreaDepartures.Ticket> incomplete(){return tracker.advance(k->chunk,k->ViewAreaDepartures.Slot.INCOMPLETE);}
    public void unload(){tracker.advance(k->null,k->ViewAreaDepartures.Slot.ABSENT);}
}
