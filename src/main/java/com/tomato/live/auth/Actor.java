package com.tomato.live.auth;

import com.tomato.live.api.ApiException;
import com.tomato.live.db.Db;
import java.util.Arrays;
import java.util.Map;

public record Actor(String id,String role,int capacity,double lat,double lng) {
    public static Actor from(Map<String,Object> row) {
        return new Actor(Db.str(row,"id"),Db.str(row,"role"),(int)Db.integer(row,"capacity"),Db.num(row,"lat"),Db.num(row,"lng"));
    }
    public void require(String... roles) {
        if(!Arrays.asList(roles).contains(role)) throw ApiException.forbidden();
    }
    public void requireRider(String riderId) {
        require("rider");
        if(!id.equals(riderId)) throw ApiException.forbidden();
    }
}
