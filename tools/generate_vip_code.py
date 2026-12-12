#!/usr/bin/env python3
"""Generate a phone-bound, 30-day expiring VIP activation code for CLM sure wins."""

import datetime
import hashlib
import os
import re
import sys

ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def normalize_phone(phone: str) -> str:
    digits = re.sub(r"\D", "", phone)
    return digits[-9:] if len(digits) >= 9 else digits


def load_secret() -> str:
    if os.environ.get("VIP_CODE_SECRET"):
        return os.environ["VIP_CODE_SECRET"].strip()
    for path in (".env", ".env.example"):
        if os.path.exists(path):
            with open(path, "r", encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if line.startswith("VIP_CODE_SECRET="):
                        return line.split("=", 1)[1].strip()
    raise RuntimeError("VIP_CODE_SECRET not found in environment, .env, or .env.example")


def generate_code(phone: str, days: int = 30) -> tuple[str, str, str]:
    norm_phone = normalize_phone(phone)
    if len(norm_phone) < 7:
        raise ValueError("Phone number must contain at least 7 digits.")

    secret = load_secret()
    expiry_dt = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=days)
    yymmdd = expiry_dt.strftime("%y%m%d")
    payload = f"{secret}|{norm_phone}|{yymmdd}".encode("utf-8")
    digest = hashlib.sha256(payload).digest()
    signature = "".join(ALPHABET[digest[i] % len(ALPHABET)] for i in range(6))
    return f"CLM-{yymmdd}-{signature}", norm_phone, expiry_dt.strftime("%Y-%m-%d")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: python3 tools/generate_vip_code.py <customer_phone> [days=30]")
        sys.exit(1)

    phone_arg = sys.argv[1]
    days_arg = int(sys.argv[2]) if len(sys.argv) > 2 else 30
    code, normalized, expires_str = generate_code(phone_arg, days_arg)
    print(f"VIP Code:   {code}")
    print(f"Bound Phone: *{normalized}")
    print(f"Expires On: {expires_str} ({days_arg} days)")
