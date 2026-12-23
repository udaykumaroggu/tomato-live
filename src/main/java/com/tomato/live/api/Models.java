package com.tomato.live.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

public final class Models {
    private Models() {}

    public record Point(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") @JsonAlias("latitude") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") @JsonAlias({"lon","longitude"}) Double lng) {
        public Point checked() {
            if(lat==null||lng==null||!Double.isFinite(lat)||!Double.isFinite(lng)||lat<-90||lat>90||lng<-180||lng>180)
                throw ApiException.validation("Coordinates must be valid latitude and longitude");
            return this;
        }
    }
    public record EvalActors(@Min(0) @Max(1000) Integer riders,
                             @Min(0) @Max(1000) Integer restaurants,
                             @Min(0) @Max(1000) Integer customers,
                             @NotNull @Valid Point near,
                             @Min(1) @Max(20) Integer riderCapacity) {}
    public record ActorInput(@NotBlank @Pattern(regexp="customer|restaurant|rider|admin") String role,
                             @NotBlank @Size(min=3,max=100) String username,
                             @NotBlank @Size(min=10,max=72) String password,
                             @NotNull @Valid Point location,
                             @Min(1) @Max(20) Integer capacity) {}
    public record Login(@NotBlank @Size(max=100) String username,
                        @NotBlank @Size(max=72) String password) {}
    public record Item(@Size(max=200) String name,
                       @Size(max=200) @JsonAlias("itemId") String itemId,
                       @Min(1) @Max(100) @JsonAlias("qty") Integer quantity,
                       @JsonAlias({"unit_price","unitPrice"}) BigDecimal price) {}
    public record CreateOrder(
            @NotBlank @Size(max=128) @JsonAlias("restaurantId") String restaurantId,
            @Size(max=128) @JsonAlias("customerId") String customerId,
            @JsonAlias({"amount","total_amount"}) BigDecimal total,
            @Size(max=100) List<@NotNull @Valid Item> items,
            @Valid @JsonAlias({"pickup_location","restaurant_location"}) Point pickup,
            @Valid @JsonAlias({"delivery_location","dropoff_location","delivery","destination","customer_location"}) Point dropoff,
            @JsonAlias({"restaurant_lat","pickupLatitude","pickup_latitude","pickupLat"}) Double pickupLat,
            @JsonAlias({"restaurant_lng","pickupLongitude","pickup_longitude","pickup_lon","pickupLng"}) Double pickupLng,
            @JsonAlias({"delivery_lat","customer_lat","dropoff_latitude","deliveryLatitude","dropoffLat","deliveryLat"}) Double dropoffLat,
            @JsonAlias({"delivery_lng","customer_lng","dropoff_longitude","deliveryLongitude","dropoffLng","dropoff_lon","deliveryLng"}) Double dropoffLng) {
        public Point pickupPoint() {
            return pickup!=null?pickup.checked():(pickupLat!=null||pickupLng!=null?new Point(pickupLat,pickupLng).checked():null);
        }
        public Point dropoffPoint() {
            return dropoff!=null?dropoff.checked():(dropoffLat!=null||dropoffLng!=null?new Point(dropoffLat,dropoffLng).checked():null);
        }
    }
    public record StatusChange(@NotBlank @Size(max=30) String status) {}
    public record PaymentData(@NotBlank @Size(max=128) @JsonAlias("orderId") String orderId,
                              @NotNull BigDecimal amount) {}
    public record PaymentEvent(@NotBlank @Size(max=128) String id,
                               @NotBlank String type,
                               @NotNull @Valid PaymentData data) {}
    public record SupportQuestion(@NotBlank @Size(max=1000) @JsonAlias("message") String question,
                                  @Size(max=128) @JsonAlias("orderId") String orderId) {}
}
