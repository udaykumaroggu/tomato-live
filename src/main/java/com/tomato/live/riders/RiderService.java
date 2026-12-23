package com.tomato.live.riders;

import com.tomato.live.api.ApiException;
import com.tomato.live.api.Models;
import com.tomato.live.auth.Actor;
import com.tomato.live.db.Db;
import com.tomato.live.tracking.TrackingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class RiderService {
    private final Db db;
    private final TrackingService tracking;
    public RiderService(Db db,TrackingService tracking) {this.db=db;this.tracking=tracking;}

    @Transactional public Map<String,Object> location(Actor actor,String id,Models.Point input) {
        actor.requireRider(id); input.checked();
        // Per-rider row lock handles simultaneous pings without global dispatch serialization.
        db.one("SELECT id FROM actors WHERE id=? FOR UPDATE",id);
        double now=Db.now();
        if(db.update("UPDATE rider_locations SET lat=?,lng=?,lat_cell=?,lng_cell=?,updated_at=? WHERE rider_id=?",
                input.lat(),input.lng(),Geo.cell(input.lat()),Geo.cell(input.lng()),now,id)==0)
            db.update("INSERT INTO rider_locations(rider_id,lat,lng,lat_cell,lng_cell,updated_at) VALUES (?,?,?,?,?,?)",
                    id,input.lat(),input.lng(),Geo.cell(input.lat()),Geo.cell(input.lng()),now);
        for(var order:db.rows("SELECT id FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP') ORDER BY id FOR UPDATE",id))
            tracking.emit(Db.str(order,"id"),"location");
        return Db.map("id",id,"lat",input.lat(),"lng",input.lng(),"online",true,"updated_at",now);
    }

    public Map<String,Object> route(Actor actor,String id) {
        actor.requireRider(id);
        var location=db.one("SELECT lat,lng FROM rider_locations WHERE rider_id=?",id);
        if(location==null) throw ApiException.conflict("RIDER_OFFLINE","Rider location is unavailable");
        var orders=db.rows("SELECT * FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP')",id);
        List<Stop> stops=new ArrayList<>();
        Set<String> required=new HashSet<>();
        for(var order:orders) {
            String oid=Db.str(order,"id");
            if("READY".equals(order.get("status"))) {
                stops.add(new Stop(oid,"pickup",Db.num(order,"pickup_lat"),Db.num(order,"pickup_lng")));
                required.add(oid);
            }
            stops.add(new Stop(oid,"dropoff",Db.num(order,"dropoff_lat"),Db.num(order,"dropoff_lng")));
        }
        double lat=Db.num(location,"lat"),lng=Db.num(location,"lng");
        List<Stop> route;
        if(stops.size()<=6) {
            Best best=new Best();
            search(lat,lng,stops,new ArrayList<>(),new HashSet<>(),required,0,best);
            route=best.stops;
        } else {
            route=new ArrayList<>();
            List<Stop> remaining=new ArrayList<>(stops);
            Set<String> picked=new HashSet<>();
            double curLat=lat,curLng=lng;
            while(!remaining.isEmpty()) {
                Stop next=null; double min=Double.MAX_VALUE;
                for(Stop stop:remaining) {
                    if(!allowed(stop,picked,required)) continue;
                    double d=Geo.distance(curLat,curLng,stop.lat,stop.lng);
                    if(d<min) {min=d;next=stop;}
                }
                if(next==null) break;
                route.add(next);remaining.remove(next);
                if(next.type.equals("pickup"))picked.add(next.orderId);
                curLat=next.lat;curLng=next.lng;
            }
        }
        double km=0,curLat=lat,curLng=lng;
        int pickups=0;
        List<Map<String,Object>> output=new ArrayList<>();
        for(Stop stop:route) {
            km+=Geo.distance(curLat,curLng,stop.lat,stop.lng);
            curLat=stop.lat;curLng=stop.lng;
            if(stop.type.equals("pickup"))pickups++;
            output.add(Db.map("order_id",stop.orderId,"type",stop.type,"lat",stop.lat,"lng",stop.lng));
        }
        return Db.map("rider_id",id,"active_orders",orders.size(),"batched",orders.size()>1,"distance_km",Math.round(km*1.25*100)/100.0,
                "eta_seconds",Math.round(km*1.25/22*3600+pickups*120),"stops",output);
    }
    private record Stop(String orderId,String type,double lat,double lng) {}
    private static class Best { double cost=Double.MAX_VALUE; List<Stop> stops=List.of(); }
    private boolean allowed(Stop stop,Set<String> picked,Set<String> required) {
        return stop.type.equals("pickup")||!required.contains(stop.orderId)||picked.contains(stop.orderId);
    }
    private void search(double lat,double lng,List<Stop> remaining,List<Stop> route,Set<String> picked,Set<String> required,double cost,Best best) {
        if(cost>=best.cost) return;
        if(remaining.isEmpty()) {best.cost=cost;best.stops=List.copyOf(route);return;}
        for(Stop stop:remaining) {
            if(!allowed(stop,picked,required))continue;
            List<Stop> rest=new ArrayList<>(remaining);rest.remove(stop);
            List<Stop> prefix=new ArrayList<>(route);prefix.add(stop);
            Set<String> nextPicked=new HashSet<>(picked);
            if(stop.type.equals("pickup"))nextPicked.add(stop.orderId);
            search(stop.lat,stop.lng,rest,prefix,nextPicked,required,cost+Geo.distance(lat,lng,stop.lat,stop.lng),best);
        }
    }
}
