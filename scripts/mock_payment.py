"""Send the evaluator-compatible signed mock payment webhook."""
import argparse
import httpx
from common import payment

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("order_id")
    parser.add_argument("amount",type=float)
    parser.add_argument("--base-url",default="http://127.0.0.1:8080")
    args=parser.parse_args()
    raw,headers=payment({"id":args.order_id,"total":args.amount})
    with httpx.Client(trust_env=False, timeout=15) as client:
        result=client.post(args.base_url+"/api/payments/webhook",content=raw,headers=headers)
    print(result.status_code,result.text)
    result.raise_for_status()
