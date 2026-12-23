import hashlib
import hmac
import json
import time
import uuid
import os

SECRET = os.getenv("WEBHOOK_SECRET", "whsec_aiopen_r2_test")


def auth(actor):
    return {"Authorization": "Bearer " + actor["token"]}


def payment(order):
    event = {"id": str(uuid.uuid4()), "type": "payment.succeeded",
             "data": {"order_id": order["id"], "amount": order["total"]}}
    raw = json.dumps(event, separators=(",", ":")).encode()
    timestamp = str(int(time.time()))
    signature = hmac.new(SECRET.encode(), timestamp.encode()+b"."+raw, hashlib.sha256).hexdigest()
    return raw, {"Content-Type": "application/json", "X-Signature": f"t={timestamp},v1={signature}"}
