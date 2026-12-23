package com.tomato.live.auth;

import com.tomato.live.api.ApiException;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

@Service
public class JwtService {
    private final TomatoProperties properties;
    private final Db db;
    private static final Base64.Encoder ENCODER=Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER=Base64.getUrlDecoder();
    private static final String HEADER=ENCODER.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    public JwtService(TomatoProperties properties,Db db) { this.properties=properties; this.db=db; }
    public String issue(Actor actor) {
        long now=Instant.now().getEpochSecond();
        String body=ENCODER.encodeToString(db.json(Db.map("sub",actor.id(),"role",actor.role(),"iat",now,
                "exp",now+86400,"iss","tomato-live","aud","tomato-api")).getBytes(StandardCharsets.UTF_8));
        String unsigned=HEADER+"."+body;
        return unsigned+"."+ENCODER.encodeToString(sign(unsigned));
    }
    public Actor verify(String token) {
        try {
            String[] parts=token.split("\\.",-1);
            if(parts.length!=3||token.length()>4096) throw ApiException.unauthorized();
            Map<String,Object> header=db.object(new String(DECODER.decode(parts[0]),StandardCharsets.UTF_8));
            if(!"HS256".equals(header.get("alg"))) throw ApiException.unauthorized();
            byte[] expected=sign(parts[0]+"."+parts[1]);
            if(!MessageDigest.isEqual(expected,DECODER.decode(parts[2]))) throw ApiException.unauthorized();
            Map<String,Object> claims=db.object(new String(DECODER.decode(parts[1]),StandardCharsets.UTF_8));
            long now=Instant.now().getEpochSecond();
            if(!"tomato-live".equals(claims.get("iss"))||!"tomato-api".equals(claims.get("aud"))
                    ||!(claims.get("exp") instanceof Number expiry)||expiry.longValue()<=now
                    ||!(claims.get("iat") instanceof Number issued)||issued.longValue()>now+60
                    ||!(claims.get("sub") instanceof String id)) throw ApiException.unauthorized();
            var row=db.one("SELECT * FROM actors WHERE id=?",id);
            if(row==null||!row.get("role").equals(claims.get("role"))) throw ApiException.unauthorized();
            return Actor.from(row);
        } catch(ApiException ex) { throw ex; }
        catch(Exception ex) { throw ApiException.unauthorized(); }
    }
    private byte[] sign(String text) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.getJwtSecret().getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch(Exception ex) { throw new IllegalStateException("JWT signing failed",ex); }
    }
}
