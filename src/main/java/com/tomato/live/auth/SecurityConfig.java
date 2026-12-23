package com.tomato.live.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.api.ApiException;
import com.tomato.live.config.TomatoProperties;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
public class SecurityConfig {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(10); }

    @Bean SecurityFilterChain security(HttpSecurity http,JwtService jwt,ObjectMapper json,TomatoProperties properties) throws Exception {
        return http.csrf(c->c.disable())
                .sessionManagement(c->c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(c->c
                        .dispatcherTypeMatchers(DispatcherType.ASYNC,DispatcherType.ERROR).permitAll()
                        .requestMatchers("/","/health","/docs","/docs/**","/swagger-ui/**","/v3/api-docs/**","/favicon.ico",
                                "/api/auth/login","/api/eval/actors","/api/payments/webhook","/api/ui/config").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .exceptionHandling(c->c
                        .authenticationEntryPoint((req,res,ex)->write(res,json,ApiException.unauthorized()))
                        .accessDeniedHandler((req,res,ex)->write(res,json,ApiException.forbidden())))
                .addFilterBefore(new AuthFilter(jwt,json,properties), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static void write(HttpServletResponse res,ObjectMapper json,ApiException ex) throws IOException {
        res.setStatus(ex.status()); res.setContentType("application/json"); json.writeValue(res.getOutputStream(),ex.body());
    }

    static final class AuthFilter extends OncePerRequestFilter {
        private final JwtService jwt;
        private final ObjectMapper json;
        private final TomatoProperties properties;
        private final ConcurrentHashMap<String,Bucket> buckets=new ConcurrentHashMap<>();
        private long cleanup=System.nanoTime();
        AuthFilter(JwtService jwt,ObjectMapper json,TomatoProperties properties) { this.jwt=jwt; this.json=json; this.properties=properties; }
        @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws IOException,ServletException {
            String path=req.getRequestURI(), authorization=req.getHeader("Authorization");
            if(path.startsWith("/api/")&&properties.isRateLimit()&&!allow(path,authorization,req.getRemoteAddr())) {
                res.setHeader("Retry-After","1");
                write(res,json,new ApiException(429,"RATE_LIMITED","Too many requests; try again shortly")); return;
            }
            if(authorization!=null&&authorization.startsWith("Bearer ")) {
                try {
                    Actor actor=jwt.verify(authorization.substring(7));
                    var auth=new UsernamePasswordAuthenticationToken(actor,null,List.of(new SimpleGrantedAuthority("ROLE_"+actor.role().toUpperCase(Locale.ROOT))));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                } catch(ApiException ex) { write(res,json,ex); return; }
            }
            chain.doFilter(req,res);
        }
        private boolean allow(String path,String auth,String ip) {
            int limit=1200;
            String key;
            if(path.equals("/api/auth/login")) { key="login:"+ip; limit=20; }
            else if(path.equals("/api/eval/actors")) { key="eval:"+ip; limit=30; }
            else if(path.equals("/api/payments/webhook")) key="payment:"+ip;
            else key="api:"+digest(auth==null?ip:auth);
            long now=System.nanoTime();
            if(now-cleanup>60_000_000_000L) {
                synchronized(this) { if(now-cleanup>60_000_000_000L) { buckets.entrySet().removeIf(e->now-e.getValue().last>120_000_000_000L); cleanup=now; } }
            }
            int max=limit;
            return buckets.computeIfAbsent(key,k->new Bucket(max,now)).take(limit,now);
        }
        private static String digest(String text) {
            try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
            catch(Exception ex) { throw new IllegalStateException(ex); }
        }
        static class Bucket {
            double tokens; volatile long last;
            Bucket(int limit,long now) { tokens=limit; last=now; }
            synchronized boolean take(int limit,long now) {
                tokens=Math.min(limit,tokens+(now-last)/60_000_000_000.0*limit); last=now;
                if(tokens<1) return false; tokens--; return true;
            }
        }
    }
}
