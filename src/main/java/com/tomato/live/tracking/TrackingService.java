package com.tomato.live.tracking;

import com.tomato.live.api.ApiException;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.riders.Geo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.*;

@Service
public class TrackingService {
    private final Db db;
    private final TomatoProperties properties;
    public TrackingService(Db db,TomatoProperties properties) { this.db=db; this.properties=properties; }

    public Map<String,Object> snapshot(Map<String,Object> order) {
        double now=Db.now();
        String status=Db.str(order,"status"), rider=Db.str(order,"rider_id");
        Map<String,Object> loc=null;
        boolean online=false;
        Long eta=null;
        if(rider!=null&&!terminal(status)) {
            var row=db.one("SELECT * FROM rider_locations WHERE rider_id=?",rider);
            if(row!=null) {
                loc=Db.map("lat",row.get("lat"),"lng",row.get("lng"),"updated_at",row.get("updated_at"));
                online=now-Db.num(row,"updated_at")<properties.getOfflineSeconds();
                if(online&&status.equals("READY")) {
                    double distance=Geo.distance(Db.num(row,"lat"),Db.num(row,"lng"),Db.num(order,"pickup_lat"),Db.num(order,"pickup_lng"))
                            +Geo.distance(Db.num(order,"pickup_lat"),Db.num(order,"pickup_lng"),Db.num(order,"dropoff_lat"),Db.num(order,"dropoff_lng"));
                    eta=Math.round(distance*1.25/22*3600+120);
                } else if(online&&status.equals("PICKED_UP")) {
                    eta=Math.max(0,Math.round(Geo.distance(Db.num(row,"lat"),Db.num(row,"lng"),Db.num(order,"dropoff_lat"),Db.num(order,"dropoff_lng"))*1.25/22*3600));
                }
            }
        }
        if(status.equals("DELIVERED")) eta=0L;
        return Db.map("order_id",order.get("id"),"status",status,"payment_status",order.get("payment_status"),"rider_id",rider,
                "rider_location",loc,"location",loc,"rider_online",online,"eta_seconds",eta,
                "eta_minutes",eta==null?null:Math.round(eta/6.0)/10.0,"eta",eta,"timestamp",now);
    }
    public Map<String,Object> orderJson(Map<String,Object> order) {
        Map<String,Object> result=new LinkedHashMap<>(order);
        result.remove("request_hash"); result.remove("idempotency_key"); result.remove("total_minor");
        result.put("total",BigDecimal.valueOf(Db.integer(order,"total_minor"),2));
        result.put("items",db.parse(Db.str(order,"items")));
        result.put("pickup",Db.map("lat",order.get("pickup_lat"),"lng",order.get("pickup_lng")));
        result.put("dropoff",Db.map("lat",order.get("dropoff_lat"),"lng",order.get("dropoff_lng")));
        var tracking=snapshot(order);
        for(String key:List.of("rider_location","rider_online","eta_seconds","eta_minutes","eta")) result.put(key,tracking.get(key));
        return result;
    }
    public Map<String,Object> order(String id) {
        var row=db.one("SELECT * FROM orders WHERE id=?",id);
        if(row==null) throw ApiException.notFound("ORDER_NOT_FOUND","Order not found");
        return row;
    }
    public Map<String,Object> lockOrder(String id) {
        var row=db.one("SELECT * FROM orders WHERE id=? FOR UPDATE",id);
        if(row==null) throw ApiException.notFound("ORDER_NOT_FOUND","Order not found");
        return row;
    }
    public void emit(String id,String event) {
        var data=snapshot(order(id));
        db.update("INSERT INTO order_events(order_id,event_type,payload,created_at) VALUES (?,?,?,?)",id,event,db.json(data),data.get("timestamp"));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Frame frame(String id,long cursor,boolean initial) {
        var data=snapshot(order(id));
        long latest=db.count("SELECT COALESCE(MAX(id),0) FROM order_events WHERE order_id=?",id);
        var events=initial?List.<Map<String,Object>>of():db.rows("SELECT id,event_type,payload FROM order_events WHERE order_id=? AND id>? ORDER BY id LIMIT 100",id,cursor);
        return new Frame(data,latest,events);
    }
    public record Frame(Map<String,Object> snapshot,long latest,List<Map<String,Object>> events) {}
    public static boolean terminal(String status) { return "DELIVERED".equals(status)||"CANCELLED".equals(status); }
}
