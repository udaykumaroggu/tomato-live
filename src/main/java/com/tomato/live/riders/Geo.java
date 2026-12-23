package com.tomato.live.riders;

import com.tomato.live.config.TomatoProperties;
import com.tomato.live.db.Db;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class Geo {
    private final Db db;
    private final TomatoProperties properties;
    public static final double CELL_SIZE=.02;
    public Geo(Db db,TomatoProperties properties) { this.db=db; this.properties=properties; }
    public static int cell(double value) { return (int)Math.floor(value/CELL_SIZE); }

    public static double distance(double lat1,double lng1,double lat2,double lng2) {
        double dlat=Math.toRadians(lat2-lat1), dlng=Math.toRadians(lng2-lng1);
        double a=Math.pow(Math.sin(dlat/2),2)+Math.cos(Math.toRadians(lat1))*Math.cos(Math.toRadians(lat2))*Math.pow(Math.sin(dlng/2),2);
        return 6371*2*Math.asin(Math.min(1,Math.sqrt(a)));
    }
    public String nearest(Map<String,Object> order,double now) {
        double lat=Db.num(order,"pickup_lat"), lng=Db.num(order,"pickup_lng"), radius=properties.getDispatchRadiusKm();
        double dlat=radius/110.574, dlng=Math.min(180,radius/Math.max(.001,111.320*Math.cos(Math.toRadians(lat))));
        double lo=lng-dlng,hi=lng+dlng;
        List<double[]> ranges=new ArrayList<>();
        if(lo<-180) { ranges.add(new double[]{lo+360,180}); ranges.add(new double[]{-180,hi}); }
        else if(hi>180) { ranges.add(new double[]{lo,180}); ranges.add(new double[]{-180,hi-360}); }
        else ranges.add(new double[]{lo,hi});
        Map<String,Double> distances=new HashMap<>();
        int minLat=cell(Math.max(-90,lat-dlat)), maxLat=cell(Math.min(90,lat+dlat));
        // IN on discrete latitude cells lets the composite B-tree use longitude range within each cell.
        String cells=String.join(",",Collections.nCopies(maxLat-minLat+1,"?"));
        String sql="""
                SELECT l.rider_id,l.lat,l.lng FROM rider_locations l JOIN actors a ON a.id=l.rider_id
                WHERE l.lat_cell IN (%s) AND l.lng_cell BETWEEN ? AND ? AND l.updated_at>?
                AND a.role='rider' AND
                ((SELECT COUNT(*) FROM orders o WHERE o.rider_id=a.id AND o.status IN ('READY','PICKED_UP')) +
                 (SELECT COUNT(*) FROM offers f WHERE f.rider_id=a.id AND f.status='PENDING' AND f.expires_at>?)) < a.capacity
                """.formatted(cells);
        for(double[] range:ranges) {
            List<Object> args=new ArrayList<>();
            for(int c=minLat;c<=maxLat;c++) args.add(c);
            args.add(cell(range[0])); args.add(cell(range[1])); args.add(now-properties.getOfflineSeconds()); args.add(now);
            for(var row:db.rows(sql,args.toArray())) {
                double km=distance(lat,lng,Db.num(row,"lat"),Db.num(row,"lng"));
                if(km<=radius) distances.put(Db.str(row,"rider_id"),km);
            }
        }
        Map<String,Double> history=new HashMap<>();
        for(var row:db.rows("SELECT rider_id,MAX(created_at) AS last_offer FROM offers WHERE order_id=? GROUP BY rider_id",order.get("id")))
            history.put(Db.str(row,"rider_id"),Db.num(row,"last_offer"));
        Comparator<String> nearest=Comparator.comparingDouble((String id)->distances.get(id)).thenComparing(Comparator.naturalOrder());
        var untried=distances.keySet().stream().filter(id->!history.containsKey(id)).min(nearest);
        if(untried.isPresent()) return untried.get();
        return distances.keySet().stream().filter(id->now-history.get(id)>=properties.getOfferSeconds()+properties.getRetrySeconds())
                .min(Comparator.comparingDouble((String id)->history.get(id)).thenComparing(nearest)).orElse(null);
    }
}
