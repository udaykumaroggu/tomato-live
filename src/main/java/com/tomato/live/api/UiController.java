package com.tomato.live.api;

import com.tomato.live.auth.Actor;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.orders.OrderService;
import com.tomato.live.payments.PaymentService;
import com.tomato.live.tracking.TrackingService;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@RestController
@Tag(name="Dashboard")
public class UiController {
    private final Db db;
    private final TomatoProperties properties;
    private final TrackingService tracking;
    private final PaymentService payments;

    public UiController(Db db, TomatoProperties properties, TrackingService tracking, PaymentService payments) {
        this.db=db; this.properties=properties; this.tracking=tracking; this.payments=payments;
    }

    @GetMapping("/app")
    public ResponseEntity<Void> dashboard() {
        return ResponseEntity.status(302).location(URI.create("/app/index.html")).build();
    }

    @GetMapping("/api/ui/config")
    public Map<String,Object> config() {
        return Db.map("evaluation_enabled",properties.isEnableEval());
    }

    @GetMapping("/api/ui/me") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> me(@AuthenticationPrincipal Actor actor) {
        var location=actor.role().equals("rider")?db.one("SELECT lat,lng,updated_at FROM rider_locations WHERE rider_id=?",actor.id()):null;
        return Db.map("id",actor.id(),"role",actor.role(),"capacity",actor.capacity(),"lat",actor.lat(),"lng",actor.lng(),
                "location",location,"online",location!=null&&Db.now()-Db.num(location,"updated_at")<properties.getOfflineSeconds());
    }

    @GetMapping("/api/ui/restaurants") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> restaurants(@AuthenticationPrincipal Actor actor) {
        actor.require("customer","admin");
        return Db.map("restaurants",db.rows("SELECT id,username,lat,lng FROM actors WHERE role='restaurant' ORDER BY created_at DESC LIMIT 100"));
    }

    @GetMapping("/api/orders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> list(@AuthenticationPrincipal Actor actor) {
        var rows=switch(actor.role()) {
            case "customer" -> db.rows("SELECT * FROM orders WHERE customer_id=? ORDER BY created_at DESC LIMIT 100",actor.id());
            case "restaurant" -> db.rows("SELECT * FROM orders WHERE restaurant_id=? ORDER BY created_at DESC LIMIT 100",actor.id());
            case "rider" -> db.rows("SELECT * FROM orders WHERE rider_id=? ORDER BY created_at DESC LIMIT 100",actor.id());
            case "admin" -> db.rows("SELECT * FROM orders ORDER BY created_at DESC LIMIT 100");
            default -> throw ApiException.forbidden();
        };
        return Db.map("orders",rows.stream().map(tracking::orderJson).toList());
    }

    // Test checkout only; goes through the normal signature, amount, replay and state checks.
    @PostMapping("/api/ui/mock-payments/{id}") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> mockPayment(@AuthenticationPrincipal Actor actor,@PathVariable String id) {
        if(!properties.isEnableEval()) throw ApiException.notFound("NOT_FOUND","Evaluation hooks are disabled");
        actor.require("customer");
        var order=tracking.order(id);
        OrderService.authorize(actor,order);
        String secret=properties.getWebhookSecret();
        if(secret.isBlank()) throw new ApiException(503,"PAYMENT_NOT_CONFIGURED","Set WEBHOOK_SECRET to enable mock checkout");
        byte[] raw=db.json(Db.map("id",Db.id(),"type","payment.succeeded","data",
                Db.map("order_id",id,"amount",BigDecimal.valueOf(Db.integer(order,"total_minor"),2)))).getBytes(StandardCharsets.UTF_8);
        long timestamp=Instant.now().getEpochSecond();
        String signature;
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            mac.update((timestamp+".").getBytes(StandardCharsets.US_ASCII));
            signature="t="+timestamp+",v1="+HexFormat.of().formatHex(mac.doFinal(raw));
        } catch(Exception ex) { throw new IllegalStateException("Cannot sign demo payment",ex); }
        return payments.handle(raw,signature);
    }
}
