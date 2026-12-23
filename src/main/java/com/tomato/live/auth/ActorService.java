package com.tomato.live.auth;

import com.tomato.live.api.ApiException;
import com.tomato.live.api.Models;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import com.tomato.live.riders.Geo;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class ActorService implements ApplicationRunner {
    private final Db db;
    private final JwtService jwt;
    private final TomatoProperties properties;
    private final PasswordEncoder passwords;
    public ActorService(Db db,JwtService jwt,TomatoProperties properties,PasswordEncoder passwords) {
        this.db=db; this.jwt=jwt; this.properties=properties; this.passwords=passwords;
    }
    @Override @Transactional public void run(ApplicationArguments args) {
        if(!properties.getAdminPassword().isBlank()&&db.one("SELECT id FROM actors WHERE username='admin'")==null) {
            insert("admin",new Models.Point(0.0,0.0),0,"admin",encode(properties.getAdminPassword()),false);
        }
    }
    @Transactional public Map<String,Object> evaluate(Models.EvalActors input) {
        if(!properties.isEnableEval()) throw ApiException.notFound("NOT_FOUND","Evaluation hooks are disabled");
        var point=input.near().checked();
        Map<String,Object> result=new LinkedHashMap<>();
        for(String role:List.of("rider","restaurant","customer")) {
            int count=switch(role) {
                case "rider" -> defaultInt(input.riders(),0);
                case "restaurant" -> defaultInt(input.restaurants(),0);
                default -> defaultInt(input.customers(),0);
            };
            List<Map<String,Object>> actors=new ArrayList<>();
            for(int i=0;i<count;i++) {
                Actor actor=insert(role,point,defaultInt(input.riderCapacity(),2),null,null,true);
                var map=Db.map("id",actor.id(),"token",jwt.issue(actor));
                if(role.equals("rider")) map.put("capacity",actor.capacity());
                actors.add(map);
            }
            result.put(role+"s",actors);
        }
        return result;
    }
    @Transactional public Map<String,Object> provision(Actor caller,Models.ActorInput input) {
        caller.require("admin"); db.guard();
        if(db.one("SELECT id FROM actors WHERE username=?",input.username())!=null)
            throw ApiException.conflict("USERNAME_EXISTS","Username already exists");
        Actor actor=insert(input.role(),input.location().checked(),defaultInt(input.capacity(),2),input.username(),encode(input.password()),false);
        return Db.map("id",actor.id(),"role",actor.role(),"capacity",actor.capacity(),"token",jwt.issue(actor));
    }
    public Map<String,Object> login(Models.Login input) {
        var row=db.one("SELECT * FROM actors WHERE username=?",input.username());
        if(row==null||row.get("password_hash")==null||input.password().getBytes(StandardCharsets.UTF_8).length>72
                ||!passwords.matches(input.password(),Db.str(row,"password_hash"))) throw ApiException.unauthorized();
        Actor actor=Actor.from(row);
        return Db.map("id",actor.id(),"role",actor.role(),"token",jwt.issue(actor),"token_type","bearer");
    }
    private String encode(String password) {
        if(password.getBytes(StandardCharsets.UTF_8).length>72) throw ApiException.validation("Password must not exceed 72 UTF-8 bytes");
        return passwords.encode(password);
    }
    private Actor insert(String role,Models.Point point,int capacity,String username,String hash,boolean seed) {
        String id=Db.id(); double now=Db.now(); int cap=role.equals("rider")?capacity:0;
        db.update("INSERT INTO actors(id,role,username,password_hash,capacity,lat,lng,created_at) VALUES (?,?,?,?,?,?,?,?)",
                id,role,username,hash,cap,point.lat(),point.lng(),now);
        if(seed&&role.equals("rider")) db.update("INSERT INTO rider_locations VALUES (?,?,?,?,?,?)",
                id,point.lat(),point.lng(),Geo.cell(point.lat()),Geo.cell(point.lng()),now);
        return new Actor(id,role,cap,point.lat(),point.lng());
    }
    private int defaultInt(Integer value,int fallback) { return value==null?fallback:value; }
}
