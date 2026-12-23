package com.tomato.live.api;

import java.util.LinkedHashMap;
import java.util.Map;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Object details;

    public ApiException(int status, String code, String message) { this(status,code,message,null); }
    public ApiException(int status, String code, String message,Object details) {
        super(message); this.status=status; this.code=code; this.details=details;
    }
    public int status() { return status; }
    public String code() { return code; }
    public Map<String,Object> body() {
        Map<String,Object> error=new LinkedHashMap<>();
        error.put("code",code); error.put("message",getMessage());
        if (details!=null) error.put("details",details);
        return Map.of("error",error);
    }
    public static ApiException bad(String code,String message) { return new ApiException(400,code,message); }
    public static ApiException validation(String message) { return new ApiException(422,"VALIDATION_ERROR",message); }
    public static ApiException forbidden() { return new ApiException(403,"FORBIDDEN","You do not have permission for this resource"); }
    public static ApiException unauthorized() { return new ApiException(401,"UNAUTHORIZED","Invalid or missing bearer token"); }
    public static ApiException conflict(String code,String message) { return new ApiException(409,code,message); }
    public static ApiException notFound(String code,String message) { return new ApiException(404,code,message); }
}
