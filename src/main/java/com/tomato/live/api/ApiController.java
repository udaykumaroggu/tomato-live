package com.tomato.live.api;

import com.tomato.live.auth.*;
import com.tomato.live.db.Db;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.orders.OrderService;
import com.tomato.live.payments.PaymentService;
import com.tomato.live.riders.RiderService;
import com.tomato.live.support.SupportService;
import com.tomato.live.tracking.TrackingGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.Map;

@RestController
public class ApiController {
    private final ActorService actors;
    private final OrderService orders;
    private final DispatchService dispatch;
    private final RiderService riders;
    private final PaymentService payments;
    private final TrackingGateway tracking;
    private final SupportService support;
    private final Db db;
    public ApiController(ActorService actors,OrderService orders,DispatchService dispatch,RiderService riders,
                         PaymentService payments,TrackingGateway tracking,SupportService support,Db db) {
        this.actors=actors;this.orders=orders;this.dispatch=dispatch;this.riders=riders;this.payments=payments;this.tracking=tracking;this.support=support;this.db=db;
    }
    @GetMapping("/") @Tag(name="System")
    public Map<String,Object> root(){return Db.map("service","Tomato Live","docs","/docs","health","/health");}
    @GetMapping("/health") @Tag(name="System")
    public Map<String,Object> health(){db.count("SELECT 1");return Db.map("status","ok");}

    @PostMapping("/api/auth/login") @Tag(name="Authentication")
    public Map<String,Object> login(@Valid @RequestBody Models.Login body){return actors.login(body);}
    @PostMapping("/api/admin/actors") @Tag(name="Administration") @SecurityRequirement(name="bearerAuth")
    public ResponseEntity<?> createActor(@AuthenticationPrincipal Actor actor,@Valid @RequestBody Models.ActorInput body){
        return ResponseEntity.status(201).body(actors.provision(actor,body));
    }
    @PostMapping("/api/eval/actors") @Tag(name="Evaluation") @Operation(summary="Create evaluator actors (ENABLE_EVAL=true)")
    public Map<String,Object> eval(@Valid @RequestBody Models.EvalActors body){return actors.evaluate(body);}

    @PostMapping("/api/orders") @Tag(name="Orders") @SecurityRequirement(name="bearerAuth")
    public ResponseEntity<?> create(@AuthenticationPrincipal Actor actor,@RequestHeader("Idempotency-Key") String key,
                                    @Valid @RequestBody Models.CreateOrder body){
        var result=orders.create(actor,body,key);
        return ResponseEntity.status(result.created()?201:200).body(result.order());
    }
    @GetMapping("/api/orders/{id}") @Tag(name="Orders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> order(@AuthenticationPrincipal Actor actor,@PathVariable String id){return orders.get(actor,id);}
    @PostMapping("/api/orders/{id}/status") @Tag(name="Orders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> status(@AuthenticationPrincipal Actor actor,@PathVariable String id,@Valid @RequestBody Models.StatusChange body){
        return orders.status(actor,id,body.status());
    }
    @GetMapping(value="/api/orders/{id}/track",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    @Tag(name="Tracking") @SecurityRequirement(name="bearerAuth")
    public SseEmitter track(@AuthenticationPrincipal Actor actor,@PathVariable String id,jakarta.servlet.http.HttpServletResponse response){
        response.setHeader("Cache-Control","no-cache, no-transform"); response.setHeader("X-Accel-Buffering","no");
        return tracking.subscribe(actor,id);
    }
    @PostMapping("/api/riders/{id}/location") @Tag(name="Riders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> location(@AuthenticationPrincipal Actor actor,@PathVariable String id,@Valid @RequestBody Models.Point point){
        return riders.location(actor,id,point);
    }
    @GetMapping("/api/riders/{id}/offers") @Tag(name="Riders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> offers(@AuthenticationPrincipal Actor actor,@PathVariable String id){return dispatch.offers(actor,id);}
    @PostMapping("/api/riders/{id}/offers/{offerId}/accept") @Tag(name="Riders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> accept(@AuthenticationPrincipal Actor actor,@PathVariable String id,@PathVariable String offerId){
        return dispatch.accept(actor,id,offerId);
    }
    @GetMapping("/api/riders/{id}/route") @Tag(name="Riders") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> route(@AuthenticationPrincipal Actor actor,@PathVariable String id){return riders.route(actor,id);}
    @PostMapping(value="/api/payments/webhook",consumes=MediaType.APPLICATION_JSON_VALUE) @Tag(name="Payments")
    @Operation(summary="Signed payment event (raw JSON + X-Signature)")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@io.swagger.v3.oas.annotations.media.Content(
            mediaType="application/json",schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=Models.PaymentEvent.class)))
    public Map<String,Object> payment(@RequestBody byte[] body,@RequestHeader(value="X-Signature",required=false) String signature){
        return payments.handle(body,signature);
    }
    @PostMapping("/api/support/ask") @Tag(name="Support") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> ask(@AuthenticationPrincipal Actor actor,@Valid @RequestBody Models.SupportQuestion body){return support.ask(actor,body);}
    @GetMapping("/api/admin/delays") @Tag(name="Administration") @SecurityRequirement(name="bearerAuth")
    public Map<String,Object> delays(@AuthenticationPrincipal Actor actor){return support.delays(actor);}
}
