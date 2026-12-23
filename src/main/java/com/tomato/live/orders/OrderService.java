package com.tomato.live.orders;

import com.tomato.live.api.ApiException;
import com.tomato.live.api.Models;
import com.tomato.live.auth.Actor;
import com.tomato.live.db.Db;
import com.tomato.live.tracking.TrackingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
public class OrderService {
    private final Db db;
    private final TrackingService tracking;
    public OrderService(Db db,TrackingService tracking) { this.db=db; this.tracking=tracking; }

    public static void authorize(Actor actor,Map<String,Object> order) {
        if(actor.role().equals("admin")) return;
        String column=switch(actor.role()) {
            case "customer"->"customer_id";
            case "restaurant"->"restaurant_id";
            case "rider"->"rider_id";
            default->"";
        };
        if(!actor.id().equals(order.get(column))) throw ApiException.forbidden();
    }
    @Transactional public Created create(Actor customer,Models.CreateOrder request,String key) {
        customer.require("customer");
        if(key==null||key.isBlank()||key.length()>128) throw ApiException.bad("IDEMPOTENCY_KEY_REQUIRED","Idempotency-Key must contain 1-128 characters");
        if(request.customerId()!=null&&!customer.id().equals(request.customerId())) throw ApiException.forbidden();
        if(db.one("SELECT id FROM actors WHERE id=? FOR UPDATE",customer.id())==null) throw ApiException.unauthorized();
        List<Map<String,Object>> items=new ArrayList<>();
        long subtotal=0; boolean fullyPriced=request.items()!=null&&!request.items().isEmpty();
        if(request.items()!=null) for(var item:request.items()) {
            int quantity=item.quantity()==null?1:item.quantity();
            Long price=item.price()==null?null:Db.minor(item.price());
            if(price==null) fullyPriced=false;
            else subtotal=Math.addExact(subtotal,Math.multiplyExact(price,quantity));
            items.add(Db.map("name",item.name(),"item_id",item.itemId(),"quantity",quantity,
                    "price",price==null?null:java.math.BigDecimal.valueOf(price,2)));
        }
        long total;
        if(request.total()!=null) total=Db.minor(request.total());
        else if(fullyPriced) total=Db.minor(java.math.BigDecimal.valueOf(subtotal,2));
        else throw ApiException.validation("Provide total or priced items");
        if(fullyPriced&&total!=subtotal) throw ApiException.validation("Total does not match priced items");
        Models.Point pickup=request.pickupPoint(),dropoff=request.dropoffPoint();
        String fingerprint=hash(db.json(Db.map("restaurant_id",request.restaurantId(),"total_minor",total,"items",items,"pickup",pickup,"dropoff",dropoff)));
        var prior=db.one("SELECT * FROM orders WHERE customer_id=? AND idempotency_key=?",customer.id(),key);
        if(prior!=null) {
            if(!fingerprint.equals(prior.get("request_hash"))) throw ApiException.conflict("IDEMPOTENCY_CONFLICT","This key was already used for a different order");
            return new Created(tracking.orderJson(prior),false);
        }
        var restaurant=db.one("SELECT * FROM actors WHERE id=? AND role='restaurant'",request.restaurantId());
        if(restaurant==null) throw ApiException.notFound("RESTAURANT_NOT_FOUND","Restaurant not found");
        if(pickup==null) pickup=new Models.Point(Db.num(restaurant,"lat"),Db.num(restaurant,"lng"));
        if(dropoff==null) dropoff=new Models.Point(customer.lat(),customer.lng());
        String id=Db.id(); double now=Db.now();
        db.update("""
                INSERT INTO orders(id,customer_id,restaurant_id,status,total_minor,items,pickup_lat,pickup_lng,dropoff_lat,dropoff_lng,
                  created_at,updated_at,idempotency_key,request_hash)
                VALUES (?,?,?,'PLACED',?,?,?,?,?,?,?,?,?,?)
                """,id,customer.id(),request.restaurantId(),total,db.json(items),pickup.lat(),pickup.lng(),dropoff.lat(),dropoff.lng(),now,now,key,fingerprint);
        tracking.emit(id,"status");
        return new Created(tracking.orderJson(tracking.order(id)),true);
    }
    public record Created(Map<String,Object> order,boolean created) {}

    public Map<String,Object> get(Actor actor,String id) {
        var order=tracking.order(id); authorize(actor,order); return tracking.orderJson(order);
    }

    @Transactional public Map<String,Object> status(Actor actor,String id,String requested) {
        db.guard();
        var order=tracking.lockOrder(id);
        authorize(actor,order);
        String target=requested.toUpperCase(Locale.ROOT);
        if(target.equals("CANCELED")) target="CANCELLED";
        String previous=Db.str(order,"status");
        String required;
        switch(target) {
            case "ACCEPTED" -> { actor.require("restaurant","admin"); required="PLACED"; }
            case "READY" -> { actor.require("restaurant","admin"); required="ACCEPTED"; }
            case "PICKED_UP" -> { actor.require("rider","admin"); required="READY"; }
            case "DELIVERED" -> { actor.require("rider","admin"); required="PICKED_UP"; }
            case "CANCELLED" -> {
                actor.require("customer","restaurant","admin"); required=previous;
                if(!Set.of("PLACED","ACCEPTED","READY","CANCELLED").contains(previous))
                    throw ApiException.conflict("ILLEGAL_TRANSITION","Orders cannot be cancelled after pickup");
            }
            default -> throw ApiException.conflict("ILLEGAL_TRANSITION","Unknown or invalid target status");
        }
        if(previous.equals(target)) return tracking.orderJson(order);
        if(!previous.equals(required)) throw ApiException.conflict("ILLEGAL_TRANSITION","Cannot transition from "+previous+" to "+target);
        if(target.equals("ACCEPTED")&&!"PAID".equals(order.get("payment_status"))) throw ApiException.conflict("PAYMENT_REQUIRED","Payment must succeed before acceptance");
        if(target.equals("PICKED_UP")&&order.get("rider_id")==null) throw ApiException.conflict("RIDER_REQUIRED","An assigned rider is required before pickup");
        double now=Db.now();
        String column=switch(target) {case "READY"->"ready_at"; case "PICKED_UP"->"picked_up_at"; case "DELIVERED"->"delivered_at"; default->null;};
        if(column==null) db.update("UPDATE orders SET status=?,updated_at=? WHERE id=?",target,now,id);
        else db.update("UPDATE orders SET status=?,updated_at=?,"+column+"=? WHERE id=?",target,now,now,id);
        if(target.equals("READY")) db.update("INSERT INTO dispatch_jobs(order_id,due_at) VALUES (?,?)",id,now);
        if(target.equals("CANCELLED")) {
            db.update("UPDATE offers SET status='CANCELLED',active_slot=NULL WHERE order_id=? AND status='PENDING'",id);
            db.update("DELETE FROM dispatch_jobs WHERE order_id=?",id);
        }
        if(TrackingService.terminal(target)) wakeWaiting(now);
        tracking.emit(id,"status");
        return tracking.orderJson(tracking.order(id));
    }
    private void wakeWaiting(double now) {
        db.update("""
                UPDATE dispatch_jobs SET due_at=? WHERE due_at>? AND order_id IN
                  (SELECT id FROM orders WHERE status='READY' AND rider_id IS NULL)
                  AND order_id NOT IN (SELECT order_id FROM offers WHERE status='PENDING')
                """,now,now);
    }
    private String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception ex) { throw new IllegalStateException(ex); }
    }
}
