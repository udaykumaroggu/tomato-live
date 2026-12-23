package com.tomato.live.payments;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.api.ApiException;
import com.tomato.live.api.Models;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.tracking.TrackingService;
import jakarta.validation.Validator;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

@Service
public class PaymentService {
    private final Db db;
    private final TrackingService tracking;
    private final TomatoProperties properties;
    private final ObjectMapper json;
    private final Validator validator;

    public PaymentService(Db db,TrackingService tracking,TomatoProperties properties,ObjectMapper json,Validator validator) {
        this.db=db;this.tracking=tracking;this.properties=properties;this.json=json;this.validator=validator;
    }
    @Transactional public Map<String,Object> handle(byte[] raw,String signature) {
        if(raw.length>65_536) throw new ApiException(413,"PAYLOAD_TOO_LARGE","Payment body is too large");
        verify(raw,signature);
        Models.PaymentEvent event;
        try {event=json.readValue(raw,Models.PaymentEvent.class);}
        catch(Exception ex){throw ApiException.validation("Invalid payment event JSON");}
        if(event==null||!validator.validate(event).isEmpty()||!"payment.succeeded".equals(event.type())) throw ApiException.validation("Invalid payment event");
        long amount=Db.minor(event.data().amount());
        var order=tracking.lockOrder(event.data().orderId());
        if(db.one("SELECT id FROM payment_events WHERE id=?",event.id())!=null)
            throw ApiException.conflict("WEBHOOK_REPLAY","Payment event was already processed");
        if(amount!=Db.integer(order,"total_minor")) throw ApiException.conflict("PAYMENT_AMOUNT_MISMATCH","Payment does not match order total");
        if("PAID".equals(order.get("payment_status"))) throw ApiException.conflict("PAYMENT_ALREADY_SUCCEEDED","Order already paid");
        if("CANCELLED".equals(order.get("status"))) throw ApiException.conflict("ORDER_CANCELLED","Cannot pay a cancelled order");
        double now=Db.now();
        try {
            db.update("INSERT INTO payment_events(id,order_id,event_type,amount_minor,created_at) VALUES (?,?,?,?,?)",
                    event.id(),order.get("id"),event.type(),amount,now);
        } catch(DataIntegrityViolationException ex) {
            throw ApiException.conflict("WEBHOOK_REPLAY","Payment event was already processed");
        }
        db.update("UPDATE orders SET payment_status='PAID',updated_at=? WHERE id=?",now,order.get("id"));
        tracking.emit(Db.str(order,"id"),"payment");
        return Db.map("received",true,"order_id",order.get("id"),"payment_status","PAID");
    }

    private void verify(byte[] raw,String signature) {
        String secret=properties.getWebhookSecret();
        if(secret.isBlank()) throw new ApiException(503,"PAYMENT_NOT_CONFIGURED","Payment webhook secret is not configured");
        if(signature==null||!signature.matches("t=[0-9]+,v1=[0-9a-fA-F]{64}"))
            throw new ApiException(401,"INVALID_SIGNATURE","Malformed payment signature");
        try {
            String[] parts=signature.split(",");
            String timestamp=parts[0].substring(2);
            long time=Long.parseLong(timestamp),now=Instant.now().getEpochSecond();
            if(time<now-300||time>now+300) throw new ApiException(401,"STALE_SIGNATURE","Payment timestamp outside allowed window");
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            mac.update((timestamp+".").getBytes(StandardCharsets.US_ASCII));
            byte[] expected=mac.doFinal(raw);
            if(!MessageDigest.isEqual(expected,HexFormat.of().parseHex(parts[1].substring(3))))
                throw new ApiException(401,"INVALID_SIGNATURE","Payment signature does not match");
        } catch(ApiException ex) {throw ex;}
        catch(Exception ex) {throw new ApiException(401,"INVALID_SIGNATURE","Malformed payment signature");}
    }
}
