package com.tomato.live.dispatch;

import com.tomato.live.api.ApiException;
import com.tomato.live.auth.Actor;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.riders.Geo;
import com.tomato.live.tracking.TrackingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class DispatchService {
    private final Db db;
    private final Geo geo;
    private final TrackingService tracking;
    private final TomatoProperties properties;
    public DispatchService(Db db,Geo geo,TrackingService tracking,TomatoProperties properties) {
        this.db=db; this.geo=geo; this.tracking=tracking; this.properties=properties;
    }
    @Transactional public boolean processOne() {
        // Short critical section shared by every dispatch/accept/cancel transaction, across JVMs on the same SQL DB.
        db.guard();
        double now=Db.now();
        var job=db.one("SELECT * FROM dispatch_jobs WHERE due_at<=? ORDER BY due_at,order_id LIMIT 1",now);
        if(job==null) return false;
        String orderId=Db.str(job,"order_id");
        var order=tracking.lockOrder(orderId);
        if(!"READY".equals(order.get("status"))||order.get("rider_id")!=null) {
            db.update("DELETE FROM dispatch_jobs WHERE order_id=?",orderId); return true;
        }
        var pending=db.one("SELECT * FROM offers WHERE order_id=? AND status='PENDING'",orderId);
        if(pending!=null) {
            if(Db.num(pending,"expires_at")>now) {
                db.update("UPDATE dispatch_jobs SET due_at=? WHERE order_id=?",pending.get("expires_at"),orderId); return true;
            }
            db.update("UPDATE offers SET status='EXPIRED',active_slot=NULL WHERE id=?",pending.get("id"));
        }
        String rider=geo.nearest(order,now);
        if(rider==null) {
            db.update("UPDATE dispatch_jobs SET due_at=?,attempts=attempts+1 WHERE order_id=?",now+properties.getRetrySeconds(),orderId);
            return true;
        }
        double expiry=now+properties.getOfferSeconds();
        db.update("INSERT INTO offers(id,order_id,rider_id,status,active_slot,created_at,expires_at) VALUES (?,?,?,'PENDING','PENDING',?,?)",
                Db.id(),orderId,rider,now,expiry);
        db.update("UPDATE dispatch_jobs SET due_at=?,attempts=attempts+1 WHERE order_id=?",expiry,orderId);
        return true;
    }
    public Map<String,Object> offers(Actor actor,String rider) {
        actor.requireRider(rider);
        return Db.map("offers",db.rows("SELECT id AS offer_id,order_id FROM offers WHERE rider_id=? AND status='PENDING' AND expires_at>? ORDER BY created_at",rider,Db.now()));
    }
    @Transactional public Map<String,Object> accept(Actor actor,String rider,String id) {
        actor.requireRider(rider);
        db.guard();
        double now=Db.now();
        var offer=db.one("SELECT * FROM offers WHERE id=? AND rider_id=?",id,rider);
        if(offer==null) throw ApiException.notFound("OFFER_NOT_FOUND","Offer not found for this rider");
        var order=tracking.lockOrder(Db.str(offer,"order_id"));
        if("ACCEPTED".equals(offer.get("status"))&&rider.equals(order.get("rider_id"))) return tracking.orderJson(order);
        if(!"PENDING".equals(offer.get("status"))||Db.num(offer,"expires_at")<=now)
            throw ApiException.conflict("OFFER_EXPIRED","This offer is no longer available");
        if(!"READY".equals(order.get("status"))||order.get("rider_id")!=null)
            throw ApiException.conflict("ORDER_UNAVAILABLE","Order already assigned or no longer ready");
        var loc=db.one("SELECT updated_at FROM rider_locations WHERE rider_id=?",rider);
        if(loc==null||now-Db.num(loc,"updated_at")>=properties.getOfflineSeconds())
            throw ApiException.conflict("RIDER_OFFLINE","Send a fresh location before accepting");
        long active=db.count("SELECT COUNT(*) FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP')",rider);
        if(active>=actor.capacity()) throw ApiException.conflict("CAPACITY_EXCEEDED","Rider capacity has been reached");
        String orderId=Db.str(order,"id");
        if(db.update("UPDATE orders SET rider_id=?,assigned_at=?,updated_at=? WHERE id=? AND status='READY' AND rider_id IS NULL",rider,now,now,orderId)!=1)
            throw ApiException.conflict("ORDER_UNAVAILABLE","Order is no longer assignable");
        db.update("UPDATE offers SET status='ACCEPTED',active_slot='ACCEPTED',accepted_at=? WHERE id=?",now,id);
        db.update("DELETE FROM dispatch_jobs WHERE order_id=?",orderId);
        tracking.emit(orderId,"assigned");
        return tracking.orderJson(tracking.order(orderId));
    }
}
