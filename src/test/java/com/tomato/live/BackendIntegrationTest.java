package com.tomato.live;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.tomato.live.db.Db;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.dispatch.DispatchService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "spring.datasource.url=jdbc:h2:mem:tomato_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
        "tomato.enable-eval=true","tomato.jwt-secret=integration-test-long-secret-value","tomato.webhook-secret=whsec_aiopen_r2_test",
        "tomato.offer-seconds=3","tomato.retry-seconds=0.15","tomato.worker-interval-ms=40","tomato.rate-limit=false",
        "tomato.admin-password=integration-password"})
class BackendIntegrationTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired Db db;
    @Autowired TomatoProperties properties;
    @Autowired DispatchService dispatch;
    @Autowired TransactionTemplate tx;
    HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    Map<String,Object> customer,other,restaurant;
    List<Map<String,Object>> riders;

    @BeforeEach void reset() throws Exception {
        tx.executeWithoutResult(s->{
            db.guard();
            for(String table:List.of("order_events","payment_events","dispatch_jobs","offers","orders","rider_locations"))
                db.update("DELETE FROM "+table);
            db.update("DELETE FROM actors WHERE role<>'admin'");
        });
        var actors=call("POST","/api/eval/actors",null,Db.map("riders",3,"restaurants",1,"customers",2,"rider_capacity",2,
                "near",Db.map("lat",17.4,"lng",78.5)),null).body;
        customer=list(actors,"customers").get(0);other=list(actors,"customers").get(1);
        restaurant=list(actors,"restaurants").getFirst();riders=list(actors,"riders");
        for(int i=0;i<3;i++) ping(riders.get(i),17.4+i*.005,78.5);
    }

    record Reply(int code,Map<String,Object> body) {}
    @SuppressWarnings("unchecked") static List<Map<String,Object>> list(Map<String,Object> map,String key) {return (List<Map<String,Object>>)map.get(key);}
    String id(Map<String,Object> row){return (String)row.get("id");}
    Reply call(String method,String path,Map<String,Object> actor,Object body,Map<String,String> extra) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(actor!=null)request.header("Authorization","Bearer "+actor.get("token"));
        if(extra!=null)extra.forEach(request::header);
        byte[] data=body==null?null:body instanceof byte[] bytes?bytes:json.writeValueAsBytes(body);
        if(data!=null)request.header("Content-Type","application/json");
        var response=http.send(request.method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(data)).build(),HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(),json.readValue(response.body(),new TypeReference<LinkedHashMap<String,Object>>(){}));
    }
    Map<String,Object> place(String key) throws Exception {
        Reply reply=call("POST","/api/orders",customer,Db.map("restaurant_id",id(restaurant),"total",250,"dropoff",Db.map("lat",17.42,"lng",78.52)),Map.of("Idempotency-Key",key));
        assertTrue(reply.code==200||reply.code==201,reply.toString());return reply.body;
    }
    Reply status(String id,Map<String,Object> actor,String value)throws Exception {
        return call("POST","/api/orders/"+id+"/status",actor,Map.of("status",value),null);
    }
    Reply pay(Map<String,Object> order,String event,String secret,long time,double amount)throws Exception {
        byte[] raw=json.writeValueAsBytes(Db.map("id",event,"type","payment.succeeded","data",Db.map("order_id",id(order),"amount",amount)));
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        mac.update((time+".").getBytes(StandardCharsets.UTF_8));
        String signature="t="+time+",v1="+HexFormat.of().formatHex(mac.doFinal(raw));
        return call("POST","/api/payments/webhook",null,raw,Map.of("X-Signature",signature));
    }
    Reply pay(Map<String,Object> order,String event)throws Exception {
        return pay(order,event,"whsec_aiopen_r2_test",Instant.now().getEpochSecond(),250);
    }
    Map<String,Object> ready()throws Exception {
        var order=place(Db.id()); assertEquals(200,pay(order,Db.id()).code);
        assertEquals(200,status(id(order),restaurant,"ACCEPTED").code);
        assertEquals(200,status(id(order),restaurant,"READY").code);
        return order;
    }
    void ping(Map<String,Object> rider,double lat,double lng)throws Exception {
        assertEquals(200,call("POST","/api/riders/"+id(rider)+"/location",rider,Db.map("lat",lat,"lng",lng),null).code);
    }
    List<Map<String,Object>> offers(Map<String,Object> rider)throws Exception {
        Reply r=call("GET","/api/riders/"+id(rider)+"/offers",rider,null,null);
        assertEquals(200,r.code);return list(r.body,"offers");
    }
    List<Map<String,Object>> waitOffers(Map<String,Object> rider,int count)throws Exception {
        long deadline=System.nanoTime()+7_000_000_000L;
        while(System.nanoTime()<deadline) {
            var list=offers(rider); if(list.size()>=count)return list; Thread.sleep(40);
        }
        fail("Rider did not get "+count+" offers"); return List.of();
    }
    Reply accept(Map<String,Object> rider,Map<String,Object> offer)throws Exception {
        return call("POST","/api/riders/"+id(rider)+"/offers/"+offer.get("offer_id")+"/accept",rider,null,null);
    }

    @Test void dashboardAccessAndSignedMockCheckout() throws Exception {
        assertEquals(200,call("GET","/api/ui/config",null,null,null).code);
        assertEquals(true,call("GET","/api/ui/config",null,null,null).body.get("evaluation_enabled"));
        assertEquals(401,call("GET","/api/orders",null,null,null).code);
        assertEquals(200,call("GET","/api/ui/me",customer,null,null).code);
        assertEquals(200,call("GET","/api/ui/restaurants",customer,null,null).code);
        assertEquals(403,call("GET","/api/ui/restaurants",riders.getFirst(),null,null).code);
        var order=place(Db.id());
        assertEquals(1,list(call("GET","/api/orders",customer,null,null).body,"orders").size());
        assertTrue(list(call("GET","/api/orders",other,null,null).body,"orders").isEmpty());
        assertEquals(1,list(call("GET","/api/orders",restaurant,null,null).body,"orders").size());
        assertTrue(list(call("GET","/api/orders",riders.getFirst(),null,null).body,"orders").isEmpty());
        String path="/api/ui/mock-payments/"+id(order);
        assertEquals(403,call("POST",path,other,null,null).code);
        assertEquals(403,call("POST",path,restaurant,null,null).code);
        properties.setEnableEval(false);
        try { assertEquals(404,call("POST",path,customer,null,null).code); }
        finally { properties.setEnableEval(true); }
        assertEquals(200,call("POST",path,customer,null,null).code);
        assertEquals("PAID",call("GET","/api/orders/"+id(order),customer,null,null).body.get("payment_status"));
        assertEquals(409,call("POST",path,customer,null,null).code);
        assertEquals(200,status(id(order),restaurant,"ACCEPTED").code);
        var page=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/app/index.html")).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,page.statusCode());
        assertTrue(page.body().contains("Tomato Live"));
    }

    @Test void authRolesAndDocs()throws Exception {
        var order=place(Db.id());
        assertEquals(401,call("GET","/api/orders/"+id(order),null,null,null).code);
        assertEquals(403,call("GET","/api/orders/"+id(order),other,null,null).code);
        assertEquals(403,call("POST","/api/riders/"+id(riders.getFirst())+"/location",riders.get(1),Db.map("lat",0,"lng",0),null).code);
        assertEquals(422,call("POST","/api/riders/"+id(riders.getFirst())+"/location",riders.getFirst(),Db.map("lat",100,"lng",0),null).code);
        var spec=call("GET","/v3/api-docs",null,null,null);
        assertEquals(200,spec.code);
        assertTrue(((Map<?,?>)spec.body.get("paths")).containsKey("/api/orders/{id}/track"));
        Reply login=call("POST","/api/auth/login",null,Db.map("username","admin","password","integration-password"),null);
        assertEquals(200,login.code);
        assertEquals(200,call("GET","/api/admin/delays",login.body,null,null).code);
    }
    @Test void idempotencyUnderConcurrentRequests()throws Exception {
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Map<String,Object>>> calls=new ArrayList<>();
            for(int i=0;i<24;i++) calls.add(()->place("one-key"));
            Set<String> ids=new HashSet<>();
            for(var f:pool.invokeAll(calls))ids.add(id(f.get()));
            assertEquals(1,ids.size());
        }
        Reply conflict=call("POST","/api/orders",customer,Db.map("restaurant_id",id(restaurant),"total",999),Map.of("Idempotency-Key","one-key"));
        assertEquals(409,conflict.code);
        assertEquals(1,db.count("SELECT COUNT(*) FROM orders"));
    }
    @Test void paymentSignatureReplayAndStateMachine()throws Exception {
        var order=place(Db.id());String id=id(order);
        assertEquals(409,status(id,restaurant,"ACCEPTED").code);
        assertEquals(409,status(id,restaurant,"READY").code);
        assertEquals(401,pay(order,"forged","wrong",Instant.now().getEpochSecond(),250).code);
        assertEquals(401,pay(order,"stale","whsec_aiopen_r2_test",Instant.now().getEpochSecond()-600,250).code);
        assertEquals(409,pay(order,"wrong-amount","whsec_aiopen_r2_test",Instant.now().getEpochSecond(),249).code);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Reply>> calls=new ArrayList<>();
            for(int i=0;i<8;i++)calls.add(()->pay(order,"event-replay"));
            List<Integer> codes=new ArrayList<>();
            for(var f:pool.invokeAll(calls))codes.add(f.get().code);
            assertEquals(1,Collections.frequency(codes,200));assertEquals(7,Collections.frequency(codes,409));
        }
        assertEquals(403,status(id,customer,"ACCEPTED").code);
        assertEquals(200,status(id,restaurant,"ACCEPTED").code);
        assertEquals(200,status(id,restaurant,"READY").code);
        var rider=riders.getFirst();var offer=waitOffers(rider,1).getFirst();
        assertEquals(200,accept(rider,offer).code);
        assertEquals(409,status(id,rider,"DELIVERED").code);
        assertEquals(200,status(id,rider,"PICKED_UP").code);
        assertEquals(409,status(id,customer,"CANCELLED").code);
        assertEquals(200,status(id,rider,"DELIVERED").code);
        assertEquals(0,((Number)call("GET","/api/orders/"+id,customer,null,null).body.get("eta_seconds")).intValue());
    }
    @Test void expiredOfferMovesToNextRider()throws Exception {
        var order=ready();var first=waitOffers(riders.getFirst(),1).getFirst();
        assertEquals(id(order),first.get("order_id"));
        var next=waitOffers(riders.get(1),1).getFirst();
        assertEquals(id(order),next.get("order_id"));
        assertEquals(409,accept(riders.getFirst(),first).code);
        assertEquals(200,accept(riders.get(1),next).code);
    }
    @Test void capacityRaceAndRoute()throws Exception {
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Map<String,Object>>> calls=new ArrayList<>();
            for(int i=0;i<8;i++)calls.add(this::ready);
            for(var f:pool.invokeAll(calls))f.get();
            List<Callable<Boolean>> dispatchCalls=new ArrayList<>();
            for(int i=0;i<12;i++)dispatchCalls.add(dispatch::processOne);
            for(var f:pool.invokeAll(dispatchCalls))f.get();
            List<Callable<Reply>> accepts=new ArrayList<>();
            Set<Object> orderIds=new HashSet<>();
            for(var rider:riders) {
                var offers=waitOffers(rider,2);assertEquals(2,offers.size());
                for(var offer:offers) {
                    assertTrue(orderIds.add(offer.get("order_id")));
                    accepts.add(()->accept(rider,offer)); accepts.add(()->accept(rider,offer));
                }
            }
            for(var f:pool.invokeAll(accepts))assertEquals(200,f.get().code);
            assertEquals(6,db.count("SELECT COUNT(*) FROM orders WHERE rider_id IS NOT NULL AND status='READY'"));
            assertEquals(0,db.count("SELECT COUNT(*) FROM (SELECT rider_id FROM orders WHERE rider_id IS NOT NULL AND status='READY' GROUP BY rider_id HAVING COUNT(*)>2) x"));
            assertEquals(6,db.count("SELECT COUNT(*) FROM offers WHERE status='ACCEPTED'"));
        }
        var rider=riders.getFirst();
        var route=call("GET","/api/riders/"+id(rider)+"/route",rider,null,null).body;
        assertEquals(true,route.get("batched"));assertEquals(4,list(route,"stops").size());
        String oid=Db.str(db.one("SELECT id FROM orders WHERE rider_id=? AND status='READY' LIMIT 1",id(rider)),"id");
        assertEquals(200,status(oid,rider,"PICKED_UP").code);assertEquals(200,status(oid,rider,"DELIVERED").code);
        assertFalse(waitOffers(rider,1).isEmpty());
    }
    @Test void offlineRidersAndRadius()throws Exception {
        db.update("UPDATE rider_locations SET updated_at=? WHERE rider_id=?",Db.now()-61,id(riders.getFirst()));
        ping(riders.get(2),18.5,78.5);
        var order=ready();var offer=waitOffers(riders.get(1),1).getFirst();
        assertEquals(id(order),offer.get("order_id"));assertTrue(offers(riders.getFirst()).isEmpty());
    }
    @Test void cancelledOrderReleasesPendingOffer()throws Exception {
        var order=ready();var rider=riders.getFirst();var offer=waitOffers(rider,1).getFirst();
        assertEquals(200,status(id(order),customer,"CANCELLED").code);
        assertEquals(409,accept(rider,offer).code);assertTrue(offers(rider).isEmpty());
    }
    @Test void evaluationFlagCanBeDisabled()throws Exception {
        properties.setEnableEval(false);
        try {
            var response=call("POST","/api/eval/actors",null,Db.map("riders",1,"near",Db.map("lat",0,"lng",0)),null);
            assertEquals(404,response.code);
        } finally { properties.setEnableEval(true); }
    }
    @Test void supportUsesRealDataAndOwnership()throws Exception {
        var order=place(Db.id());
        Reply answer=call("POST","/api/support/ask",customer,Db.map("order_id",id(order),"question","Why is my order late?"),null);
        assertEquals(200,answer.code);assertEquals("PLACED",answer.body.get("status"));assertEquals("PAYMENT_PENDING",answer.body.get("delay_reason"));
        assertEquals(403,call("POST","/api/support/ask",other,Db.map("order_id",id(order),"question","Where is my order?"),null).code);
    }
}
