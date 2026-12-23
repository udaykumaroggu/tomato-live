package com.tomato.live.support;

import com.tomato.live.api.ApiException;
import com.tomato.live.api.Models;
import com.tomato.live.auth.Actor;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.orders.OrderService;
import com.tomato.live.tracking.TrackingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class SupportService {
    private static final Logger log=LoggerFactory.getLogger(SupportService.class);
    private static final Pattern UUID_PATTERN=Pattern.compile("\\b[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\b");
    private final Db db;
    private final TrackingService tracking;
    private final TomatoProperties properties;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    public SupportService(Db db,TrackingService tracking,TomatoProperties properties) {this.db=db;this.tracking=tracking;this.properties=properties;}

    public Map<String,Object> ask(Actor actor,Models.SupportQuestion input) {
        actor.require("customer","admin");
        String id=input.orderId();
        if(id==null||id.isBlank()) {
            var matcher=UUID_PATTERN.matcher(input.question());
            if(matcher.find()) id=matcher.group();
        }
        var initial=getOrderContext(actor,id);
        String orderId=Db.str(initial,"id");
        String selected=selectModelTool(input.question());
        // Only the server executes these tools. The optional model selects intent, not facts.
        var order=getOrderContext(actor,orderId);
        var snapshot=tracking.snapshot(order);
        Reason reason=classifyDelay(order,snapshot);
        String answer="Your order is "+Db.str(order,"status").toLowerCase(Locale.ROOT).replace('_',' ')+". "+reason.explanation;
        if(snapshot.get("eta_minutes")!=null&&!"DELIVERED".equals(order.get("status")))
            answer+=" Estimated remaining time: "+snapshot.get("eta_minutes")+" minutes (approximate).";
        else if(!TrackingService.terminal(Db.str(order,"status"))) answer+=" A reliable delivery ETA is not available yet.";
        String question=input.question().toLowerCase(Locale.ROOT);
        if("classify_delay".equals(selected)||List.of("late","delay","why","long","taking").stream().anyMatch(question::contains))
            if(!TrackingService.terminal(Db.str(order,"status"))) answer+=" This is the observable current condition, not a confirmed traffic or kitchen delay.";
        return Db.map("answer",answer,"order_id",orderId,"status",snapshot.get("status"),"payment_status",snapshot.get("payment_status"),
                "eta_seconds",snapshot.get("eta_seconds"),"eta_minutes",snapshot.get("eta_minutes"),"delay_reason",reason.code,
                "tool_calls",List.of(Db.map("name","get_order_context"),Db.map("name","classify_delay")),"router",selected==null?"local":"llm");
    }
    Map<String,Object> getOrderContext(Actor actor,String id) {
        Map<String,Object> order;
        if(id!=null&&!id.isBlank()) order=tracking.order(id);
        else if(actor.role().equals("customer"))
            order=db.one("SELECT * FROM orders WHERE customer_id=? ORDER BY created_at DESC LIMIT 1",actor.id());
        else throw ApiException.bad("ORDER_ID_REQUIRED","Provide an order_id");
        if(order==null) throw ApiException.notFound("ORDER_NOT_FOUND","You have no orders");
        OrderService.authorize(actor,order);
        return order;
    }
    public record Reason(String code,String explanation) {}
    Reason classifyDelay(Map<String,Object> order,Map<String,Object> data) {
        String state=Db.str(order,"status");
        if(state.equals("CANCELLED")) return new Reason("CANCELLED","The order was cancelled.");
        if(state.equals("DELIVERED")) return new Reason("DELIVERED","The order has been delivered.");
        if(!"PAID".equals(order.get("payment_status"))) return new Reason("PAYMENT_PENDING","Payment has not been confirmed.");
        if(state.equals("PLACED")) return new Reason("AWAITING_RESTAURANT","The restaurant has not accepted the paid order yet.");
        if(state.equals("ACCEPTED")) return new Reason("PREPARING_FOOD","The restaurant has accepted the order but has not marked it ready.");
        if(state.equals("READY")&&order.get("rider_id")==null) {
            boolean offered=db.count("SELECT COUNT(*) FROM offers WHERE order_id=? AND status='PENDING' AND expires_at>?",order.get("id"),Db.now())>0;
            return offered?new Reason("AWAITING_RIDER_ACCEPTANCE","Food is ready and a rider offer is awaiting acceptance."):
                    new Reason("AWAITING_DISPATCH","Food is ready but no rider has accepted it yet.");
        }
        if(!Boolean.TRUE.equals(data.get("rider_online"))) return new Reason("RIDER_LOCATION_STALE","The assigned rider has no recent location; ETA is unavailable.");
        if(state.equals("READY")) return new Reason("RIDER_EN_ROUTE_TO_PICKUP","A rider has accepted but has not picked up the food yet.");
        return new Reason("IN_TRANSIT","The rider has picked up the order and is on the way. The system has no confirmed extra delay cause.");
    }
    public Map<String,Object> delays(Actor admin) {
        admin.require("admin");Map<String,Long> counts=new LinkedHashMap<>();
        var orders=db.rows("SELECT * FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED')");
        for(var order:orders) counts.merge(classifyDelay(order,tracking.snapshot(order)).code,1L,Long::sum);
        return Db.map("active_orders",orders.size(),"delay_reasons",counts);
    }
    private String selectModelTool(String question) {
        if(properties.getOpenaiKey().isBlank())return null;
        var schema=Db.map("type","object","properties",Map.of(),"required",List.of(),"additionalProperties",false);
        var tools=List.of(Db.map("type","function","name","get_order_context","description","Read current order status and ETA","parameters",schema,"strict",true),
                Db.map("type","function","name","classify_delay","description","Classify observable order delay","parameters",schema,"strict",true));
        try {
            var payload=Db.map("model",properties.getOpenaiModel(),"instructions","Choose one read-only tool for the question. Do not invent any facts.",
                    "input",question,"tools",tools,"tool_choice","required","parallel_tool_calls",false);
            var request=HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/responses")).timeout(Duration.ofSeconds(5))
                    .header("Authorization","Bearer "+properties.getOpenaiKey()).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(db.json(payload))).build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()/100!=2)return null;
            Object output=db.object(response.body()).get("output");
            if(output instanceof List<?> list) for(Object item:list) if(item instanceof Map<?,?> map&&"function_call".equals(map.get("type"))) {
                Object name=map.get("name");
                if("get_order_context".equals(name)||"classify_delay".equals(name))return (String)name;
            }
        } catch(InterruptedException ex) {Thread.currentThread().interrupt();}
        catch(Exception ex) {log.warn("Support model unavailable; using local tools");}
        return null;
    }
}
