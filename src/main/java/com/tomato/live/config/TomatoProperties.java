package com.tomato.live.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.security.SecureRandom;
import java.util.Base64;

@ConfigurationProperties("tomato")
public class TomatoProperties {
    private String jwtSecret = "";
    private String webhookSecret = "";
    private boolean enableEval;
    private String adminPassword = "";
    private double dispatchRadiusKm = 8;
    private double offerSeconds = 30;
    private double offlineSeconds = 60;
    private double retrySeconds = 2;
    private long workerIntervalMs = 200;
    private boolean rateLimit = true;
    private String openaiKey = "";
    private String openaiModel = "gpt-4.1-mini";

    public String getJwtSecret() {
        if (jwtSecret.isBlank()) {
            synchronized (this) {
                if (jwtSecret.isBlank()) {
                    byte[] bytes = new byte[48];
                    new SecureRandom().nextBytes(bytes);
                    jwtSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                }
            }
        }
        return jwtSecret;
    }
    public void setJwtSecret(String value) { jwtSecret = value; }
    public String getWebhookSecret() {
        return webhookSecret.isBlank() && enableEval ? "whsec_aiopen_r2_test" : webhookSecret;
    }
    public void setWebhookSecret(String value) { webhookSecret = value; }
    public boolean isEnableEval() { return enableEval; }
    public void setEnableEval(boolean value) { enableEval = value; }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String value) { adminPassword = value; }
    public double getDispatchRadiusKm() { return dispatchRadiusKm; }
    public void setDispatchRadiusKm(double value) {
        if (value <= 0 || value > 100) throw new IllegalArgumentException("Radius must be between 0 and 100 km");
        dispatchRadiusKm = value;
    }
    public double getOfferSeconds() { return offerSeconds; }
    public void setOfferSeconds(double value) { if (value <= 0) throw new IllegalArgumentException("Offer seconds must be positive"); offerSeconds=value; }
    public double getOfflineSeconds() { return offlineSeconds; }
    public void setOfflineSeconds(double value) { if(value<=0) throw new IllegalArgumentException("Offline seconds must be positive"); offlineSeconds=value; }
    public double getRetrySeconds() { return retrySeconds; }
    public void setRetrySeconds(double value) { if(value<=0) throw new IllegalArgumentException("Retry seconds must be positive"); retrySeconds=value; }
    public long getWorkerIntervalMs() { return workerIntervalMs; }
    public void setWorkerIntervalMs(long value) { workerIntervalMs=value; }
    public boolean isRateLimit() { return rateLimit; }
    public void setRateLimit(boolean value) { rateLimit=value; }
    public String getOpenaiKey() { return openaiKey; }
    public void setOpenaiKey(String value) { openaiKey=value; }
    public String getOpenaiModel() { return openaiModel; }
    public void setOpenaiModel(String value) { openaiModel=value; }
}
