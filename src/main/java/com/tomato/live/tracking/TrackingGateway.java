package com.tomato.live.tracking;

import com.tomato.live.auth.Actor;
import com.tomato.live.db.Db;
import com.tomato.live.orders.OrderService;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class TrackingGateway {
    private final TrackingService tracking;
    private final Db db;
    public TrackingGateway(TrackingService tracking,Db db) { this.tracking=tracking; this.db=db; }

    public SseEmitter subscribe(Actor actor,String orderId) {
        actor.require("customer","admin");
        OrderService.authorize(actor,tracking.order(orderId));
        SseEmitter emitter=new SseEmitter(0L);
        AtomicBoolean closed=new AtomicBoolean();
        emitter.onCompletion(()->closed.set(true));
        emitter.onTimeout(()->closed.set(true));
        emitter.onError(ex->closed.set(true));
        Thread.ofVirtual().name("track-"+orderId).start(()->stream(emitter,closed,orderId));
        return emitter;
    }
    private void stream(SseEmitter emitter,AtomicBoolean closed,String id) {
        try {
            var first=tracking.frame(id,0,true);
            long cursor=first.latest(), heartbeat=System.nanoTime();
            send(emitter,"snapshot",first.snapshot(),cursor);
            if(TrackingService.terminal((String)first.snapshot().get("status"))) { emitter.complete(); return; }
            boolean online=(Boolean)first.snapshot().get("rider_online");
            while(!closed.get()) {
                var frame=tracking.frame(id,cursor,false);
                for(var row:frame.events()) {
                    cursor=Db.integer(row,"id");
                    var data=db.object(Db.str(row,"payload"));
                    online=(Boolean)data.get("rider_online");
                    send(emitter,Db.str(row,"event_type"),data,cursor);
                    if(TrackingService.terminal((String)data.get("status"))) { emitter.complete(); return; }
                }
                boolean current=(Boolean)frame.snapshot().get("rider_online");
                if(frame.events().isEmpty()&&current!=online) {
                    send(emitter,"rider_presence",frame.snapshot(),null); online=current;
                }
                if(System.nanoTime()-heartbeat>10_000_000_000L) {
                    emitter.send(SseEmitter.event().comment("heartbeat")); heartbeat=System.nanoTime();
                }
                Thread.sleep(500);
            }
        } catch(IOException|IllegalStateException ex) {
            closed.set(true); // container closes a failed async response; do not flush a disconnected socket again
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt(); emitter.complete();
        } catch(Exception ex) { emitter.completeWithError(ex); }
    }
    private void send(SseEmitter emitter,String name,Map<String,Object> data,Long id) throws IOException {
        var event=SseEmitter.event().name(name).data(data,org.springframework.http.MediaType.APPLICATION_JSON);
        if(id!=null) event.id(Long.toString(id));
        emitter.send(event);
    }
}
