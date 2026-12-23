"""One complete order with a real SSE connection and mock payment."""
import argparse
import asyncio
import json
import time
import uuid

import httpx
from common import auth, payment


async def demo(base_url):
    async with httpx.AsyncClient(base_url=base_url, timeout=20, trust_env=False) as client:
        async def call(method, path, **kwargs):
            response=await client.request(method,path,**kwargs)
            response.raise_for_status()
            return response.json()

        actors=await call("POST","/api/eval/actors",json={"riders":1,"restaurants":1,"customers":1,
                          "near":{"lat":17.44,"lng":78.39},"rider_capacity":2})
        rider, restaurant, customer=actors["riders"][0],actors["restaurants"][0],actors["customers"][0]
        rid=rider["id"]
        order=await call("POST","/api/orders",headers=auth(customer)|{"Idempotency-Key":str(uuid.uuid4())},
                         json={"restaurant_id":restaurant["id"],"total":250,"dropoff":{"lat":17.47,"lng":78.42}})
        oid=order["id"]
        print("Order:",oid,"status:",order["status"],flush=True)
        raw,headers=payment(order)
        await call("POST","/api/payments/webhook",content=raw,headers=headers)

        async def status(value,actor):
            return await call("POST",f"/api/orders/{oid}/status",headers=auth(actor),json={"status":value})

        await status("ACCEPTED",restaurant)
        await status("READY",restaurant)
        stream_open=asyncio.Event()
        events=[]

        async def track():
            async with client.stream("GET",f"/api/orders/{oid}/track",headers=auth(customer)) as response:
                response.raise_for_status()
                event=None
                async for line in response.aiter_lines():
                    if line.startswith("event:"):
                        event=line[6:].strip()
                    elif line.startswith("data:"):
                        data=json.loads(line[5:])
                        events.append((event,data))
                        print(f"SSE [{event}] status={data['status']} rider={data['rider_id']} ETA={data['eta_seconds']}s",flush=True)
                        if event=="snapshot":
                            stream_open.set()
                        if data["status"]=="DELIVERED":
                            return
        tracker=asyncio.create_task(track())
        try:
            await asyncio.wait_for(stream_open.wait(),5)
            deadline=time.monotonic()+10
            offers=[]
            while not offers and time.monotonic()<deadline:
                offers=(await call("GET",f"/api/riders/{rid}/offers",headers=auth(rider)))["offers"]
                if not offers:
                    await asyncio.sleep(.2)
            assert offers,"No rider offer within 10 seconds"
            await call("POST",f"/api/riders/{rid}/offers/{offers[0]['offer_id']}/accept",headers=auth(rider))
            await status("PICKED_UP",rider)
            for lat,lng in [(17.445,78.395),(17.46,78.41),(17.47,78.42)]:
                await call("POST",f"/api/riders/{rid}/location",headers=auth(rider),json={"lat":lat,"lng":lng})
                await asyncio.sleep(.65)
            support=await call("POST","/api/support/ask",headers=auth(customer),
                               json={"order_id":oid,"question":"Where is my order?"})
            print("Support:",support["answer"],flush=True)
            assert support["status"]=="PICKED_UP"
            await status("DELIVERED",rider)
            await asyncio.wait_for(tracker,10)
            assert {"snapshot","assigned","location","status"}<={event for event,_ in events}
            etas=[data["eta_seconds"] for event,data in events if event=="location"]
            assert len(etas)>=2 and etas[-1]<etas[0],etas
            print("SSE and ETA checks: PASS")
        finally:
            if not tracker.done():
                tracker.cancel()
                await asyncio.gather(tracker,return_exceptions=True)


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--base-url",default="http://127.0.0.1:8080")
    asyncio.run(demo(parser.parse_args().base_url))
