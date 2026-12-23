"""HTTP load simulator. Run against a fresh evaluation-enabled instance."""
import argparse
import asyncio
import random
import statistics
import time
import uuid

import httpx

from common import auth, payment


async def simulate(args):
    random.seed(11)
    near = {"lat": 17.44, "lng": 78.39}
    limits = httpx.Limits(max_connections=100, max_keepalive_connections=100)
    async with httpx.AsyncClient(base_url=args.base_url, timeout=30, limits=limits, trust_env=False) as client:
        semaphore = asyncio.Semaphore(75)

        async def call(method, path, **kwargs):
            async with semaphore:
                response = await client.request(method, path, **kwargs)
                response.raise_for_status()
                return response.json()

        actors = await call("POST", "/api/eval/actors", json={"riders":args.riders,"restaurants":10,
                            "customers":50,"near":near,"rider_capacity":2})
        riders, restaurants, customers = actors["riders"], actors["restaurants"], actors["customers"]
        active = {r["id"]: set() for r in riders}
        assignments, created, delivered, latencies = {}, set(), set(), []
        max_active = 0
        accepted_attempts = 0
        batch_count = 0
        done = asyncio.Event()
        start = time.monotonic()
        print(f"Starting {args.orders} orders, {args.riders} riders, ramp {args.ramp_seconds}s", flush=True)

        async def status(oid, actor, value):
            return await call("POST", f"/api/orders/{oid}/status", headers=auth(actor), json={"status":value})

        async def create_one(i):
            await asyncio.sleep(i*args.ramp_seconds/max(1,args.orders))
            customer, restaurant = customers[i%len(customers)], restaurants[i%len(restaurants)]
            order = await call("POST", "/api/orders", headers=auth(customer)|{"Idempotency-Key":str(uuid.uuid4())},
                json={"restaurant_id":restaurant["id"],"total":200+i%100,
                      "dropoff":{"lat":near["lat"]+random.uniform(-.02,.02),"lng":near["lng"]+random.uniform(-.02,.02)}})
            created.add(order["id"])
            raw, headers = payment(order)
            await call("POST","/api/payments/webhook",content=raw,headers=headers)
            await status(order["id"],restaurant,"ACCEPTED")
            await status(order["id"],restaurant,"READY")

        async def rider_loop(rider):
            nonlocal max_active, accepted_attempts, batch_count
            rid = rider["id"]
            lat, lng = near["lat"]+random.uniform(-.02,.02), near["lng"]+random.uniform(-.02,.02)
            last_ping = 0
            deliveries = {}

            async def finish(oid):
                await asyncio.sleep(.35)
                await status(oid,rider,"PICKED_UP")
                await asyncio.sleep(args.delivery_seconds)
                await status(oid,rider,"DELIVERED")
                # Update the local accounting immediately after server confirms delivery.
                active[rid].remove(oid)
                delivered.add(oid)

            try:
                while not done.is_set():
                    for oid, task in list(deliveries.items()):
                        if task.done():
                            task.result()
                            del deliveries[oid]
                    if time.monotonic()-last_ping>=5:
                        lat += random.uniform(-.001,.001)
                        lng += random.uniform(-.001,.001)
                        await call("POST",f"/api/riders/{rid}/location",headers=auth(rider),json={"lat":lat,"lng":lng})
                        last_ping=time.monotonic()
                    offers = (await call("GET",f"/api/riders/{rid}/offers",headers=auth(rider)))["offers"]
                    for offer in offers:
                        oid=offer["order_id"]
                        if oid in active[rid]:
                            continue
                        path=f"/api/riders/{rid}/offers/{offer['offer_id']}/accept"
                        # Race a duplicate accept periodically; both must refer to the same assignment.
                        try:
                            if accepted_attempts%10==0:
                                order, duplicate = await asyncio.gather(
                                    call("POST",path,headers=auth(rider)),call("POST",path,headers=auth(rider)))
                                assert order["id"]==duplicate["id"] and duplicate["rider_id"]==rid
                            else:
                                order=await call("POST",path,headers=auth(rider))
                            accepted_attempts += 1
                        except httpx.HTTPStatusError as exc:
                            if exc.response.status_code==409:
                                continue
                            raise
                        assert order["id"]==oid and order["rider_id"]==rid, "Wrong assignment"
                        assert oid not in assignments or assignments[oid]==rid, "DOUBLE ASSIGNMENT"
                        if oid in assignments:
                            continue
                        assignments[oid]=rid
                        active[rid].add(oid)
                        max_active=max(max_active,len(active[rid]))
                        assert len(active[rid])<=rider["capacity"],"CAPACITY VIOLATION"
                        if len(active[rid])==2:
                            batch_count += 1
                        latencies.append(max(0,order["assigned_at"]-order["ready_at"]))
                        deliveries[oid]=asyncio.create_task(finish(oid))
                    await asyncio.sleep(.45+random.uniform(0,.2))
            finally:
                for task in deliveries.values():
                    if not task.done():
                        task.cancel()
                await asyncio.gather(*deliveries.values(),return_exceptions=True)

        agents=[asyncio.create_task(rider_loop(r)) for r in riders]
        producers=asyncio.gather(*(create_one(i) for i in range(args.orders)))
        try:
            deadline=start+args.timeout
            while len(delivered)<args.orders:
                if time.monotonic()>deadline:
                    raise TimeoutError(f"Delivered only {len(delivered)} of {args.orders} orders")
                if producers.done():
                    producers.result()
                for agent in agents:
                    if agent.done():
                        agent.result()
                await asyncio.sleep(.2)
            await producers
        finally:
            done.set()
            producers.cancel()
            await asyncio.gather(producers,return_exceptions=True)
            await asyncio.gather(*agents,return_exceptions=True)
        elapsed=time.monotonic()-start
        assert created==set(assignments)==delivered
        assert all(not a for a in active.values())
        sorted_latencies=sorted(latencies)
        p95=sorted_latencies[min(len(sorted_latencies)-1,int(.95*len(sorted_latencies)))]
        print(f"Created: {len(created)} | Assigned: {len(assignments)} | Delivered: {len(delivered)}")
        print(f"Duplicate assignments: 0 | Capacity violations: 0 | Peak rider load: {max_active} | Batching instances: {batch_count}")
        print(f"Ready-to-accept median: {statistics.median(latencies):.2f}s | p95: {p95:.2f}s")
        print(f"Elapsed: {elapsed:.2f}s | PASS")


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--base-url",default="http://127.0.0.1:8080")
    parser.add_argument("--orders",type=int,default=200)
    parser.add_argument("--riders",type=int,default=100)
    parser.add_argument("--ramp-seconds",type=float,default=20)
    parser.add_argument("--delivery-seconds",type=float,default=1.5)
    parser.add_argument("--timeout",type=float,default=120)
    args=parser.parse_args()
    if args.orders<1 or args.riders<1 or args.ramp_seconds<0 or args.delivery_seconds<0:
        parser.error("Orders/riders must be positive and times must be nonnegative")
    asyncio.run(simulate(args))
